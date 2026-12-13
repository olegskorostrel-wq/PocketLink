package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Local QA emulator only. No user pairings, folders or public endpoints. */
object DownloadQueueQa {
    private fun id() = UUID.randomUUID().toString().replace("-","")
    private fun hash(bytes:ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private fun await(label:String, ms:Long=8000, predicate:()->Boolean) {
        val until = SystemClock.elapsedRealtime()+ms
        while(!predicate()) { check(SystemClock.elapsedRealtime()<until){"Timeout: $label"};Thread.sleep(25) }
    }
    fun run(runner:Instrumentation, options:Bundle) {
        val ctx=runner.targetContext
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic"))
        Hub.init(ctx)
        val lines=mutableListOf<String>()
        val report=File(ctx.getExternalFilesDir(null),"download-checks.txt")
        fun pass(title:String){lines+="PASS $title"; report.writeText(lines.joinToString("\n"))}
        try {
            val fingerprint=id()+id()
            val replies=ConcurrentHashMap<String,JSONObject>()
            val states=ConcurrentHashMap<String,String>()
            val saved=ConcurrentHashMap<String,ByteArray>()
            val slow=CountDownLatch(1)
            val release=CountDownLatch(1)
            val aborted=CountDownLatch(1)
            fun receiver()=ResumableDownload(ctx,fingerprint,{replies[it.getString("id")]=it},
                {states[it.id.drop(1)]=it.state}) { _,name ->
                if(name=="storage-error")throw java.io.IOException("No storage")
                val bytes=ByteArrayOutputStream()
                if(name=="slow"){slow.countDown();check(release.await(5,TimeUnit.SECONDS))}
                IncomingTarget(bytes){ok->if(ok)saved[name]=bytes.toByteArray() else aborted.countDown()}
            }
            val payload="Проверка очереди".toByteArray()
            fun begin(r:ResumableDownload,key:String,name:String=key){
                replies.remove(key)
                r.message(JSONObject().put("t","download.begin").put("id",key).put("name",name)
                    .put("hash",hash(payload)).put("size",payload.size))
            }
            fun finish(r:ResumableDownload,key:String){
                r.message(JSONObject().put("t","download.finish").put("id",key))
            }
            fun offset(key:String):Long {
                await("offset") { replies[key]?.optString("t")=="download.offset" }
                return replies.getValue(key).getLong("offset")
            }
            val first=receiver()
            val key=id()
            begin(first,key)
            check(offset(key)==0L)
            first.chunk(key.toByteArray()+payload.take(7).toByteArray())
            first.close()
            receiver().use { r ->
                begin(r,key)
                check(offset(key)==7L)
                r.chunk(key.toByteArray()+payload.drop(7).toByteArray())
                finish(r,key)
                await("done"){states[key]=="done"}
                check(saved[key]!!.contentEquals(payload))
                pass("partial file reopens at exact offset after disconnect")
                begin(r,key)
                await("repeat ack"){replies[key]?.optString("t")=="download.complete"}
                check(saved.size==1)
                pass("lost final acknowledgement handled without a second offset")
                val batch=List(32){id()}
                batch.forEach{begin(r,it)}
                await("8 slots"){batch.count{states[it]=="active"}==8}
                check(batch.count{states[it]=="waiting"}==24)
                r.cancel(batch.last())
                for(k in batch.dropLast(1)){
                    check(offset(k)==0L)
                    r.chunk(k.toByteArray()+payload)
                    finish(r,k)
                }
                await("batch"){batch.dropLast(1).all{states[it]=="done"}}
                check(batch.dropLast(1).all{saved[it]!!.contentEquals(payload)} && states[batch.last()]=="cancelled")
                pass("32 offers, 8 open slots, 31 files complete, waiting file cancelled")
                val empty=id()
                r.message(JSONObject().put("t","download.begin").put("id",empty).put("name",empty)
                    .put("hash",hash(byteArrayOf())).put("size",0))
                check(offset(empty)==0L);finish(r,empty)
                await("zero byte"){states[empty]=="done"}
                check(saved[empty]?.size==0)
                val overflow=id()
                begin(r,overflow);offset(overflow)
                r.chunk(overflow.toByteArray()+payload+1.toByte())
                check(states[overflow]=="failed" && !saved.containsKey(overflow))
                pass("empty file accepted and oversized frame rejected")
                val bad=id()
                begin(r,bad);offset(bad)
                r.chunk(bad.toByteArray()+ByteArray(payload.size));finish(r,bad)
                await("bad hash"){states[bad]=="failed"}
                check(!saved.containsKey(bad)&&aborted.count==0L)
                pass("checksum mismatch not published")
                val failed=id()
                begin(r,failed,"storage-error");offset(failed)
                r.chunk(failed.toByteArray()+payload);finish(r,failed)
                await("storage"){states[failed]=="failed"}
                pass("destination exception becomes a per-file failure")
                val a=id();val b=id()
                begin(r,a,"slow");begin(r,b)
                offset(a);offset(b)
                r.chunk(a.toByteArray()+payload);finish(r,a)
                check(slow.await(2,TimeUnit.SECONDS))
                try{
                    r.cancel(a)
                    r.chunk(b.toByteArray()+payload)
                    finish(r,b)
                    check(states[b]=="verifying")
                }finally{release.countDown()}
                await("cancel"){states[a]=="cancelled"&&states[b]=="done"}
                check(!saved.containsKey("slow"))
                pass("blocked storage does not block receive or cancel")
            }
            val fixture=options.getString("loopbackFixture")
            if(fixture!=null){
                val data=JSONObject(File(fixture).readText())
                val name=data.getString("name")
                check(name.matches(Regex("PL-QA-[a-f0-9]{32}.bin")))
                val path=data.getString("path")
                check(path.endsWith(name))
                val activity=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                val broken=java.util.concurrent.atomic.AtomicBoolean()
                lateinit var page:FilesPage
                fun texts(view:android.view.View):List<String> = when(view) {
                    is android.widget.TextView -> listOf(view.text.toString())
                    is android.view.ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
                    else -> emptyList()
                }
                fun checkRow(label:String,predicate:(List<String>)->Boolean) {
                    await(label,4000) {
                        var found=false
                        runner.runOnMainSync { found=predicate(texts(page.root)) }
                        found
                    }
                }
                fun shot(label:String) {
                    runner.waitForIdleSync()
                    Thread.sleep(200) // let the composed frame reach the display
                    val bitmap=runner.uiAutomation.takeScreenshot() ?: error("No screenshot")
                    try { File(ctx.getExternalFilesDir(null),"queue-$label.png").outputStream().use {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                    } } finally { bitmap.recycle() }
                }
                var original:PcConnection?=null
                val resumedAt=java.util.concurrent.atomic.AtomicLong(-1L)
                val observer=object:Hub.Observer{
                    override fun onHub(ev:String,data:Any?){
                        if(ev!="transfer" || data !is Transfer || data.name!=name || !data.incoming)return
                        if(Hub.conn===original && data.done>=2097152 && data.done<data.size && broken.compareAndSet(false,true)){
                            val pc=original!!
                            Hub.work.execute{runCatching{(PcConnection::class.java.getDeclaredField("socket").apply{isAccessible=true}.get(pc) as java.net.Socket).close()}}
                        } else if(Hub.conn!==original && Hub.conn!=null && data.state=="active" && data.done>0)resumedAt.compareAndSet(-1L,data.done)
                    }
                }
                try{
                    runner.runOnMainSync{
                        Hub.observe(observer)
                        Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")==null)data.getString("pairing") else null)
                    }
                    await("loopback TLS",25000){Hub.state==Hub.State.ONLINE&&Hub.can("files")}
                    runner.runOnMainSync {
                        page=FilesPage(activity as MainActivity)
                        activity.openUtility(page)
                        page.openTransfers()
                        val tabs=ArrayList<android.view.View>()
                        activity.window.decorView.findViewsWithText(tabs,"Файлы",android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                        check(tabs.any { it.contentDescription=="Файлы" && it.isSelected }) { "Wrong tab on shortcut" }
                    }
                    original=Hub.conn!!
                    original.sendText("Проверка Йё 123")
                    val started=SystemClock.elapsedRealtime()
                    Hub.send(JSONObject().put("t","fs.get").put("path",path))
                    checkRow("queue visible"){row -> row.any {it.contains(name)} && row.contains("Отменить загрузку")}
                    if(Hub.transfers().any { it.name==name && it.size >= 256L*1024*1024 }) {
                        await("progress beyond 20%",90000){Hub.transfers().any{it.name==name && it.done>=it.size/5}}
                        checkRow("live speed and remaining time") { row -> row.any { it.contains("МБ/с") && it.contains("осталось") } }
                        pass("Files shortcut selects its tab and shows measured throughput and ETA after reconnect")
                    }
                    shot("active")
                    if(Hub.transfers().any { it.name==name && it.size >= 256L*1024*1024 }) {
                        await("checksum phase",120000){Hub.transfers().any{it.name==name && it.state in listOf("verifying","publishing","done")}}
                        shot("checksum")
                    }
                    await("loopback download",240000){Hub.transfers().any{it.name==name && it.state=="done"}}
                    val elapsed=SystemClock.elapsedRealtime()-started
                    check(broken.get() && original!==Hub.conn && resumedAt.get()>0)
                    checkRow("completion visible"){row -> row.contains("готово") && !row.contains("Отменить загрузку") && row.none { it.contains("МБ/с") }}
                    shot("completed")
                    pass("queue progress and completion shown, cancellation removed after publication")
                    pass("loopback TLS download completed in ${elapsed}ms incl. interruption, reconnect and publication, first resumed progress $resumedAt")
                }finally{
                    runner.runOnMainSync{Hub.unobserve(observer);Hub.disconnect();activity.finish()}
                }
            }
        }catch(e:Throwable){lines+="FAIL "+e.javaClass.simpleName+" "+e.message?.take(110)}
        report.writeText(lines.joinToString("\n"))
        runner.finish(if(lines.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply{putString("stream",lines.joinToString("\n"))})
    }
}
