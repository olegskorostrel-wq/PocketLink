package com.pocketlink.app.qa

import android.app.*
import android.os.Bundle
import android.content.Intent
import com.pocketlink.app.*
import org.json.*
import java.io.*
import java.net.*
import java.util.UUID
import java.util.concurrent.*
import javax.net.ssl.*

/** Only explicit instrumentation on the QA emulator; no physical Wi-Fi speed claims. */
object NearbyQa {
    fun run(runner:Instrumentation,options:Bundle){
        val context=runner.targetContext;Hub.init(context);NearbyTransfer.init(context)
        val reports=mutableListOf<String>();val pool=Executors.newCachedThreadPool();val created=mutableListOf<NearbyProtocol.Entry>()
        val folder=File(context.getExternalFilesDir(null),"nearby-qa").apply{mkdirs()}
        val source=File(context.cacheDir,"nearby-qa-source.bin")
        var consent=true
        val listener:()->Unit={NearbyTransfer.offer?.decision?.complete(consent);Unit}
        NearbyTransfer.observe(listener)
        val (tls,fingerprint)=NearbyIdentity.context();val token="ab".repeat(32)
        val g=NearbyTransfer::class.java.getDeclaredField("generation").apply{isAccessible=true}.getInt(NearbyTransfer)
        val invite=NearbyTransfer.Invite("QA receiver","PocketLink-QA","temporary-password",listOf("192.168.1.1"),48201,fingerprint,token)
        fun test(name:String,action:()->Unit){try{action();reports+="PASS $name"}catch(e:Throwable){reports+="FAIL $name: ${e.javaClass.simpleName}: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",reports.last()+"\n")});File(folder,"report.txt").writeText(reports.joinToString("\n"))}
        fun pair(action:(SSLSocket)->Unit) {
            val server=tls.serverSocketFactory.createServerSocket(0,1,InetAddress.getByName("127.0.0.1")) as SSLServerSocket
            val received=pool.submit<Unit>{server.accept().use{NearbyTransfer.receiveSocket(it as SSLSocket,token,g)}}
            try{
                val raw=Socket("127.0.0.1",server.localPort).apply{soTimeout=5000}
                PinnedTls.connect(raw,"127.0.0.1",fingerprint).use(action)
                received.get(130,TimeUnit.SECONDS)
            }catch(e:Exception){
                val serverError=runCatching{received.get(2,TimeUnit.SECONDS)}.exceptionOrNull()
                throw IOException("Client: ${e.message}; receiver: ${serverError?.cause?.message ?: serverError?.message}",e)
            }finally{server.close();received.cancel(true)}
        }
        fun item(bytes:Int=2*1024*1024):UploadOutbox.Item {
            source.outputStream().use{out->val block=ByteArray(65536){(it%251).toByte()};var left=bytes;while(left>0){val n=minOf(block.size,left);out.write(block,0,n);left-=n}}
            val entry=NearbyProtocol.Entry(UUID.randomUUID().toString().replace("-",""),"QA фото архив APK "+UUID.randomUUID()+".bin",source.length(),NearbyProtocol.digest(source))
            created+=entry;return UploadOutbox.Item(entry.id,entry.name,entry.size,entry.hash,fingerprint,source)
        }
        fun entry(item:UploadOutbox.Item)=created.first{it.id==item.id}
        try {
            test("QR roundtrip and private-address validation") {
                check(NearbyTransfer.Invite.parse(invite.json().toString())==invite)
                check(runCatching{NearbyTransfer.Invite.parse(invite.json().put("hosts",JSONArray(listOf("8.8.8.8"))).toString())}.isFailure)
                check(runCatching{NearbyTransfer.Invite.parse(invite.json().put("token","guess").toString())}.isFailure)
                check(!NearbyProtocol.privateHost("192.168.1.evil") && !NearbyProtocol.privateHost("127.0.0.1"))
            }
            test("bounded frames, duplicate IDs and path-safe names") {
                val bad=DataInputStream(ByteArrayInputStream(byteArrayOf(127,127,127,127)))
                check(runCatching{NearbyProtocol.read(bad)}.isFailure)
                val e=NearbyProtocol.Entry("1".repeat(32),"../../outside.apk",5,"2".repeat(64))
                check(!NearbyProtocol.entries(JSONArray(listOf(e.json()))).single().name.contains('/'))
                check(runCatching{NearbyProtocol.entries(JSONArray(listOf(e.json(),e.json())))}.isFailure)
                check(runCatching{NearbyProtocol.entries(JSONArray(listOf(e.json().put("size",NearbyProtocol.LIMIT+1))))}.isFailure)
            }
            test("durable inbox rejects changed metadata and checksum corruption") {
                val i=item(100000);val e=entry(i);val inbox=NearbyInbox(File(context.cacheDir,"nearby-qa-inbox"))
                check(inbox.prepare(e)==0L);source.copyTo(inbox.part(e),true)
                check(NearbyInbox(File(context.cacheDir,"nearby-qa-inbox")).prepare(e)==e.size);inbox.verify(e)
                check(runCatching{inbox.prepare(e.copy(hash="0".repeat(64)))}.isFailure)
                RandomAccessFile(inbox.part(e),"rw").use{it.writeByte(99)};check(runCatching{inbox.verify(e)}.isFailure);inbox.discard(e)
            }
            test("128 long UTF-8 filenames fit a bounded batch header") {
                val list=(0 until 128).map{NearbyProtocol.Entry(it.toString(16).padStart(32,'0'),"文".repeat(150),1,"a".repeat(64)).json()}
                val bytes=ByteArrayOutputStream();NearbyProtocol.write(DataOutputStream(bytes),JSONObject().put("files",JSONArray(list)))
                check(NearbyProtocol.entries(NearbyProtocol.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray()))).getJSONArray("files")).size==128)
            }
        test("long filenames keep their suffix and never split an emoji") {
            val name="а".repeat(149)+"📸"+" длинный кадр.jpeg"
            val e=NearbyProtocol.Entry("5".repeat(32),name,42L,"4".repeat(64))
            val normalized=NearbyProtocol.entries(JSONArray(listOf(e.json()))).single().name
            check(normalized.endsWith(".jpeg") && normalized.length<=150 && normalized.toByteArray().size<=240)
            check(String(normalized.toByteArray())==normalized)
            check(NearbyProtocol.entries(JSONArray(listOf(e.copy(name="..").json()))).single().name=="file")
        }
        test("truncation cannot turn an ordinary name into a dot-only wire name") {
            for (raw in listOf("."+" ".repeat(200)+"a", ".."+" ".repeat(200)+"a")) {
                val name = NearbyProtocol.fileName(raw)
                check(name=="file")
                val entry = NearbyProtocol.Entry("5".repeat(32), name, 42L, "4".repeat(64))
                check(NearbyProtocol.entries(JSONArray(listOf(entry.json()))).single().name==name)
            }
        }
        test("new file names reserve MediaStore staging bytes, legacy wire names stay unchanged") {
            for (raw in listOf("я".repeat(118)+".bin", "📸".repeat(59)+".bin", "文".repeat(89)+".bin")) {
                val old = NearbyProtocol.fileName(raw)
                val name = NearbyProtocol.downloadName(raw)
                check(old.toByteArray().size in 237..240 && old.endsWith(".bin"))
                check(name.toByteArray().size in 221..224 && name.endsWith(".bin"))
                check(name == NearbyProtocol.downloadName(old))
                check(name == NearbyProtocol.fileName(name))
                check(String(name.toByteArray()) == name)
            }
        }
        test("old names and offsets resume and cancelled verification keeps the partial") {
            val name="я".repeat(165)+".jpeg"
            val i=item(70000)
            val long=entry(i).copy(name=name)
            val inbox=NearbyInbox(File(context.cacheDir,"nearby-qa-inbox"))
            val current=NearbyProtocol.entries(JSONArray(listOf(long.json()))).single()
            val old=long.copy(name=name.take(150))
            try {
                check(inbox.prepare(old)==0L)
                source.copyTo(inbox.part(old),true)
                check(inbox.prepare(current)==current.size)
                check(runCatching{inbox.verify(current){false}}.isFailure)
                check(inbox.part(current).length()==current.size)
                inbox.verify(current)
            } finally { inbox.discard(current) }
        }
        test("a queue for a different phone is refused before opening a stream") {
            val i=item(256).copy(fingerprint="0".repeat(64))
            (SSLSocketFactory.getDefault().createSocket() as SSLSocket).use { socket ->
                check(runCatching{NearbyTransfer.transferSocket(socket,listOf(i),invite,g){}}.exceptionOrNull() is IllegalArgumentException)
            }
        }
            test("partial cleanup cannot remove changed or completed copies") {
                val inbox=NearbyInbox(File(context.cacheDir,"nearby-qa-inbox"))
                val entry=entry(item(71000))
                try {
                    inbox.prepare(entry)
                    val before=inbox.partials().single{it.entry.id==entry.id}
                    inbox.part(entry).writeBytes(ByteArray(4096))
                    check(!inbox.removePartial(before){error("No media was staged")})
                    val partial=inbox.partials().single{it.entry.id==entry.id}
                    check(partial.bytes==4096L)
                    inbox.complete(entry)
                    check(!inbox.removePartial(partial){error("Already saved")})
                    check(inbox.done(entry))
                } finally { inbox.discard(entry) }
            }
            if(context.packageName=="com.pocketlink.app.qa1220.remote.reconnectqa" && android.os.Build.MODEL.contains("sdk",true)) {
                test("two truncated names survive the queue, Downloads collision and retry") {
                    val folderName = "qa-fallback-" + UUID.randomUUID()
                    val queue = UploadOutbox(context,folderName)
                    val inbox = NearbyInbox(File(context.filesDir,"nearby-inbox"))
                    val resolver = context.contentResolver
                    try {
                        val items = listOf(".", "..").mapIndexed { index, prefix ->
                            val name = NearbyProtocol.downloadName(prefix+" ".repeat(200)+"a")
                            check(name == "file")
                            queue.enqueue(name,fingerprint) { ByteArray(971+index) { (it+index).toByte() }.inputStream() }
                        }
                        val loaded = UploadOutbox(context,folderName).load().associateBy { it.id }
                        val pending = items.map { loaded.getValue(it.id) }
                        check(pending.all { it.name=="file" })
                        val entries = pending.map { NearbyProtocol.Entry(it.id,it.name,it.size,it.hash) }
                        created.addAll(entries)
                        fun deliver() {
                            val receipts = mutableListOf<String>()
                            pair { check(NearbyTransfer.transferSocket(it,pending,invite,g) { id -> receipts.add(id) }) }
                            check(receipts == entries.map { it.id })
                        }
                        deliver()
                        val uris = entries.map { requireNotNull(inbox.savedUri(it)) }
                        check(uris.distinct().size == 2)
                        deliver()
                        check(entries.map { inbox.savedUri(it) } == uris)
                        val names = entries.mapIndexed { index, e ->
                            val uri = android.net.Uri.parse(uris[index])
                            check(uri.scheme=="content" && uri.authority=="media")
                            requireNotNull(resolver.openInputStream(uri)).use {
                                check(NearbyProtocol.digest(it,e.size)==e.hash && it.read()==-1)
                            }
                            val column = android.provider.MediaStore.MediaColumns.DISPLAY_NAME
                            requireNotNull(resolver.query(uri,arrayOf(column),null,null,null)).use {
                                check(it.moveToFirst())
                                it.getString(0)
                            }
                        }
                        check(names.distinct().size==2 && names.all { it.startsWith("file") })
                    } finally {
                        queue.load().forEach { queue.remove(it.id) }
                    }
                }
                test("pending MediaStore row can be cleared, published Download and receipt remain") {
                    val resolver=context.contentResolver
                    val base=android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    val flag=android.provider.MediaStore.MediaColumns.IS_PENDING
                    val inbox=NearbyInbox(File(context.filesDir,"nearby-inbox"))
                    val rows=mutableListOf<android.net.Uri>()
                    val work=mutableListOf<NearbyProtocol.Entry>()
                    fun present(uri:android.net.Uri)=resolver.query(uri,arrayOf(flag),null,null,null)!!.use { it.moveToFirst() }
                    try {
                        for(idx in 0..1) {
                            val e=entry(item(512))
                            work+=e
                            inbox.prepare(e)
                            source.copyTo(inbox.part(e),true)
                            val uri=checkNotNull(resolver.insert(base,android.content.ContentValues().apply{
                                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,e.name)
                                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,"Download/PocketLink")
                                put(android.provider.MediaStore.MediaColumns.MIME_TYPE,"application/octet-stream")
                                put(flag,1)
                            }))
                            rows+=uri
                            inbox.mark(e,"uri",uri.toString())
                            resolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out) } }
                            if(idx==1)check(resolver.update(uri,android.content.ContentValues().apply{put(flag,0)},null,null)==1)
                        }
                        val selection=inbox.partials().filter { it.entry.id in work.map { e->e.id } }
                        check(selection.size==2 && rows.all{present(it)})
                        runner.runOnMainSync { NearbyTransfer.removeIncomplete(selection) }
                        val until=android.os.SystemClock.elapsedRealtime()+5000L
                        while(NearbyTransfer.clearing && android.os.SystemClock.elapsedRealtime()<until)Thread.sleep(25)
                        check(!present(rows.first()) && !inbox.part(work.first()).exists()){"Pending row not cleared"}
                        check(present(rows.last()) && inbox.done(work.last())){"Published download lost"}
                        resolver.openInputStream(rows.last())!!.use { check(NearbyProtocol.digest(it,512L)==work.last().hash) }
                    } finally {
                        rows.forEach { uri-> runCatching{resolver.delete(uri,null,null)} }
                        work.forEach { inbox.discard(it) }
                    }
                }
            }
            test("TLS pin rejects a different receiver certificate") {
                val server=tls.serverSocketFactory.createServerSocket(0,1,InetAddress.getByName("127.0.0.1")) as SSLServerSocket
                val remote=pool.submit{runCatching{(server.accept() as SSLSocket).use{it.startHandshake()}}}
                try{val raw=Socket("127.0.0.1",server.localPort).apply{soTimeout=3000};check(runCatching{PinnedTls.connect(raw,"127.0.0.1","0".repeat(64))}.isFailure)}finally{server.close();remote.cancel(true)}
            }
            test("wrong invitation secret rejected before consent or files") {
                var accepted=false
                val i=item(100)
                check(runCatching{pair{s->val output=DataOutputStream(s.outputStream);NearbyProtocol.write(output,JSONObject().put("v",1).put("token","wrong").put("files",JSONArray(listOf(entry(i).json()))));accepted=runCatching{NearbyProtocol.read(DataInputStream(s.inputStream)).optBoolean("accept")}.getOrDefault(false)}}.isFailure)
                check(!accepted)
            }
            test("explicit receiver refusal retains sender queue") {
                consent=false;val i=item();var acknowledged=false
                pair{s->check(!NearbyTransfer.transferSocket(s,listOf(i),invite,g){acknowledged=true})}
                check(!acknowledged);consent=true
            }
            test("real TLS batch transfers binary and empty files without compression") {
                val a=item();val copy=File(context.cacheDir,"nearby-qa-copy.bin");source.copyTo(copy,true)
                val b=item(0);var ack=0
                pair{s->check(NearbyTransfer.transferSocket(s,listOf(a.copy(file=copy),b),invite,g){ack++})}
                check(ack==2);val inbox=NearbyInbox(File(context.filesDir,"nearby-inbox"));check(inbox.done(entry(a)) && inbox.done(entry(b)));copy.delete()
            }
            test("repeat after lost acknowledgement is idempotent") {
                val a=created.first{it.size==2L*1024*1024};val inbox=NearbyInbox(File(context.filesDir,"nearby-inbox"))
                // Choose a receipt from the preceding successful transfer, not a rejected offer.
                val done=created.first{runCatching{inbox.done(it)}.getOrDefault(false) && it.size>0}
                source.outputStream().use{out->repeat((done.size/65536).toInt()){out.write(ByteArray(65536){(it%251).toByte()})}}
                val before=inbox.savedUri(done)
                pair{s->check(NearbyTransfer.transferSocket(s,listOf(UploadOutbox.Item(done.id,done.name,done.size,done.hash,fingerprint,source)),invite,g){})}
                check(inbox.savedUri(done)==before)
            }
            test("actual socket interruption resumes from persisted offset") {
                val i=item(8*1024*1024);val e=entry(i);val inbox=NearbyInbox(File(context.filesDir,"nearby-inbox"))
                check(runCatching{pair{s->
                    val out=DataOutputStream(BufferedOutputStream(s.outputStream));val input=DataInputStream(s.inputStream)
                    NearbyProtocol.write(out,JSONObject().put("v",1).put("sender","QA sender").put("token",token).put("files",JSONArray(listOf(e.json()))))
                    check(NearbyProtocol.read(input).getBoolean("accept"));NearbyProtocol.write(out,JSONObject().put("id",e.id));NearbyProtocol.read(input)
                    NearbyProtocol.write(out,JSONObject().put("restart",false));source.inputStream().use{file->repeat(8){val bytes=ByteArray(65536);file.read(bytes);out.writeInt(bytes.size);out.write(bytes)}};out.flush()
                    // Closing without end-of-file simulates an interrupted live TCP stream.
                }}.isFailure)
                val offset=inbox.prepare(e);check(offset>0 && offset<e.size)
                pair{s->check(NearbyTransfer.transferSocket(s,listOf(i),invite,g){})};check(inbox.done(e))
            }
            test("corrupt partial restarts safely instead of appending") {
                val i=item();val e=entry(i);val inbox=NearbyInbox(File(context.filesDir,"nearby-inbox"));inbox.prepare(e);inbox.part(e).writeBytes(ByteArray(65000){42})
                pair{s->check(NearbyTransfer.transferSocket(s,listOf(i),invite,g){})};check(inbox.done(e))
            }
            test("old 240-byte partial publishes to Downloads and keeps the original receipt") {
                val oldName = "я".repeat(118)+".bin"
                val a = item(70000).copy(name=oldName)
                val old = entry(a).copy(name=oldName)
                created[created.lastIndex] = old
                val inbox = NearbyInbox(File(context.filesDir,"nearby-inbox"))
                check(inbox.prepare(old)==0L)
                inbox.part(old).writeBytes(source.inputStream().use { it.readBytes().copyOf(65536) })
                check(inbox.prepare(old)==65536L)
                fun deliver() {
                    var ack = 0
                    pair { s -> check(NearbyTransfer.transferSocket(s,listOf(a),invite,g) { ack++ }) }
                    check(ack==1 && inbox.done(old))
                }
                deliver()
                val uri = android.net.Uri.parse(requireNotNull(inbox.savedUri(old)))
                val resolver = context.contentResolver
                val nameColumn = android.provider.MediaStore.MediaColumns.DISPLAY_NAME
                requireNotNull(resolver.query(uri,arrayOf(nameColumn),null,null,null)).use {
                    check(it.moveToFirst())
                    val saved = it.getString(0)
                    check(saved.startsWith("я".repeat(110)) && saved.endsWith(".bin"))
                }
                requireNotNull(resolver.openInputStream(uri)).use {
                    check(NearbyProtocol.digest(it,old.size)==old.hash && it.read()==-1)
                }
                deliver()
                check(inbox.savedUri(old)==uri.toString() && inbox.prepare(old)==old.size)
            }
            test("persistent outgoing queue remains bound to receiver identity") {
                val queue=UploadOutbox(context,"nearby-qa-outbox");val stored=queue.enqueue("QA file.zip",fingerprint){ByteArrayInputStream(byteArrayOf(1,2,3))}
                check(UploadOutbox(context,"nearby-qa-outbox").load().single().fingerprint==fingerprint);queue.remove(stored.id)
            }
            if(options.getString("large")=="true") test("1 GiB loopback TLS throughput; not radio performance") {
                val i=item(1024*1024*1024);val started=System.nanoTime();pair{s->check(NearbyTransfer.transferSocket(s,listOf(i),invite,g){})}
                reports+="MEASUREMENT emulator loopback total seconds="+((System.nanoTime()-started)/1e9)
            }
            test("nearby screen renders without a Windows connection") {
                fun field(name:String,value:Any?){NearbyTransfer::class.java.getDeclaredField(name).apply{isAccessible=true}.set(NearbyTransfer,value)}
                field("progress",null);field("status","Отправляйте любые файлы напрямую между телефонами")
                fun shot(name:String){Thread.sleep(800);runner.uiAutomation.takeScreenshot()?.let{bitmap->File(folder,name+".png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}}
                val act=runner.startActivitySync(Intent(context,NearbyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NearbyActivity
                runner.waitForIdleSync()
                shot("nearby-idle")
                val refresh=NearbyActivity::class.java.getDeclaredMethod("render").apply{isAccessible=true}
                runner.runOnMainSync{
                    NearbyTransfer.discoveryNotice("Bluetooth недоступен. Используйте QR")
                    refresh.invoke(act)
                    val statusView=NearbyActivity::class.java.getDeclaredField("status").apply{isAccessible=true}.get(act) as android.widget.TextView
                    check(statusView.text.contains("Bluetooth недоступен"))
                    NearbyTransfer.discoveryNotice("")
                    val start=NearbyActivity::class.java.getDeclaredMethod("startDiscovery").apply{isAccessible=true}
                    val timer=NearbyActivity::class.java.getDeclaredField("scanTimeout").apply{isAccessible=true}
                    val handler=NearbyActivity::class.java.getDeclaredField("scanHandler").apply{isAccessible=true}.get(act) as android.os.Handler
                    val devices=NearbyActivity::class.java.getDeclaredField("devices").apply{isAccessible=true}.get(act) as android.widget.LinearLayout
                    fun scan(): Runnable? {
                        start.invoke(act)
                        val current=timer.get(act) as? Runnable
                        if(current!=null)check(handler.hasCallbacks(current))
                        else {
                            val hint=(devices.getChildAt(0) as android.widget.TextView).text.toString()
                            check("QR" in hint && "Ищу" !in hint)
                        }
                        return current
                    }
                    val first=scan()
                    val second=scan()
                    if(first!=null)check(first!==second && !handler.hasCallbacks(first))
                    NearbyActivity::class.java.getDeclaredMethod("stopDiscovery").apply{isAccessible=true}.invoke(act)
                    check((second==null || !handler.hasCallbacks(second)) && timer.get(act)==null)
                }
                shot("nearby-discovery")
                runner.runOnMainSync{
                    field("busy",true);field("sending",true)
                    field("recipient",invite.copy(name="Samsung Galaxy M21"));field("status","Передача на Samsung Galaxy M21")
                    field("progress",NearbyTransfer.Progress("Фото и видео.zip",384000000,1073741824,18500000,"Отправка"));refresh.invoke(act)
                };shot("nearby-progress-preview")
                runner.runOnMainSync{field("sending",false);field("invitation",invite);field("recipient",null);field("progress",null);field("status","Готов к приёму · покажите QR отправителю");refresh.invoke(act)}
                shot("nearby-qr-preview")
                runner.runOnMainSync{field("invitation",null);field("offer",NearbyTransfer.Offer("iQOO 13",listOf(NearbyProtocol.Entry("1".repeat(32),"Фото и видео.zip",1073741824,"2".repeat(64))),CompletableFuture()));refresh.invoke(act)}
                shot("nearby-consent-preview")
                runner.runOnMainSync{field("offer",null);field("recipient",null);field("busy",false);act.finish()}
            }
            test("system multi-file share asks recipient and routes only to phone") {
                val before=Hub.transfers().size
                val intent=Intent(context,MainActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE).setType("application/octet-stream").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM,arrayListOf(android.net.Uri.fromFile(source),android.net.Uri.fromFile(source)))
                val act=runner.startActivitySync(intent) as MainActivity;runner.waitForIdleSync()
                val dialog=MainActivity::class.java.getDeclaredField("shareDialog").apply{isAccessible=true}.get(act) as AlertDialog
                check(dialog.isShowing)
                val monitor=runner.addMonitor(NearbyActivity::class.java.name,null,false)
                runner.runOnMainSync {
                    val list=dialog.listView
                    val pos=(0 until list.count).single { (list.getItemAtPosition(it) as FileShareTargets.Choice).nearby }
                    list.performItemClick(list.getChildAt(pos-list.firstVisiblePosition),pos,pos.toLong())
                }
                val nearby=runner.waitForMonitorWithTimeout(monitor,4000) as? NearbyActivity ?: error("No phone recipient screen")
                runner.removeMonitor(monitor);runner.waitForIdleSync()
                val shared=NearbyActivity::class.java.getDeclaredField("shared").apply{isAccessible=true}.get(nearby) as List<*>
                check(shared.size==2 && Hub.transfers().size==before)
                runner.runOnMainSync{nearby.finish();act.finish()}
            }
            test("foreground transfer service starts with a visible user session") {
                val act=runner.startActivitySync(Intent(context,NearbyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NearbyActivity
                runner.runOnMainSync{context.startForegroundService(Intent(context,NearbyService::class.java))}
                Thread.sleep(600)
                @Suppress("DEPRECATION") val services=(context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as ActivityManager).getRunningServices(50)
                check(services.any{it.service.className==NearbyService::class.java.name && it.foreground})
                context.stopService(Intent(context,NearbyService::class.java))
                runner.runOnMainSync{act.finish()}
            }
        }finally{
            NearbyTransfer.unobserve(listener);pool.shutdownNow();source.delete()
            val inbox=NearbyInbox(File(context.filesDir,"nearby-inbox"))
            created.forEach{e->runCatching{inbox.savedUri(e)?.let{context.contentResolver.delete(android.net.Uri.parse(it),null,null)}};inbox.discard(e)}
        }
        File(folder,"report.txt").writeText(reports.joinToString("\n"))
        runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",reports.joinToString("\n"))})
    }
}
