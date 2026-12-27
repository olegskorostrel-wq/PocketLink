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
    private lateinit var inbox: NearbyInbox
    @Volatile var unfinished: List<NearbyInbox.Partial> = emptyList()
        private set
    private val receiving=java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var pending: List<UploadOutbox.Item> = emptyList()
        private set

    @Synchronized fun init(ctx: Context) {
        if (::context.isInitialized) return
        context = ctx.applicationContext as android.app.Application
        outbox = UploadOutbox(context,"nearby-outbox")
        inbox = NearbyInbox(File(context.filesDir,"nearby-inbox"))
        workers.execute { refreshQueue();refreshInbox() }
    }

    private fun refreshInbox() {
        synchronized(inbox) { unfinished=inbox.partials() }
        emit()
    }
    private fun refreshQueue() {
        // Reading the metadata can wait behind a large enqueue. Never do this on the UI thread.
        synchronized(outbox) { pending = outbox.load() }
        emit()
    }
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
    fun queueCount() = pending.size
    @Synchronized fun stop(text: String="Сеанс остановлен. Для продолжения отсканируйте QR получателя.") {
        discoveryNotice=""
        generation++; offer?.decision?.complete(false); offer=null; busy=false
        recipient=null
        approved.clear()
        progress=progress?.let { if (it.state=="Готово") it else it.copy(state="Приостановлено",speed=0) }
        val old=sockets.toList().sortedBy{if(it is SSLSocket)1 else 0}; val oldServer=server;server=null; sockets.clear();transports.clear()
        workers.execute { runCatching{oldServer?.close()};old.forEach{runCatching{it.close()}} }
        reservation?.close();reservation=null
        callback?.let{runCatching{manager().unregisterNetworkCallback(it)}};callback=null;network=null;invitation=null
        state(text)
        context.stopService(android.content.Intent(context,NearbyService::class.java))
    }
    private fun startService(): Boolean {
        if (!Modules.enabled(context,"nearby")) { state("Модуль передачи между телефонами выключен"); return false }
        return try {
            context.startForegroundService(android.content.Intent(context,NearbyService::class.java))
            true
        } catch (_: RuntimeException) {
            state("Android не разрешил фоновую передачу. Откройте PocketLink и повторите подключение.")
            false
        }
    }
    fun receive() {
        if (clearing) { state("Дождитесь очистки очереди");return }
        stop(""); progress=null; val g=generation
        if (!startService()) return
        busy=true; state("Создаю сеть для приёма…")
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
                        finally {
                        sockets.remove(socket)
                        synchronized(this) {
                            if(live(g)){offer?.decision?.complete(false);offer=null}
                            receiving.set(false)
                        }
                        refreshInbox()
                    }
                    }
                }
            } catch(e:Exception){if(live(g))stop("Приём остановлен: ${e.message}")}
        }
    }
    /** Called with an authenticated QR invitation, not an address discovered from an untrusted broadcast. */
    fun connect(invite: Invite) {
        if (clearing) { state("Дождитесь очистки очереди");return }
        stop(""); progress=null; val g=generation
        if (!startService()) return
        recipient=invite; busy=true; state("Подключение к ${invite.name}… Подтвердите сеть в окне Android")
        val cb=object:ConnectivityManager.NetworkCallback(){
            override fun onAvailable(value: Network) {
                main.post { if(live(g)) { network=value;state("Получатель · ${invite.name}. Выберите файлы.") } }
            }
            override fun onLost(value: Network) {
                main.post { if(live(g) && network == value) { network=null;state("Wi-Fi потерян. Ожидаю восстановления. Очередь сохранена.") } }
            }
            override fun onUnavailable() {
                main.post {
                    if (live(g) && network == null) {
                        busy=false
                        callback=null
                        if (!sending) context.stopService(android.content.Intent(context,NearbyService::class.java))
                        state("Android не подключился. Повторите QR или подключитесь к сети вручную.")
                    }
                }
            }
        }
        callback=cb
        try {
            val spec=WifiNetworkSpecifier.Builder().setSsid(invite.ssid).setWpa2Passphrase(invite.password).build()
            manager().requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build(),cb)
        } catch (_: Exception) {
            busy=false
            callback=null
            context.stopService(android.content.Intent(context,NearbyService::class.java))
            state("Не удалось запросить Wi-Fi. Проверьте разрешения или подключитесь вручную.")
        }
    }
    @Volatile var sending = false
        private set
    @Volatile var clearing = false
        private set
    val queueBusy get() = sending || clearing
    val hasNetwork get() = network != null

    fun useConnectedWifi(expected: Invite? = recipient) {
        if (recipient == null || recipient !== expected) { state("Снова отсканируйте QR получателя"); return }
        val candidate = manager().allNetworks.firstOrNull { net -> manager().getNetworkCapabilities(net)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } == true }
        if (candidate == null) { state("Нет подключения по Wi-Fi. Выберите сеть получателя в настройках Android."); return }
        network=candidate
        state("Проверю получателя по сертификату при передаче · выберите файлы")
    }

    /** A file picker can finish after the user has stopped or replaced a session. */
    fun send(uris: List<Uri>, expected: String? = recipient?.fingerprint): Boolean =
        startSend(uris, expected, null)

    fun retry(expected: String? = recipient?.fingerprint, ids: Set<String>? = null) =
        startSend(emptyList(), expected, ids)

    @Synchronized private fun startSend(uris: List<Uri>, expected: String?, resume: Set<String>?): Boolean {
        val invite = recipient
        if (invite == null || invite.fingerprint != expected) {
            state("Сначала отсканируйте QR нужного телефона. Очередь останется у прежнего получателя.")
            return false
        }
        if (queueBusy) { state("Дождитесь завершения операции с очередью"); return false }
        if (network == null) {
            state("Нет связи с получателем. Подключитесь по QR или выберите «Подключение вручную».")
            return false
        }
        if (uris.isEmpty() && pending.none { it.fingerprint == expected && (resume == null || it.id in resume) }) {
            state("В очереди нет файлов для этого телефона")
            return false
        }
        val g = generation
        if (!startService()) return false
        sending = true
        busy = true
        progress = null
        state(if (uris.isEmpty()) "Проверяю очередь…" else "Подготавливаю файлы…")
        workers.execute {
            var lock: PowerManager.WakeLock? = null
            try {
                lock = power()
                val saved = outbox.load()
                val free = 128 - saved.size
                require(uris.size <= free) { "В очередь поместится ещё $free. Выберите меньше файлов." }
                val selected = mutableSetOf<String>()
                // A new selection must not silently resend previously declined files, even to the same phone.
                if (uris.isEmpty()) saved.filter { it.fingerprint == expected && (resume == null || it.id in resume) }
                    .mapTo(selected) { it.id }
                for ((i,uri) in uris.withIndex()) {
                    if (!live(g)) return@execute
                    state("Подготавливаю файл ${i+1} из ${uris.size}…")
                    var name = uri.lastPathSegment ?: "file"
                    runCatching { context.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)
                        ?.use { if (it.moveToFirst()) name = it.getString(0) ?: name } }
                    val item = outbox.enqueueChecked(NearbyProtocol.downloadName(name),invite.fingerprint,{ live(g) && recipient === invite }) {
                        context.contentResolver.openInputStream(uri)
                    }
                    selected += item.id
                }
                refreshQueue()
                if (selected.isNotEmpty()) sendQueued(invite,g,selected)
                else if (live(g)) state("Эта очередь уже пуста.")
            } catch (e: Exception) {
                if (live(g)) state("Передача не завершена. ${e.message.orEmpty().take(170)} Подготовленные копии остаются в очереди.")
            } finally {
                runCatching { lock?.release() }
                refreshQueue()
                sending = false
                emit()
            }
        }
        return true
    }

    /** Limit deletion to the exact copies shown by the confirmation dialog, never the source URIs. */
    @Synchronized fun clearQueue(fingerprint: String, ids: Set<String>) {
        if (queueBusy) { state("Дождитесь завершения операции с очередью"); return }
        val confirmed = ids.toSet()
        val g = generation
        clearing = true
        emit()
        workers.execute {
            try {
                outbox.load().filter { it.fingerprint == fingerprint && it.id in confirmed }.forEach { outbox.remove(it.id) }
                refreshQueue()
                if (live(g)) {
                    if (pending.any { it.fingerprint == fingerprint && it.id in confirmed })
                        state("Не удалось удалить все выбранные копии")
                    else state("Выбранные копии удалены. Оригиналы остались на телефоне.")
                }
            } finally { clearing = false; emit() }
        }
    }
    /** Invoked only after an explicit selection. Never remove a published Downloads row. */
    @Synchronized fun removeIncomplete(items: List<NearbyInbox.Partial>) {
        if (items.isEmpty())return
        if (busy || queueBusy || receiving.get() || recipient!=null || invitation!=null) {
            state("Сначала завершите текущую передачу")
            return
        }
        val selected=items.toList()
        val g=generation
        clearing=true
        emit()
        workers.execute {
            try {
                val removed=selected.count { item ->
                    live(g) && runCatching { inbox.removePartial(item,::removePendingDownload) }.getOrDefault(false)
                }
                refreshInbox()
                if(live(g)) {
                    progress=progress?.takeUnless { p -> p.state!="Готово" && selected.any { it.entry.name==p.name } }
                    state(if(removed==selected.size) "Выбранные временные копии удалены. Готовые файлы сохранены."
                        else "Часть загрузок изменилась или занята. Проверьте список ещё раз.")
                }
            } finally { clearing=false;emit() }
        }
    }

    private fun removePendingDownload(value:String):NearbyInbox.Destination {
        val uri=Uri.parse(value)
        val base=MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val id=uri.lastPathSegment?.toLongOrNull() ?: return NearbyInbox.Destination.BLOCKED
        if (id<=0 || uri!=android.content.ContentUris.withAppendedId(base,id))return NearbyInbox.Destination.BLOCKED
        val resolver=context.contentResolver
        val flag=MediaStore.MediaColumns.IS_PENDING
        val owner=MediaStore.MediaColumns.OWNER_PACKAGE_NAME
        val cursor=resolver.query(uri,arrayOf(flag,owner),null,null,null) ?: return NearbyInbox.Destination.BLOCKED
        cursor.use {
            if(!it.moveToFirst())return NearbyInbox.Destination.ABSENT
            if(it.getString(1)!=context.packageName)return NearbyInbox.Destination.BLOCKED
            if(it.getInt(0)!=1)return NearbyInbox.Destination.PUBLISHED
        }
        return if(resolver.delete(uri,"$flag = ? AND $owner = ?",arrayOf("1",context.packageName))==1)
            NearbyInbox.Destination.ABSENT else NearbyInbox.Destination.BLOCKED
    }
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
    private fun sendQueued(invite: Invite,g: Int,selected: Set<String>) {
        var failures=0
        val remaining = selected.toMutableSet()
        while(live(g)) {
            if (remaining.isEmpty()) {
                state("Готово · выбранные файлы переданы")
                progress=progress?.copy(state="Готово",speed=0)
                emit()
                return
            }
            val items=outbox.load().filter { it.fingerprint==invite.fingerprint && it.id in remaining }
            require(items.size==remaining.size) { "Один из подготовленных файлов недоступен." }
            var socket:SSLSocket?=null
            try {
                state("Соединяюсь с ${invite.name}…");socket=dial(invite,g)
                socket.use { stream ->
                    if (!transferSocket(stream,items,invite,g) { id ->
                        remaining.remove(id)
                        outbox.remove(id)
                        pending = pending.filterNot { it.id == id }
                    }) return
                }
                failures=0
            }catch(e:Exception){if(!live(g))return;failures++;if(failures>8)throw e;state("Восстанавливаю передачу · попытка $failures/8");Thread.sleep(minOf(5000L,failures*750L))}
            finally{socket?.let{sockets.remove(it);transports.remove(it)?.let{raw->sockets.remove(raw);runCatching{raw.close()}}}}
        }
    }
    internal fun transferSocket(s: SSLSocket, items: List<UploadOutbox.Item>, invite: Invite, g: Int, acknowledged: (String)->Unit): Boolean {
        require(items.isNotEmpty() && items.all { it.fingerprint == invite.fingerprint }) { "Неверный получатель файлов" }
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
                s.soTimeout=120000 // The receiver may be checking a large partial file.
            val begin=NearbyProtocol.read(input);val offset=begin.getLong("offset");require(offset in 0..item.size)
                val completed=begin.optBoolean("done")
                require(!completed || offset==item.size) { "Неполное подтверждение файла" }
            val restart=!completed && NearbyProtocol.digest(item.file,offset) { live(g) }!=begin.getString("prefix")
            check(live(g))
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
                check(live(g))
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
            val pending=Offer(sender,new,CompletableFuture())
            synchronized(this) {
                if(!live(g))return
                offer=pending
                state("${sender.ifBlank{"Телефон"}} предлагает файлы · ${new.size}")
            }
            val accepted=try{pending.decision.get(60,TimeUnit.SECONDS)}catch(_:Exception){false}
            synchronized(this) {
                if(offer===pending)offer=null
                if(!live(g))return
                if(accepted) {
                    new.forEach{approved[it.id]=it.json().toString()}
                    state("Готовлю приём файлов…")
                } else state("Файлы не приняты. Можно отправить их снова по этому QR.")
            }
            NearbyProtocol.write(output,JSONObject().put("accept",accepted))
            if(!accepted)return
        }else NearbyProtocol.write(output,JSONObject().put("accept",true))
        val lock=power()
        val buffer=ByteArray(65536)
        try {for(entry in entries) {
            check(live(g));require(NearbyProtocol.read(input).getString("id")==entry.id)
            val offset=inbox.prepare(entry);val done=inbox.done(entry);val file=inbox.part(entry)
            val prefix=when {
                done -> ""
                file.exists() -> NearbyProtocol.digest(file) { live(g) }
                else -> NearbyProtocol.digest(ByteArrayInputStream(byteArrayOf()),0)
            }
            check(live(g))
            NearbyProtocol.write(output,JSONObject().put("offset",offset).put("done",done).put("prefix",prefix))
            socket.soTimeout=120000 // Allow the sender to check the prefix as well.
            val restart=NearbyProtocol.read(input).getBoolean("restart");var received=if(restart)0L else offset
            val started=SystemClock.elapsedRealtime();val base=received;var last=0L;socket.soTimeout=30000
            if(!done) RandomAccessFile(file,"rw").use{target ->
                target.setLength(received);target.seek(received)
                while(true){check(live(g));val n=input.readInt();if(n==0)break;require(n in 1..65536 && received+n<=entry.size)
                    require(file.parentFile!!.usableSpace>n+16L*1024*1024){"Недостаточно места"}
                    input.readFully(buffer,0,n);target.write(buffer,0,n);received+=n
                    val now=SystemClock.elapsedRealtime();if(now-last>150){last=now;update(entry.name,received,entry.size,(received-base)*1000/maxOf(1,now-started),"Приём")}
                };target.fd.sync()
            } else require(input.readInt()==0)
            if(!done) {
                update(entry.name,received,entry.size,0,"Проверка SHA-256 и сохранение")
                require(received==entry.size) { "Файл получен не полностью" }
                try { inbox.verify(entry) { live(g) } } catch (e: IllegalArgumentException) {
                    if (live(g)) file.delete()
                    throw e
                }
                check(live(g))
                publish(inbox,entry,g,buffer)
            }
            check(live(g))
            NearbyProtocol.write(output,JSONObject().put("ok",true));update(entry.name,entry.size,entry.size,0,"Готово")
        };state("Готово · файлы в Загрузки/PocketLink")}
        finally{runCatching{lock.release()}}
    }
    private fun publish(inbox: NearbyInbox,entry: NearbyProtocol.Entry,g:Int,buffer:ByteArray) {
        val resolver=context.contentResolver
        var uri=inbox.savedUri(entry)?.let(Uri::parse)
        if(uri!=null) {
            val cursor=resolver.query(uri,arrayOf(MediaStore.MediaColumns.IS_PENDING),null,null,null)
                ?: error("Не удалось проверить сохранённую копию. Повторите передачу.")
            val pending=cursor.use { if(it.moveToFirst()) it.getInt(0) else null }
            if(pending==0){inbox.complete(entry);return};if(pending==null)uri=null
        }
        if(uri==null) {
            uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply{
                // Old senders may still use all 240 bytes. Preserve their wire name
                // in the receipt so a retry will match, and shorten only the local file.
                put(MediaStore.MediaColumns.DISPLAY_NAME,NearbyProtocol.downloadName(entry.name))
                put(MediaStore.MediaColumns.MIME_TYPE,"application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/PocketLink");put(MediaStore.MediaColumns.IS_PENDING,1)
            }) ?: error("Не удалось создать файл")
            inbox.mark(entry,"uri",uri.toString())
        }
        inbox.part(entry).inputStream().use { source ->
            (resolver.openOutputStream(uri,"wt") ?: error("Не удалось открыть файл в «Загрузках»")).use { out ->
                var copied=0L
                while (true) {
                    check(live(g))
                    val count=source.read(buffer)
                    if(count<0)break
                    out.write(buffer,0,count)
                    copied+=count
                }
                check(copied==entry.size) { "Файл сохранён не полностью" }
            }
        }
        check(live(g))
        check(resolver.update(uri,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)==1) {
            "Android не подтвердил сохранение. Повторите передачу."
        }
        inbox.complete(entry)
    }
}
