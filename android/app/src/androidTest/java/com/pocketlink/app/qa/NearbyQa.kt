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
                    start.invoke(act);val first=timer.get(act) as Runnable
                    check(handler.hasCallbacks(first))
                    start.invoke(act);val second=timer.get(act) as Runnable
                    check(first!==second && !handler.hasCallbacks(first) && handler.hasCallbacks(second))
                    NearbyActivity::class.java.getDeclaredMethod("stopDiscovery").apply{isAccessible=true}.invoke(act)
                    check(!handler.hasCallbacks(second) && timer.get(act)==null)
                }
                runner.runOnMainSync{
                    field("recipient",invite.copy(name="Samsung Galaxy M21"));field("status","Передача на Samsung Galaxy M21")
                    field("progress",NearbyTransfer.Progress("Фото и видео.zip",384000000,1073741824,18500000,"Отправка"));refresh.invoke(act)
                };shot("nearby-progress-preview")
                runner.runOnMainSync{field("invitation",invite);field("recipient",null);field("progress",null);field("status","Готов к приёму · покажите QR отправителю");refresh.invoke(act)}
                shot("nearby-qr-preview")
                runner.runOnMainSync{field("invitation",null);field("offer",NearbyTransfer.Offer("iQOO 13",listOf(NearbyProtocol.Entry("1".repeat(32),"Фото и видео.zip",1073741824,"2".repeat(64))),CompletableFuture()));refresh.invoke(act)}
                shot("nearby-consent-preview")
                runner.runOnMainSync{field("offer",null);field("recipient",null);act.finish()}
            }
            test("system multi-file share asks recipient and routes only to phone") {
                val before=Hub.transfers().size
                val intent=Intent(context,MainActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE).setType("application/octet-stream").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM,arrayListOf(android.net.Uri.fromFile(source),android.net.Uri.fromFile(source)))
                val act=runner.startActivitySync(intent) as MainActivity;runner.waitForIdleSync()
                val dialog=MainActivity::class.java.getDeclaredField("shareDialog").apply{isAccessible=true}.get(act) as AlertDialog
                check(dialog.isShowing)
                val monitor=runner.addMonitor(NearbyActivity::class.java.name,null,false)
                runner.runOnMainSync{dialog.listView.performItemClick(dialog.listView.getChildAt(1),1,1)}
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
