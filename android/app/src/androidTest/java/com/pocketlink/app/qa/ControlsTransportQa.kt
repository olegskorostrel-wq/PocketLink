package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Real TLS client, synthetic Windows sources, no Android or host system clipboard access. */
internal object ControlsTransportQa {
    fun run(runner: Instrumentation) {
        val ctx = runner.targetContext
        val report = mutableListOf<String>()
        val replies = LinkedBlockingQueue<JSONObject>()
        fun reply(type: String): JSONObject {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
            while (true) {
                val m = replies.poll((end-System.nanoTime()).coerceAtLeast(0),TimeUnit.NANOSECONDS) ?: error("timeout for $type")
                when (val t=m.optString("t")) {
                    type -> return m
                    "config","pc.status" -> continue
                    else -> error("unexpected $t instead of $type")
                }
            }
        }
        val client = PcConnection(object : PcConnection.Listener {
            override fun onConnected(host:String) {}
            override fun onDisconnected(reason:String) { replies.offer(JSONObject().put("t","disconnect")) }
            override fun onAuthFailed(reason:Int) { replies.offer(JSONObject().put("t","authentication failed")) }
            override fun onClipboard(text:String) { replies.offer(JSONObject().put("t","unexpected legacy clipboard")) }
            override fun onJson(msg:JSONObject) { replies.offer(msg) }
            override fun onScreen(jpeg:ByteArray) {}
            override fun onTransfer(t:Transfer) {}
            override fun openIncomingFile(name:String,size:Long):IncomingTarget? = null
        })
        try {
            check(ctx.packageName=="com.pocketlink.app.qa1220.controls" && android.os.Build.MODEL.contains("sdk",true))
            val fixture=File(ctx.getExternalFilesDir(null),"local-pc.json")
            val cfg=JSONObject(fixture.readText())
            check(fixture.delete())
            val pc=cfg.getString("fingerprint")
            check(pc.matches(Regex("[a-f0-9]{64}")) && cfg.getInt("stage")==10)
            Hub.init(ctx)
            client.connect("127.0.0.1", Proto.AUTH_PIN, cfg.getString("code").substringBefore('.').toByteArray(),
                "emulator-transfer-check","PocketLink QA",pc,permitRelay=false)
            check(reply("hello").optBoolean("shareTextAck"))
            check(client.connectedTo(pc) && !client.viaRelay)
            client.sendJson(JSONObject().put("t","hello").put("clipboardAck",true).put("name","Fixture"))
            report += "PASS authenticated test PC only"
            // The console must explicitly acknowledge the memory-only store before any timer test.
            client.sendJson(JSONObject().put("t","qa.files.timer.backend"))
            val env=reply("qa.timer.fixture")
            check(env.getBoolean("memory") && env.getBoolean("simulatedDesktop"))
            // This client feeds a fake notification object and a counter. Never invoke a real PendingIntent.
            val notification=JSONObject().put("key","demo-notification").put("revision","demo-v1")
                .put("actions",org.json.JSONArray().put("Открыть")).put("reply",true)
            client.sendJson(JSONObject().put("t","qa.files.note"))
            val command=reply("notif.reply")
            check(command.getString("key")=="demo-notification" && command.getString("requestId")=="qa-notif")
            var calls=0
            fun dispatch(m:JSONObject, current:JSONObject?=notification, allowed:Boolean=true, fail:Boolean=false) =
                NotificationCommand.run(m.getString("t"),m,current,{allowed}) {
                    if(fail)error("fixture")
                    calls++
                }
            fun changed(key:String,value:Any)=JSONObject(command.toString()).put(key,value)
            check(dispatch(changed("revision","older"))?.optString("reason")=="stale")
            check(dispatch(changed("key","other"))?.optBoolean("ok")==false)
            check(dispatch(command,current=null)?.optBoolean("ok")==false)
            check(dispatch(changed("text"," "))?.optBoolean("ok")==false)
            check(dispatch(command,allowed=false)?.optString("reason")=="denied")
            check(dispatch(command,fail=true)?.optBoolean("ok")==false)
            check(dispatch(changed("t","notif.action").put("idx",2))?.optBoolean("ok")==false)
            check(calls==0)
            report += "PASS stale, revoked, missing, invalid and failed notification actions stay unconfirmed"
            val ack=checkNotNull(dispatch(command))
            check(ack.getBoolean("ok") && !ack.has("text") && ack.getString("requestId")=="qa-notif" && calls==1)
            client.sendJson(ack)
            check(dispatch(changed("t","notif.action").put("idx",0))?.optBoolean("ok")==true)
            check(dispatch(changed("t","notif.dismiss"))?.optBoolean("ok")==true)
            val legacyNotification=JSONObject(command.toString()).apply { remove("requestId");remove("revision") }
            check(dispatch(legacyNotification)==null && calls==4)
            report += "PASS simulated notification reply over TLS, action, dismissal and old client compatibility"
            // Hold the fake DDC read open. Requests below must still be served on this very socket.
            fun query(kind:String,tag:String="") = client.sendJson(JSONObject().put("t",kind).put("requestId",tag))
            query("monitor.brightness.get","first")
            query("qa.files.monitor.wait")
            reply("qa.monitor.waiting")
            query("monitor.brightness.get","second")
            val busy=reply("busy")
            check(busy.optString("requestId")=="second" && busy.optString("for")=="monitor.brightness.get")
            query("desktop.get","snapshot")
            val desktop=reply("desktop.state")
            check(desktop.getString("requestId")=="snapshot")
            val win=desktop.getJSONArray("windows").getJSONObject(0)
            check(win.getString("id")=="fake")
            fun closeFake(title:String) = client.sendJson(JSONObject().put("t","desktop.act").put("id","fake")
                .put("action","close").put("expectedTitle",title))
            closeFake("Другой документ")
            check(reply("desktop.notice").getString("message").isNotBlank())
            closeFake(win.getString("title"))
            query("qa.files.monitor.release")
            val list=reply("monitor.brightness")
            check(list.getString("requestId")=="first")
            val panel=list.getJSONArray("items").getJSONObject(0)
            check(panel.getInt("value")==55 && panel.getInt("id")==3)
            fun setFake(level:Int,token:String) = client.sendJson(JSONObject().put("t","monitor.brightness.set")
                .put("id",3).put("target",token).put("value",level))
            setFake(76,"replacement")
            check(reply("desktop.notice").getString("for")=="monitor.brightness.set")
            setFake(20,panel.getString("target"))
            query("qa.files.monitor.level")
            check(reply("qa.monitor.level").getInt("value")==20)
            report += "PASS desktop stayed responsive during delayed mock DDC read, stale controls rejected, one read and one write"
            fun timer(action:String,expected:String=""):JSONObject {
                val id=java.util.UUID.randomUUID().toString()
                val packet=JSONObject().put("t","power.timer").put("action",action).put("requestId",id)
                    .put("expectedId",expected).put("timestamp",System.currentTimeMillis())
                if (action=="set") packet.put("mode","minutes").put("minutes",30)
                client.sendJson(packet)
                return reply("power.timer").also { check(it.getString("requestId")==id) }
            }
            val none=timer("get")
            check(!none.getBoolean("active") && !none.has("error"))
            val options=none.getJSONArray("events")
            check((0 until options.length()).map { options.getJSONObject(it) }
                .filter { it.getString("event").startsWith("youtube.") }
                .let { it.size==2 && it.all { item-> !item.getBoolean("ready") && item.getString("sourceToken").isEmpty() } })
            val first=timer("set")
            check(first.getBoolean("active") && first.getLong("remaining") in 1790L..1800L)
            client.sendJson(JSONObject().put("t","qa.files.timer.replace"))
            check(reply("power.timer.changed").length()==1)
            val other=timer("get")
            val old=first.getString("id")
            val current=other.getString("id")
            check(old!=current && other.getLong("remaining") in 3590L..3600L)
            for(action in listOf("set","cancel")) {
                val stale=timer(action,old)
                check(stale.has("error") && stale.getBoolean("active") && stale.getString("id")==current)
            }
            check(!timer("cancel",current).getBoolean("active") && !timer("get").getBoolean("active"))
            report += "PASS two timer owners over TLS, change notification, stale requests rejected, scoped cancel (fake store)"
            fun rejected(reason: String) {
                val m=reply("denied")
                check(m.length()==3 && m.getString("what")=="keyboard" && m.getString("reason")==reason)
            }
            client.sendJson(JSONObject().put("t","key").put("k","qabadkey"))
            rejected("invalid")
            client.sendJson(JSONObject().put("t","key").put("k","c").put("m",org.json.JSONArray().put("ctrl")))
            rejected("blocked")
            check(client.sendText("демо"))
            rejected("partial")
            report += "PASS isolated keyboard refusal, partial paste and invalid shortcut reported over TLS"
            fun text(index: Int) = "  " + "я".repeat(19997) + "🙃\r\nПример $index  "
            for (id in 1..2) {
                check(client.requestClipboard(text(id),id))
                val ack=reply("clip.ack")
                check(ack.getInt("id")==id && ack.getBoolean("ok"))
            }
            fun receive(id: Int) {
                val m=reply("clip.apply")
                check(m.getString("text")==text(id))
                client.sendJson(JSONObject().put("t","clip.applied").put("id",m.getInt("id")).put("ok",true))
            }
            client.sendJson(JSONObject().put("t","clip.pc.request"))
            receive(2)
            reply("clip.pc.result")
            client.sendJson(JSONObject().put("t","qa.files.roundtrip"))
            receive(1)
            reply("qa.clip.checked")
            report += "PASS complete clipboard originals through requests, acknowledgements and history"
            check(client.requestSharedText(text(3),41))
            val written=reply("clip.ack")
            check(written.optInt("id")==41 && written.optBoolean("ok") && !written.has("text"))
            check(client.requestSharedText("a\u0000b",42))
            val refused=reply("clip.ack")
            check(refused.optInt("id")==42 && !refused.optBoolean("ok"))
            client.sendJson(JSONObject().put("t","clip.pc.request"))
            receive(3)
            reply("clip.pc.result")
            // An unversioned sender must not receive an unsolicited result.
            client.sendJson(JSONObject().put("t","share.text").put("text",text(4)))
            client.sendJson(JSONObject().put("t","clip.pc.request"))
            receive(4)
            reply("clip.pc.result")
            report += "PASS shared text is confirmed after write, invalid text leaves clipboard intact, legacy client sends without receipt"
            for (kind in listOf("apps","proc")) {
                for (chunks in listOf(false,true)) {
                    val tag=java.util.UUID.randomUUID().toString()
                    val total=if(kind=="apps") 333 else if (chunks) 257 else 150
                    client.sendJson(JSONObject().put("t","$kind.get").put("chunks",chunks).put("requestId",tag))
                    var offset=0
                    do {
                        val msg=reply("$kind.list")
                        check(msg.getString("requestId")==tag)
                        if (chunks) check(msg.getInt("offset")==offset && msg.getInt("total")==total)
                        else check(!msg.has("offset"))
                        val rows=msg.getJSONArray(if(kind=="apps") "apps" else "procs")
                        check(rows.length()>0)
                        for (i in 0 until rows.length()) {
                            val row=rows.getJSONObject(i)
                            if (kind=="apps") check(row.getString("n")=="Берёзка $offset" && row.getInt("id")==offset)
                            else check(row.getInt("pid")==offset+100 && row.getString("title")=="Отчёт $offset")
                            offset++
                        }
                        check(offset<=total && msg.optBoolean("more")== (offset<total))
                    } while(offset<total)
                    report += "PASS $kind over TLS chunks=$chunks all $total rows in order"
                }
            }
        } catch(e: Throwable) {
            val line=e.stackTrace.firstOrNull { it.fileName=="ControlsTransportQa.kt" }?.lineNumber
            report += "FAIL transport $line ${e.javaClass.simpleName} " +
                if(e is IllegalStateException) e.message.orEmpty().take(75) else ""
        } finally { client.disconnect() }
        runner.finish(if(report.any { it.startsWith("FAIL") }) Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply { putString("stream",report.joinToString("\n",postfix="\n")) })
    }
}
