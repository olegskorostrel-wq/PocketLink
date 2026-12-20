package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentUris
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Restart both ends between each phase. Dedicated emulator and disposable loopback PC only. */
internal object FileRestartQa {
    private const val DEVICE = "emulator-transfer-check"
    private const val UPLOAD = "77777777777777777777777777777777"
    private fun payload(size:Int) = ByteArray(size) { (13 + it * 17).toByte() }
    private fun sha(bytes:ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun run(runner: Instrumentation) {
        val ctx = runner.targetContext
        val report = mutableListOf<String>()
        val events = LinkedBlockingQueue<String>()
        val firstProgress = AtomicLong(-1)
        val skipBytes = AtomicLong()
        fun expect(label:String) {
            val actual=events.poll(45,TimeUnit.SECONDS)
            check(actual==label) { "Expected $label, got $actual" }
        }
        lateinit var client:PcConnection
        var ok=false
        try {
            check(ctx.packageName=="com.pocketlink.app.qa1220.filetest" && android.os.Build.MODEL.contains("sdk",true))
            val fixture=File(ctx.getExternalFilesDir(null),"local-pc.json")
            val cfg=JSONObject(fixture.readText())
            fixture.delete()
            val pc=cfg.getString("fingerprint")
            val suite=cfg.getString("id")
            val stage=cfg.getInt("stage")
            check(pc.matches(Regex("[a-f0-9]{64}")) && suite.matches(Regex("[a-f0-9]{32}")) && stage in 1..3)
            val keyFile=File(ctx.filesDir,"test-key-$suite")
            Hub.init(ctx)
            client=PcConnection(object:PcConnection.Listener {
                override fun onConnected(host:String) {}
                override fun onDisconnected(reason:String) { events.offer("disconnected") }
                override fun onAuthFailed(reason:Int) { events.offer("auth failure $reason") }
                override fun onClipboard(text:String) {}
                override fun onScreen(jpeg:ByteArray) {}
                override fun openIncomingFile(name:String,size:Long):IncomingTarget? = null
                override fun onJson(msg:JSONObject) {
                    when(msg.optString("t")) {
                        "hello" -> {
                            if(stage==1) keyFile.writeBytes(Base64.decode(msg.getString("key"),Base64.NO_WRAP))
                            events.offer("ready")
                        }
                        "download.error" -> events.offer("file refused")
                    }
                }
                override fun onTransfer(t:Transfer) {
                    if(t.incoming && t.state=="active") {
                        if(stage==2)firstProgress.compareAndSet(-1,t.done)
                        if(stage==1 && t.done in 1 until t.size && firstProgress.compareAndSet(-1,t.done)) {
                            client.disconnect()
                            events.offer("download interrupted")
                        }
                    }
                    if(!t.incoming && stage==2 && t.state=="active" && t.done in 1 until t.size) {
                        client.disconnect()
                        events.offer("upload interrupted")
                    }
                    if(t.state=="done") events.offer(if(t.incoming) "published" else "uploaded")
                    if(t.state=="failed" && ((t.incoming && stage!=1)||(!t.incoming && stage!=2))) events.offer("failed")
                }
            })
            val secret=if(stage==1) cfg.getString("code").substringBefore('.').toByteArray() else keyFile.readBytes()
            client.connect("127.0.0.1",if(stage==1)Proto.AUTH_PIN else Proto.AUTH_KEY,secret,DEVICE,
                "PocketLink QA",pc,permitRelay=false)
            try {
                expect("ready")
                check(client.connectedTo(pc) && !client.connectedTo("x".repeat(64)) && !client.viaRelay)
                report+="PASS authenticated test PC only, phase $stage"
                if(stage==1) {
                    client.sendJson(JSONObject().put("t","qa.files.start"))
                    expect("download interrupted")
                    report+="PASS interrupted PC to Android at ${firstProgress.get()} bytes"
                } else {
                    if(stage==2) {
                        expect("published")
                        check(firstProgress.get() in 1 until (12L * 1024 * 1024 + 137))
                        val downloads=MediaStore.Downloads.EXTERNAL_CONTENT_URI
                        val uri=ctx.contentResolver.query(downloads,arrayOf(MediaStore.MediaColumns._ID),
                            MediaStore.MediaColumns.DISPLAY_NAME+"=?",arrayOf("PL-QA-$suite.bin"),null)!!.use { rows ->
                            check(rows.count==1 && rows.moveToFirst())
                            ContentUris.withAppendedId(downloads,rows.getLong(0))
                        }
                        val contents=ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                        check(contents.contentEquals(payload(12*1024*1024+137)))
                        report+="PASS resumed PC to Android at ${firstProgress.get()} bytes, one verified MediaStore entry (${contents.size} bytes)"
                    }
                    val bytes=payload(4*1024*1024+23)
                    val digest=sha(bytes)
                    fun upload() {
                        client.upload(UPLOAD,"Проверка/Файл с планшета.bin",bytes.size.toLong(),digest) {
                            object:ByteArrayInputStream(bytes) {
                                override fun skip(n:Long):Long = super.skip(n).also { skipBytes.addAndGet(it) }
                            }
                        }
                    }
                    upload()
                    if(stage==2) {
                        expect("upload interrupted")
                        report+="PASS interrupted Android to PC after first upload block"
                    } else {
                        expect("uploaded")
                        check(skipBytes.get() in 1 until bytes.size.toLong())
                        report+="PASS resumed Android to PC at ${skipBytes.get()} bytes"
                        skipBytes.set(0)
                        upload()
                        expect("uploaded")
                        check(skipBytes.get()==bytes.size.toLong())
                        report+="PASS repeated final upload skips all verified bytes"
                        keyFile.delete()
                    }
                }
                ok=true
            } finally { client.disconnect() }
        } catch(e:Exception) {
            report+="FAIL "+e.javaClass.simpleName+" at "+e.stackTrace.firstOrNull { it.fileName=="FileRestartQa.kt" }?.lineNumber+
                if(e.message?.startsWith("Expected ")==true) " "+e.message else ""
        }
        runner.finish(if(ok)Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream",report.joinToString("\n")) })
    }
}
