package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Test APK only. The peer sends a scrolling synthetic image, and can only echo taps. */
object RemoteScreenQa {
    fun run(runner: Instrumentation, options: Bundle) {
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic"))
        val ctx=runner.targetContext
        Hub.init(ctx)
        val cfg=JSONObject(File(options.getString("fixture")!!).readText())
        val pin=cfg.getString("certificateHash")
        check(cfg.getString("url")=="wss://localhost:48832" && Prefs.pcs().isEmpty())
        val dir=File(ctx.getExternalFilesDir(null),"remote-screen").apply { mkdirs() }
        val report=mutableListOf<String>()
        val states=LinkedBlockingQueue<String>()
        val taps=LinkedBlockingQueue<JSONObject>()
        val video=AtomicInteger()
        val starts=AtomicInteger()
        val geometry=java.util.concurrent.ConcurrentSkipListSet<Int>()
        val lastWidth=AtomicInteger()
        val tagged=AtomicInteger()
        val rawJpeg=AtomicInteger()
        val times=mutableListOf<Long>()
        val auto=Prefs.autoConnect
        val control=Prefs.screenControl
        val keyboard=Prefs.screenAutoKeyboard
        val profile=Prefs.internetQuality
        val fps=Prefs.screenFps
        val width=Prefs.screenWidth
        val quality=Prefs.screenQuality
        val saved=Prefs.relayFor(pin)
        fun ui(f:()->Unit) {
            var failure:Throwable?=null
            runner.runOnMainSync { try { f() } catch (e:Throwable){ failure=e } }
            failure?.let { throw it }
        }
        fun views(v:View):List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap{views(v.getChildAt(it))}else emptyList()
        fun now()=SystemClock.elapsedRealtime()
        val connection=PcConnection(object:PcConnection.Listener {
            override fun onConnected(host:String) { states.offer("online") }
            override fun onDisconnected(reason:String) { states.offer("offline") }
            override fun onAuthFailed(reason:Int) { states.offer("rejected") }
            override fun onClipboard(text:String) {}
            override fun onJson(msg:JSONObject) {
                if(msg.optString("t")=="screen.info") starts.incrementAndGet()
                if(msg.optString("t")=="qa.tap") taps.offer(msg)
                else Hub.emit("json",msg)
            }
            override fun onScreen(jpeg:ByteArray) { rawJpeg.incrementAndGet(); Hub.emit("screen",jpeg) }
            override fun onScreenVideo(packet:ByteArray) {
                if(packet.size>16 && packet[12].toInt()==TabletFrames.AVC) {
                    val w=java.nio.ByteBuffer.wrap(packet).getShort(13).toInt()
                    geometry.add(w)
                    lastWidth.set(w)
                    val n=video.incrementAndGet()
                    if(cfg.optBoolean("videoFailure") && n==3) return
                }
                tagged.incrementAndGet()
                Hub.emit("screen.video",packet)
            }
            override fun onTransfer(t:Transfer) {}
            override fun openIncomingFile(name:String,size:Long):IncomingTarget?=null
        }, { WssQa.testTunnel(cfg) })
        var activity:MainActivity?=null
        try {
            SetupState.finish(ctx)
            Prefs.autoConnect=false
            Prefs.screenControl=true
            Prefs.screenAutoKeyboard=false
            Prefs.internetQuality=cfg.optInt("profile",1)
            Prefs.screenFps=cfg.optInt("fps",12)
            Prefs.screenWidth=cfg.optInt("width",1920)
            Prefs.screenQuality=80
            Prefs.setRelayFor(pin,Prefs.PcRelay(cfg.getString("url"),cfg.getString("room"),cfg.getString("token"),true,true))
            val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            activity=act
            runner.waitForIdleSync()
            connection.connect("127.0.0.1",Proto.AUTH_KEY,Base64.decode(cfg.getString("pairing"),Base64.NO_WRAP),"test-screen","PocketLink QA",pin)
            val state=states.poll(18,TimeUnit.SECONDS)
            check(state=="online" && connection.viaRelay) { "WSS connection failed ($state)" }
            report+="PASS WSS connection and authenticated TLS"
            lateinit var page:ScreenPage
            lateinit var display:PcScreenView
            lateinit var toggle:TextView
            ui {
                Hub.conn=connection
                Hub.state=Hub.State.ONLINE
                act.onHub("state",null)
                Hub.allow=JSONObject().put("screen",true).put("keyboard",true)
                page=ScreenPage(act)
                act.openUtility(page)
                val tree=views(page.root)
                display=tree.filterIsInstance<PcScreenView>().first()
                toggle=tree.filterIsInstance<TextView>().first { it.text.toString()=="Старт" }
                val ready=display.onFrameReady!!
                display.onFrameReady={ time -> ready(time); synchronized(times){times.add(now())} }
            }
            runner.waitForIdleSync()
            val started=now()
            ui { toggle.performClick() }
            val seconds=cfg.optInt("seconds",10)
            Thread.sleep(1950)
            val root=runner.uiAutomation.rootInActiveWindow
            if(root?.packageName?.toString() in setOf("com.android.systemui","android")) {
                root?.findAccessibilityNodeInfosByText("Got it")?.firstOrNull { it.isClickable }?.performAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            }
            Thread.sleep((seconds*1000L-(now()-started)).coerceAtLeast(0))
            val observed=synchronized(times){ times.toList() }
            val stop=now()
            val gaps=observed.zipWithNext { a,b-> b-a }.sorted()
            val warmed=observed.count{it>=started+2000}
            report+="STATS shown=${observed.size} fpsAfter2s=${warmed*1000.0/(stop-started-2000)} firstMs=${observed.firstOrNull()?.minus(started)} gapP95=${gaps.getOrNull((gaps.size*.95).toInt())} avc=${video.get()} tagged=${tagged.get()} plain=${rawJpeg.get()}"
            report+="STATS widths=$geometry current=${lastWidth.get()} starts=${starts.get()} last5s=${observed.count { it>stop-5000 }/5.0} fps"
            val bitmap=runner.uiAutomation.takeScreenshot()
            File(dir,"screen.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
            bitmap.recycle()
            check(observed.size>=4 && observed.last()>stop-2400) { "No continuing image" }
            when {
                cfg.optBoolean("legacy") -> check(rawJpeg.get()>0 && tagged.get()==0) { "No legacy JPEG" }
                cfg.optBoolean("videoFailure") -> check(starts.get()==2 && video.get()>=3 && tagged.get()>video.get()+4) { "No recovery" }
                cfg.optBoolean("forceJpeg") -> check(tagged.get()>0 && video.get()==0) { "No tagged JPEG" }
                else -> check(video.get()>=4 && starts.get()==1) { "AVC decoder did not continue" }
            }
            if(cfg.optInt("dropToKiB")>0) check(geometry.size>=2 && observed.count{it>stop-5000}>=25) { "No quality adaptation" }
            if(cfg.optBoolean("recover")) check(lastWidth.get()>geometry.first()) { "No recovery of resolution" }
            if(cfg.optBoolean("baseline")) check(starts.get()==2) { "Legacy must retune just once" }
            if(cfg.optBoolean("still")) check(observed.size<=seconds+7) { "Idle screen sent excessive frames" }
            report+="PASS display continues"
            val at=now()
            ui {
                val t=SystemClock.uptimeMillis()
                for(action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event=MotionEvent.obtain(t,t+action*24L,action,display.width/2f,display.height/2f,0)
                    display.dispatchTouchEvent(event)
                    event.recycle()
                }
            }
            val tap=taps.poll(4,TimeUnit.SECONDS)?:error("Missing tap")
            check(abs(tap.getDouble("x")-.5)<.01 && abs(tap.getDouble("y")-.5)<.01)
            report+="PASS tap to echo ${now()-at} ms"
            if(cfg.optBoolean("showStats")) {
                ui { page.openSettings() }
                Thread.sleep(800)
                val info=runner.uiAutomation.takeScreenshot()
                File(dir,"info.png").outputStream().use{info.compress(Bitmap.CompressFormat.PNG,100,it)}
                info.recycle()
                runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                runner.waitForIdleSync()
            }
            ui { toggle.performClick() }
            Thread.sleep(800)
            val count=synchronized(times){times.size}
            Thread.sleep(450)
            check(synchronized(times){times.size}==count && connection.isConnected)
            report+="PASS stop keeps control session open"
        } catch(e:Throwable) {
            report+="FAIL ${e.javaClass.simpleName} ${e.message?.replace(cfg.getString("token"),"***")?.take(120)} ${e.stackTrace.firstOrNull { it.fileName=="RemoteScreenQa.kt" }?.lineNumber}"
        } finally {
            ui { activity?.finish(); Hub.conn=null; Hub.state=Hub.State.OFF }
            connection.disconnect()
            Prefs.setRelayFor(pin,saved)
            Prefs.autoConnect=auto
            Prefs.screenControl=control
            Prefs.screenAutoKeyboard=keyboard
            Prefs.internetQuality=profile
            Prefs.screenFps=fps
            Prefs.screenWidth=width
            Prefs.screenQuality=quality
        }
        File(dir,"report.txt").writeText(report.joinToString("\n"))
        runner.finish(if(report.none{it.startsWith("FAIL")})Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply{putString("stream",report.joinToString("\n"))})
    }
}
