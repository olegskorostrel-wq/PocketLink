package com.pocketlink.app

import android.content.Context
import android.net.*
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.*
import android.provider.MediaStore
import android.content.ContentValues
import org.json.*
import java.io.*
import java.net.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.*
import javax.net.ssl.*

/** A separate phone-to-phone session. Never rebinds the process or alters PC pairing. */
internal object NearbyTransfer {
    data class Offer(val sender: String, val entries: List<NearbyProtocol.Entry>, val decision: CompletableFuture<Boolean>)
    data class Progress(val name: String, val done: Long, val size: Long, val speed: Long, val state: String)
    data class Invite(val name: String, val ssid: String, val password: String, val hosts: List<String>, val port: Int, val fingerprint: String, val token: String) {
        fun json()=JSONObject().put("pocketlink", "nearby-1").put("name",name).put("ssid",ssid).put("password",password)
            .put("hosts",JSONArray(hosts)).put("port",port).put("fingerprint",fingerprint).put("token",token)
        companion object {
            fun parse(text: String): Invite {
                require(text.length<=4096); val o=JSONObject(text); require(o.getString("pocketlink")=="nearby-1")
                val fingerprint=o.getString("fingerprint"); val token=o.getString("token"); val port=o.getInt("port")
                require(fingerprint.matches(Regex("[a-f0-9]{64}")) && token.matches(Regex("[a-f0-9]{64}")) && port in 1024..65535)
                val ssid=o.getString("ssid"); val password=o.getString("password"); require(ssid.length in 1..32 && password.length in 8..63)
                val hosts=o.getJSONArray("hosts"); require(hosts.length()<=16)
                return Invite(o.getString("name").take(60),ssid,password,(0 until hosts.length()).map{hosts.getString(it)}.also{require(it.all(NearbyProtocol::privateHost))},port,fingerprint,token)
            }
        }
    }
    private val main=Handler(Looper.getMainLooper())
    private val workers=Executors.newCachedThreadPool()
    private val listeners=CopyOnWriteArrayList<()->Unit>()
    private val sockets=ConcurrentHashMap.newKeySet<Socket>()
    private val transports=ConcurrentHashMap<SSLSocket,Socket>()
    @Volatile private var generation=0
    @Volatile var status="Отправляйте любые файлы напрямую между телефонами"
        private set
    @Volatile var progress: Progress?=null
        private set
    @Volatile var offer: Offer?=null
        private set
    @Volatile var invitation: Invite?=null
        private set
    @Volatile var recipient: Invite?=null
        private set
    @Volatile var busy=false
        private set
    private var reservation: WifiManager.LocalOnlyHotspotReservation?=null
    private var callback: ConnectivityManager.NetworkCallback?=null
    @Volatile private var network: Network?=null
    private var server: SSLServerSocket?=null
    private val approved=ConcurrentHashMap<String,String>()
    private lateinit var context: android.app.Application
    private lateinit var outbox: UploadOutbox
    private val receiving=java.util.concurrent.atomic.AtomicBoolean(false)
    fun init(ctx: Context) { if(::context.isInitialized) return; context=ctx.applicationContext as android.app.Application; outbox=UploadOutbox(context,"nearby-outbox") }
    fun observe(listener: ()->Unit) {listeners.add(listener)}
    fun unobserve(listener: ()->Unit) {listeners.remove(listener)}
    private fun emit(){main.post { listeners.forEach{it()} }}
    private fun state(text: String){status=text;emit()}
    @Volatile var discoveryNotice=""
        private set
    fun discoveryNotice(text:String){discoveryNotice=text;emit()}
    private fun live(g: Int)=generation==g
    private fun power()=(context.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PocketLink:nearby").apply{acquire(30*60*1000L)}
    private fun manager()=context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private fun wifi()=context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    fun queueCount()=if(::outbox.isInitialized) outbox.load().size else 0
    fun stop(text: String="Передача остановлена. Незавершённые файлы сохранены для продолжения") {
        discoveryNotice=""
        generation++; offer?.decision?.complete(false); offer=null; busy=false
        progress=progress?.copy(state="Приостановлено",speed=0)
        val old=sockets.toList().sortedBy{if(it is SSLSocket)1 else 0}; val oldServer=server;server=null; sockets.clear();transports.clear()
        workers.execute { runCatching{oldServer?.close()};old.forEach{runCatching{it.close()}} }
        reservation?.close();reservation=null
        callback?.let{runCatching{manager().unregisterNetworkCallback(it)}};callback=null;network=null;invitation=null
        state(text)
        context.stopService(android.content.Intent(context,NearbyService::class.java))
    }
    private fun startService()=context.startForegroundService(android.content.Intent(context,NearbyService::class.java))
    fun receive() {
        stop(""); recipient=null; progress=null; approved.clear(); val g=generation
        startService(); busy=true; state("Создаю сеть для приёма…")
        workers.execute {
            try {
                val (tls,fingerprint)=NearbyIdentity.context()
                val listener=tls.serverSocketFactory.createServerSocket(0,2) as SSLServerSocket
                listener.enabledProtocols=listener.supportedProtocols.filter{it=="TLSv1.2" || it=="TLSv1.3"}.toTypedArray()
                synchronized(this) {if(!live(g)){listener.close();return@execute};server=listener}
                val token=ByteArray(32).also{SecureRandom().nextBytes(it)}.joinToString(""){"%02x".format(it.toInt() and 255)}
                main.post { if(live(g)) try {
                    wifi().startLocalOnlyHotspot(object:WifiManager.LocalOnlyHotspotCallback(){
                        override fun onStarted(value: WifiManager.LocalOnlyHotspotReservation) {
                            if(!live(g)){value.close();return};reservation=value
                            val ssid: String; val password: String
                            if(Build.VERSION.SDK_INT>=30){ssid=value.softApConfiguration.ssid ?: "";password=value.softApConfiguration.passphrase ?: ""}
                            else { @Suppress("DEPRECATION") val config=value.wifiConfiguration;ssid=config?.SSID ?: "";password=config?.preSharedKey ?: "" }
                            if(ssid.isBlank() || password.isBlank()){stop("Не удалось получить параметры сети");return}
                            val hosts=NetworkInterface.getNetworkInterfaces().toList().flatMap{it.inetAddresses.toList()}.filterIsInstance<Inet4Address>()
                                .mapNotNull{it.hostAddress}.filter(NearbyProtocol::privateHost).distinct().take(16)
                            invitation=Invite(Build.MODEL.take(60),ssid,password,hosts,listener.localPort,fingerprint,token)
                            state("Готов к приёму · покажите QR отправителю")
                        }
                        override fun onFailed(reason: Int) { if(live(g)) stop(when(reason){ERROR_INCOMPATIBLE_MODE->"Отключите обычную раздачу интернета и повторите";ERROR_NO_CHANNEL->"Нет свободного Wi-Fi канала. Повторите рядом с телефоном";else->"Android не создал сеть (код $reason). Проверьте Wi-Fi и разрешения"}) }
                        override fun onStopped(){if(live(g))stop("Сеть приёма выключена. Создайте новый QR для продолжения")}
                    },main)
                } catch(e:SecurityException){stop("Разрешите ближайшие Wi-Fi устройства (Android 10–12: геопозицию)")} catch(e:Exception){stop("Не удалось создать сеть: ${e.message}")} }
                while(live(g)) {
                    val socket=listener.accept() as SSLSocket
                    if(!NearbyProtocol.privateHost(socket.inetAddress.hostAddress ?: "")){socket.close();continue}
                    if(!receiving.compareAndSet(false,true)){socket.close();continue}
                    sockets.add(socket)
                    workers.execute {
                        try{socket.use{receiveSocket(it,token,g)}}catch(e:Exception){if(live(g))state("Связь прервана: ${e.message ?: "отправитель отключился"}. Частичные файлы сохранены")}
                        finally{sockets.remove(socket);receiving.set(false);offer?.decision?.complete(false);offer=null;emit()}
                    }
                }
            } catch(e:Exception){if(live(g))stop("Приём остановлен: ${e.message}")}
        }
    }
    /** Called with an authenticated QR invitation, not an address discovered from an untrusted broadcast. */
    fun connect(invite: Invite) {
        stop(""); recipient=invite; progress=null; val g=generation; busy=true; startService();state("Подключение к ${invite.name}… Подтвердите сеть в окне Android")
        val cb=object:ConnectivityManager.NetworkCallback(){
            override fun onAvailable(value: Network){if(live(g)){network=value;state("Получатель: ${invite.name} · выберите файлы")}}
            override fun onLost(value: Network){if(live(g)){network=null;state("Wi-Fi потерян. Ожидаю восстановления; очередь сохранена")}}
            override fun onUnavailable(){if(live(g)){busy=false;state("Android не подключился. Повторите QR или подключитесь к сети вручную")}}
        }
        callback=cb
        try {
            val spec=WifiNetworkSpecifier.Builder().setSsid(invite.ssid).setWpa2Passphrase(invite.password).build()
            manager().requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build(),cb)
        }catch(e:Exception){busy=false;state("Подключение не удалось: ${e.message}")}
    }
    @Volatile private var sending=false
    fun useConnectedWifi() {
        if(recipient==null){state("Сначала сканируйте QR получателя");return}
        val candidate=manager().allNetworks.firstOrNull{net->manager().getNetworkCapabilities(net)?.let{it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)}==true}
        if(candidate==null){state("Нет подключённой Wi-Fi сети. Подключитесь к сети получателя в Android");return}
        network=candidate;state("Проверю получателя по сертификату при передаче · выберите файлы")
    }
    fun send(uris: List<Uri>) {
        val invite=recipient ?: return
        if(sending){state("Дождитесь текущей передачи или отмените её");return}
        val g=generation; sending=true; busy=true; startService()
        workers.execute {
            val lock=power()
            try {
                for(uri in uris) {
                    check(live(g)); state("Подготавливаю файл…")
                    var name=uri.lastPathSegment ?: "file"
                    runCatching{context.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())name=it.getString(0)}}
                    outbox.enqueue(name,invite.fingerprint){context.contentResolver.openInputStream(uri)}
                }
                sendQueued(invite,g)
            }catch(e:Exception){if(live(g))state("Передача не завершена: ${e.message}. Очередь сохранена")}
            finally{runCatching{lock.release()};sending=false;emit()}
        }
    }
    fun retry()=send(emptyList())
    fun clearQueue(){if(sending){state("Сначала остановите передачу");return};workers.execute{outbox.load().forEach{outbox.remove(it.id)};state("Очередь отправки очищена")}}
    private fun dial(invite: Invite,g: Int): SSLSocket {
        val net=network ?: throw IOException("Нет сети получателя")
        val routes=manager().getLinkProperties(net)?.routes.orEmpty().mapNotNull{it.gateway?.hostAddress}.filter(NearbyProtocol::privateHost)
        var error: Exception?=null
        for(host in (routes+invite.hosts).distinct()) {
            check(live(g)); val raw=net.socketFactory.createSocket();sockets.add(raw)
            try {raw.connect(InetSocketAddress(host,invite.port),2000);raw.soTimeout=15000
                val secured=PinnedTls.connect(raw,host,invite.fingerprint);transports[secured]=raw;sockets.add(secured);return secured
            }catch(e:Exception){error=e;sockets.remove(raw);runCatching{raw.close()}}
        }
        throw IOException("Получатель не ответил. Обновите QR и проверьте сеть",error)
    }
    private fun sendQueued(invite: Invite,g: Int) {
        var failures=0
        while(live(g)) {
            val items=outbox.load().filter{it.fingerprint==invite.fingerprint}
            if(items.isEmpty()){state("Готово · все файлы переданы");progress=progress?.copy(state="Готово",speed=0);emit();return}
            var socket:SSLSocket?=null
            try {
                state("Соединяюсь с ${invite.name}…");socket=dial(invite,g)
                socket.use { if(!transferSocket(it,items,invite,g,outbox::remove)) return }; failures=0
            }catch(e:Exception){if(!live(g))return;failures++;if(failures>8)throw e;state("Восстанавливаю передачу · попытка $failures/8");Thread.sleep(minOf(5000L,failures*750L))}
            finally{socket?.let{sockets.remove(it);transports.remove(it)?.let{raw->sockets.remove(raw);runCatching{raw.close()}}}}
        }
    }
    internal fun transferSocket(s: SSLSocket, items: List<UploadOutbox.Item>, invite: Invite, g: Int, acknowledged: (String)->Unit): Boolean {
        val lastIo=java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtime())
        val watchdog=workers.submit {try{while(!Thread.currentThread().isInterrupted){Thread.sleep(1000);if(SystemClock.elapsedRealtime()-lastIo.get()>120000){runCatching{(transports[s] ?: s).close()};break}}}catch(_:InterruptedException){}}
        try {
            val received=s.inputStream;val sent=s.outputStream
            val input=DataInputStream(BufferedInputStream(object:FilterInputStream(received){
                override fun read():Int=super.read().also{if(it>=0)lastIo.set(SystemClock.elapsedRealtime())}
                override fun read(b:ByteArray,o:Int,n:Int):Int=super.read(b,o,n).also{if(it>0)lastIo.set(SystemClock.elapsedRealtime())}
            }))
            val output=DataOutputStream(BufferedOutputStream(object:OutputStream(){
                override fun write(value:Int){sent.write(value);lastIo.set(SystemClock.elapsedRealtime())}
                override fun write(b:ByteArray,o:Int,n:Int){sent.write(b,o,n);lastIo.set(SystemClock.elapsedRealtime())}
                override fun flush(){sent.flush()}
            }))
            NearbyProtocol.write(output,JSONObject().put("v",1).put("token",invite.token).put("sender",Build.MODEL.take(60)).put("files",JSONArray(items.map{NearbyProtocol.Entry(it.id,it.name,it.size,it.hash).json()})))
            s.soTimeout=70000;state("Ожидаю подтверждения на ${invite.name}…")
            val response=NearbyProtocol.read(input)
            if(!response.optBoolean("accept")){state("Получатель отклонил файлы. Очередь сохранена");return false}
            s.soTimeout=30000
            for(item in items) {
                check(live(g)); NearbyProtocol.write(output,JSONObject().put("id",item.id))
                val begin=NearbyProtocol.read(input);val offset=begin.getLong("offset");require(offset in 0..item.size)
                val completed=begin.optBoolean("done")
                val restart=!completed && NearbyProtocol.digest(item.file,offset)!=begin.getString("prefix")
                NearbyProtocol.write(output,JSONObject().put("restart",restart))
                var done=if(restart)0L else offset
                val started=SystemClock.elapsedRealtime();val base=done;var last=0L
                item.file.inputStream().use{file ->
                    var skip=done;while(skip>0){val n=file.skip(skip);if(n>0)skip-=n else {require(file.read()>=0);skip--}}
                    val buffer=ByteArray(65536)
                    while(done<item.size){check(live(g));val n=file.read(buffer,0,minOf(buffer.size.toLong(),item.size-done).toInt());require(n>0)
                        output.writeInt(n);output.write(buffer,0,n);done+=n
                        val now=SystemClock.elapsedRealtime();if(now-last>150){last=now;update(item.name,done,item.size,(done-base)*1000/maxOf(1,now-started),"Отправка")}
                    }
                }
                output.writeInt(0);output.flush();s.soTimeout=120000
                update(item.name,done,item.size,0,"Проверка SHA-256 и сохранение")
                check(NearbyProtocol.read(input).optBoolean("ok")){"Получатель не подтвердил SHA-256"}
                acknowledged(item.id);s.soTimeout=30000;update(item.name,item.size,item.size,0,"Готово")
            }
        return true
        } finally {watchdog.cancel(true)}
    }
    internal fun update(name: String,done: Long,size: Long,speed: Long,state: String){progress=Progress(name,done,size,speed,state);emit()}
    internal fun receiveSocket(socket: SSLSocket,token: String,g: Int) {
        if(!live(g))return
        socket.soTimeout=15000;socket.startHandshake()
        val input=DataInputStream(BufferedInputStream(socket.inputStream));val output=DataOutputStream(BufferedOutputStream(socket.outputStream))
        val hello=NearbyProtocol.read(input);require(hello.optInt("v")==1)
        require(MessageDigest.isEqual(token.toByteArray(),hello.optString("token").toByteArray())){"Неверный код сеанса"}
        val entries=NearbyProtocol.entries(hello.getJSONArray("files"));val sender=hello.optString("sender").filter{it>=' '}.take(60)
        if(!live(g))return
        val new=entries.filter{approved[it.id]!=it.json().toString()}
        if(new.isNotEmpty()) {
            val pending=Offer(sender,new,CompletableFuture());offer=pending;state("${sender.ifBlank{"Телефон"}} предлагает ${new.size} файлов")
            val accepted=try{pending.decision.get(60,TimeUnit.SECONDS)}catch(_:Exception){false};if(offer===pending)offer=null
            if(!live(g))return
            NearbyProtocol.write(output,JSONObject().put("accept",accepted));if(!accepted)return
            new.forEach{approved[it.id]=it.json().toString()}
        }else NearbyProtocol.write(output,JSONObject().put("accept",true))
        val inbox=NearbyInbox(File(context.filesDir,"nearby-inbox"));val lock=power()
        try {for(entry in entries) {
            check(live(g));require(NearbyProtocol.read(input).getString("id")==entry.id)
            val offset=inbox.prepare(entry);val done=inbox.done(entry);val file=inbox.part(entry)
            NearbyProtocol.write(output,JSONObject().put("offset",offset).put("done",done).put("prefix",if(done)"" else if(file.exists())NearbyProtocol.digest(file) else NearbyProtocol.digest(ByteArrayInputStream(byteArrayOf()),0)))
            val restart=NearbyProtocol.read(input).getBoolean("restart");var received=if(restart)0L else offset
            val started=SystemClock.elapsedRealtime();val base=received;var last=0L;socket.soTimeout=30000
            if(!done) RandomAccessFile(file,"rw").use{target ->
                target.setLength(received);target.seek(received)
                while(true){check(live(g));val n=input.readInt();if(n==0)break;require(n in 1..65536 && received+n<=entry.size)
                    require(file.parentFile!!.usableSpace>n+16L*1024*1024){"Недостаточно места"}
                    val bytes=ByteArray(n);input.readFully(bytes);target.write(bytes);received+=n
                    val now=SystemClock.elapsedRealtime();if(now-last>150){last=now;update(entry.name,received,entry.size,(received-base)*1000/maxOf(1,now-started),"Приём")}
                };target.fd.sync()
            } else require(input.readInt()==0)
            if(!done) {
                update(entry.name,received,entry.size,0,"Проверка SHA-256 и сохранение")
                try{inbox.verify(entry)}catch(e:Exception){file.delete();throw e}
                publish(inbox,entry)
            }
            NearbyProtocol.write(output,JSONObject().put("ok",true));update(entry.name,entry.size,entry.size,0,"Готово")
        };state("Готово · файлы в Загрузки/PocketLink")}
        finally{runCatching{lock.release()}}
    }
    private fun publish(inbox: NearbyInbox,entry: NearbyProtocol.Entry) {
        val resolver=context.contentResolver
        var uri=inbox.savedUri(entry)?.let(Uri::parse)
        if(uri!=null) {
            val pending=runCatching{resolver.query(uri,arrayOf(MediaStore.MediaColumns.IS_PENDING),null,null,null)?.use{if(it.moveToFirst())it.getInt(0) else null}}.getOrNull()
            if(pending==0){inbox.complete(entry);return};if(pending==null)uri=null
        }
        if(uri==null) {
            uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply{
                put(MediaStore.MediaColumns.DISPLAY_NAME,entry.name);put(MediaStore.MediaColumns.MIME_TYPE,"application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/PocketLink");put(MediaStore.MediaColumns.IS_PENDING,1)
            }) ?: error("Не удалось создать файл")
            inbox.mark(entry,"uri",uri.toString())
        }
        inbox.part(entry).inputStream().use{source->resolver.openOutputStream(uri,"wt")!!.use{source.copyTo(it,65536)}}
        resolver.update(uri,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)
        inbox.complete(entry)
    }
}
