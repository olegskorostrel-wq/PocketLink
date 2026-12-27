package com.pocketlink.app.qa

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/** Two independent Android UIDs. Only a disposable QA pair can run this loopback test. */
internal class NearbyPeersQa(private val runner: Instrumentation, private val options: Bundle) {
    private val context = runner.targetContext
    private val ticket = options.getString("ticket","")
    private val prefix = "PL-"+ticket.take(8)
    private val token = ticket.repeat(2)
    private val reports = mutableListOf<String>()
    private val host = "127.0.0.1"
    private val generation get() = NearbyTransfer::class.java.getDeclaredField("generation")
        .apply { isAccessible=true }.getInt(NearbyTransfer)

    private fun pass(label: String) {
        reports+="PASS $label"
        runner.sendStatus(0,Bundle().apply { putString("stream",reports.last()+"\n") })
    }

    fun run() {
        try {
            val receiving=options.getString("nearbyPeers")=="receiver"
            val pkg=if(receiving) "com.pocketlink.app.qa1220.remote.reconnectqa" else "com.pocketlink.app.qa1220.controls"
            check(context.packageName==pkg && android.os.Build.MODEL.contains("sdk",true))
            check(ticket.matches(Regex("[a-f0-9]{32}")))
            Hub.init(context)
            Prefs.autoConnect=false
            NearbyTransfer.init(context)
            if(receiving) receive() else send()
        } catch(e: Throwable) {
            val cause=e.cause ?: e
            val site=cause.stackTrace.firstOrNull{it.fileName?.startsWith("Nearby")==true}
            reports+="FAIL ${cause.javaClass.simpleName} ${site?.fileName} ${site?.lineNumber}"
        }
        runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply{putString("stream",reports.joinToString("\n",postfix="\n"))})
    }

    private fun send() {
        val fp=options.getString("fp","")
        val port=options.getString("port","0").toInt()
        check(options.getString("uid","0").toInt().let { it>=10000 && it!=Process.myUid() })
        check(fp.matches(Regex("[a-f0-9]{64}")) && port in 1024..65535)
        check(NearbyIdentity.context().second != fp)
        pass("independent app UIDs and keystore identities")
        val invite=NearbyTransfer.Invite("QA","QA","qa-only-123",listOf(host),port,fp,token)
        fun connect(use: (SSLSocket)->Unit) {
            Socket(host,port).use { raw ->
                raw.soTimeout=15000
                PinnedTls.connect(raw,host,fp).use(use)
            }
        }
        val queue=UploadOutbox(context,"qa-peers-$ticket")
        val added=mutableListOf<UploadOutbox.Item>()
        fun add(name:String,size:Int)=queue.enqueue(NearbyProtocol.downloadName("$prefix-$name"),fp) {
            ByteArray(size){ (it*17+23).toByte() }.inputStream()
        }.also { added+=it }
        fun reload()=UploadOutbox(context,"qa-peers-$ticket").load()
        try {
            val declined=add("отказ.txt",731)
            connect { socket ->
                check(!NearbyTransfer.transferSocket(socket,listOf(declined),invite,generation){error("early receipt")})
            }
            check(reload().single().id==declined.id)
            pass("a real refusal keeps the staged copy")
            val media=add("архив "+"📷".repeat(84)+".bin",1024*1024+721)
            check(media.name.toByteArray().size in 221..224 && media.name.endsWith("📷.bin"))
            val group=listOf(media)+(2..9).map { add("документ-$it.txt",if(it==9)0 else it*33) }
            val entries=group.map { NearbyProtocol.Entry(it.id,it.name,it.size,it.hash) }
            connect { socket ->
                val out=DataOutputStream(socket.outputStream)
                val input=DataInputStream(socket.inputStream)
                NearbyProtocol.write(out,JSONObject().put("v",1).put("sender","Тестовый планшет").put("token",token)
                    .put("files",JSONArray(entries.map { it.json() })))
                check(NearbyProtocol.read(input).getBoolean("accept"))
                NearbyProtocol.write(out,JSONObject().put("id",media.id))
                check(NearbyProtocol.read(input).getLong("offset")==0L)
                NearbyProtocol.write(out,JSONObject().put("restart",false))
                val bytes=ByteArray(65536)
                media.file.inputStream().use { DataInputStream(it).readFully(bytes) }
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
                // Close before the EOF frame. No sender-side receipt is retained.
            }
            pass("interrupted TLS stream at 65536 bytes with a ${media.name.toByteArray().size}-byte UTF-8 name")
            val back=reload().associateBy { it.id }
            val pending=group.map { back.getValue(it.id) }
            check(pending.first().name==media.name)
            val receipts=mutableListOf<String>()
            connect { socket ->
                check(NearbyTransfer.transferSocket(socket,pending,invite,generation) { id ->
                    receipts+=id
                    if(id!=media.id)queue.remove(id) // Simulate exit before one receipt is committed.
                })
            }
            check(receipts==group.map { it.id } && reload().size==2)
            pass("all nine confirmed in order including a zero byte file")
            connect { socket ->
                val saved=reload().single { it.id==media.id }
                check(NearbyTransfer.transferSocket(socket,listOf(saved),invite,generation) { id->queue.remove(id) })
            }
            check(reload().single().id==declined.id)
            pass("retry after a lost receipt never resends the earlier refusal")
        } finally {
            added.forEach { queue.remove(it.id) }
            File(context.filesDir,"qa-peers-$ticket").delete()
        }
    }

    private fun receive() {
        val (tls,fp)=NearbyIdentity.context()
        val inbox=NearbyInbox(File(context.filesDir,"nearby-inbox"))
        val ready=File(context.filesDir,"$ticket.ready")
        val created=mutableListOf<NearbyProtocol.Entry>()
        val pool=Executors.newSingleThreadExecutor()
        val hostSocket=tls.serverSocketFactory.createServerSocket(0,2,InetAddress.getByName(host)) as SSLServerSocket
        hostSocket.soTimeout=24000
        val g=generation
        val activity=runner.startActivitySync(Intent(context,NearbyActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NearbyActivity
        val dialogField=activity.javaClass.getDeclaredField("dialog").apply { isAccessible=true }
        fun decide(accept:Boolean) {
            var dialog:AlertDialog?=null
            val until=android.os.SystemClock.elapsedRealtime()+8000
            while(dialog==null && android.os.SystemClock.elapsedRealtime()<until) {
                Thread.sleep(80)
                runner.runOnMainSync { dialog=(dialogField.get(activity) as? AlertDialog)?.takeIf{it.isShowing} }
            }
            val shown=checkNotNull(dialog)
            val actual=checkNotNull(NearbyTransfer.offer)
            check(actual.entries.all { it.name.startsWith(prefix+"-") })
            if(accept) {
                created+=actual.entries
                check(created.size==9 && created.last().size==0L)
            } else check(actual.entries.single().name.endsWith("отказ.txt"))
            val choice=if(accept) AlertDialog.BUTTON_POSITIVE else AlertDialog.BUTTON_NEGATIVE
            var displayed=false
            var pressed=false
            runner.waitForIdleSync()
            Thread.sleep(320)
            val shot=checkNotNull(runner.uiAutomation.takeScreenshot())
            try {
                val path=File(context.getExternalFilesDir(null),"peers-$ticket").apply { mkdirs() }
                File(path,if(accept)"accept.png" else "decline.png").outputStream().use {
                    check(shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                }
            } finally { shot.recycle() }
            runner.runOnMainSync {
                val message=shown.findViewById<TextView>(android.R.id.message)?.text.toString()
                displayed=actual.entries.all { message.contains(it.name) }
                if(displayed)pressed=shown.getButton(choice).performClick()
            }
            check(displayed && pressed)
        }
        try {
            val partial=File(context.filesDir,"$ticket.tmp")
            partial.writeText("${hostSocket.localPort} $fp ${Process.myUid()}")
            check(partial.renameTo(ready))
            var saved:String?=null
            repeat(4) { round ->
                (hostSocket.accept() as SSLSocket).use { socket ->
                    check(socket.inetAddress.isLoopbackAddress)
                    val worker=pool.submit<Unit> { NearbyTransfer.receiveSocket(socket,token,g) }
                    if(round<2)decide(round==1)
                    val result=runCatching { worker.get(25,TimeUnit.SECONDS) }
                    when(round) {
                        0 -> { result.getOrThrow();pass("the Android decline button rejected the offer") }
                        1 -> {
                            check(result.isFailure && worker.isDone)
                            check(inbox.part(created.first()).length()==65536L)
                            check(created.none { inbox.done(it) })
                            pass("nine names visible to Android consent and exact offset retained")
                        }
                        2 -> {
                            result.getOrThrow()
                            for(entry in created) {
                                check(inbox.done(entry) && !inbox.part(entry).exists())
                                val uri=Uri.parse(requireNotNull(inbox.savedUri(entry)))
                                check(uri.scheme=="content" && uri.authority=="media")
                                checkNotNull(context.contentResolver.openInputStream(uri)).use {
                                    check(NearbyProtocol.digest(it,entry.size)==entry.hash && it.read()==-1)
                                }
                            }
                            saved=inbox.savedUri(created.first())
                            pass("nine Downloads checked byte count and SHA-256 after reconnect")
                        }
                        else -> {
                            result.getOrThrow()
                            check(NearbyTransfer.offer==null && saved!=null && saved==inbox.savedUri(created.first()))
                            pass("replayed file kept its existing MediaStore receipt with no duplicate")
                        }
                    }
                }
            }
        } finally {
            ready.delete()
            hostSocket.close()
            NearbyTransfer.offer?.decision?.complete(false)
            pool.shutdownNow()
            pool.awaitTermination(3,TimeUnit.SECONDS)
            runner.runOnMainSync { activity.finish() }
            for(entry in created) {
                if(!entry.name.startsWith(prefix+"-"))continue
                runCatching { inbox.savedUri(entry) }.getOrNull()?.let { text ->
                    val uri=Uri.parse(text)
                    check(uri.scheme=="content" && uri.authority=="media")
                    check(context.contentResolver.delete(uri,null,null)==1)
                }
                inbox.discard(entry)
            }
        }
        pass("only the received disposable files were removed")
    }
}
