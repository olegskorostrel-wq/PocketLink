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
        val mouse=LinkedBlockingQueue<JSONObject>()
        val padMode=cfg.optBoolean("touchpad")
        val video=AtomicInteger()
        val patches=AtomicInteger()
        val starts=AtomicInteger()
        val geometry=java.util.concurrent.ConcurrentSkipListSet<Int>()
        val lastWidth=AtomicInteger()
        val tagged=AtomicInteger()
        val rawJpeg=AtomicInteger()
        val times=mutableListOf<Long>()
        var textAt=0L
        var lastText=0L
        var details: String?=null
        var supportsText=false
        val auto=Prefs.autoConnect
        val control=Prefs.screenControl
        val previousPad=Prefs.screenTouchpad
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
                if(msg.optString("t")=="screen.info") {
                    starts.incrementAndGet()
                    supportsText=msg.optInt("textWidth")>0
                }
                if(msg.optString("t")=="qa.tap") taps.offer(msg)
                else if (msg.optString("t") in listOf("qa.move","qa.button")) mouse.offer(msg)
                else Hub.emit("json",msg)
            }
            override fun onScreen(jpeg:ByteArray) { rawJpeg.incrementAndGet(); Hub.emit("screen",jpeg) }
            override fun onScreenVideo(packet:ByteArray) {
                if(packet.size>16 && packet[12].toInt()==TabletFrames.PATCH) patches.incrementAndGet()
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
            Prefs.screenTouchpad=padMode && ctx.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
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
                if (padMode && !Prefs.screenTouchpad) tree.filterIsInstance<TextView>().first { it.text.toString()=="Тачпад" }.performClick()
                val ready=display.onFrameReady!!
                display.onFrameReady={ time -> ready(time); synchronized(times){times.add(now())} }
                val textReady=display.onTextReady!!
                display.onTextReady={ time ->
                    textReady(time)
                    lastText=now()
                    if(textAt==0L && display.textLayer.size!=null) textAt=lastText
                }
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
            ui { details=display.textLayer.size }
            val observed=synchronized(times){ times.toList() }
            val stop=now()
            val gaps=observed.zipWithNext { a,b-> b-a }.sorted()
            val warmed=observed.count{it>=started+2000}
            report+="STATS shown=${observed.size} fpsAfter2s=${warmed*1000.0/(stop-started-2000)} firstMs=${observed.firstOrNull()?.minus(started)} gapP95=${gaps.getOrNull((gaps.size*.95).toInt())} avc=${video.get()} tagged=${tagged.get()} plain=${rawJpeg.get()}"
            report+="STATS widths=$geometry current=${lastWidth.get()} starts=${starts.get()} last5s=${observed.count { it>stop-5000 }/5.0} fps"
            report+="STATS textSupport=$supportsText textSize=$details textMs=${if(textAt==0L)0 else textAt-started} patches=${patches.get()}"
            val bitmap=runner.uiAutomation.takeScreenshot()
            File(dir,"screen.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
            bitmap.recycle()
            check(observed.isNotEmpty() && maxOf(observed.last(),lastText)>stop-2400) { "No continuing image" }
            if(cfg.optBoolean("still") && supportsText && video.get()>0) {
                val size = if(cfg.optBoolean("qhd")) "2560 × 1440" else "1920 × 1080"
                check(details==size && lastText>textAt) { "Expected full stationary document and heartbeat" }
                report+="PASS native stationary document and heartbeat"
                if(cfg.optBoolean("blink")) check(patches.get()>=3) { "Caret not updated in place" }
            } else check(observed.size>=4) { "Too few video frames" }
            when {
                cfg.optBoolean("legacy") -> check(rawJpeg.get()>0 && tagged.get()==0) { "No legacy JPEG" }
                cfg.optBoolean("videoFailure") -> check(starts.get()==2 && video.get()>=3 && tagged.get()>video.get()+4) { "No recovery" }
                cfg.optBoolean("forceJpeg") -> check(tagged.get()>0 && video.get()==0) { "No tagged JPEG" }
                else -> check(video.get()>=(if (details!=null) 1 else 4) && starts.get()==1) { "AVC decoder did not continue" }
            }
            if(cfg.optInt("dropToKiB")>0) check(geometry.size>=2 && observed.count{it>stop-5000}>=25) { "No quality adaptation" }
            if(cfg.optBoolean("recover")) check(lastWidth.get()>geometry.first()) { "No recovery of resolution" }
            if(cfg.optBoolean("baseline")) check(starts.get()==2) { "Legacy must retune just once" }
            if(cfg.optBoolean("still")) check(observed.size<=seconds+7) { "Idle screen sent excessive frames" }
            report+="PASS display continues"
            val streamsBeforeInput = starts.get()
            fun zoomButton(name: String) = views(page.root).single { it.contentDescription == name && it.isShown }
            if (cfg.optBoolean("readText")) {
                var original=0f
                ui {
                    original = display.picture.width()
                    zoomButton("Увеличить текст").performClick()
                }
                Thread.sleep(250)
                ui {
                    check(display.picture.width() >= original * 1.99f)
                    check(display.navigator.isShown && display.navigator.width>0)
                    check(zoomButton("Весь экран").isShown)
                }
                val zoom=runner.uiAutomation.takeScreenshot()
                File(dir,"zoom.png").outputStream().use{zoom.compress(Bitmap.CompressFormat.PNG,100,it)}
                zoom.recycle()
                fun dragMap(x:Float) {
                    ui {
                        val v=display.navigator
                        val start=SystemClock.uptimeMillis()
                        for (action in 0..1) {
                            val e=MotionEvent.obtain(start,start+action*24L,action,v.width*x,v.height/2f,0)
                            try { v.dispatchTouchEvent(e) } finally { e.recycle() }
                        }
                    }
                    Thread.sleep(165)
                }
                dragMap(.01f)
                ui { check(abs(display.picture.left)<1f) { "left edge" } }
                dragMap(.99f)
                ui { check(abs(display.picture.right-display.width)<1f) { "right edge" } }
                dragMap(.5f)
                ui { check(abs(display.picture.centerX()-display.width/2f)<1f) }
                check(taps.isEmpty() && mouse.isEmpty())
                report+="PASS zoom and pan to both edges without mouse input"
            }
            val at=now()
            fun pointer(t:Long, dt:Long, action:Int, x:Float) {
                val event=MotionEvent.obtain(t,t+dt,action,display.width*x,display.height/2f,0)
                try { (display.parent as ViewGroup).dispatchTouchEvent(event) } finally { event.recycle() }
            }
            if(padMode) {
                ui {
                    check(page.padActive && views(page.root).filterIsInstance<TouchpadView>().single().isShown)
                    val t=SystemClock.uptimeMillis()-160
                    pointer(t,0,MotionEvent.ACTION_DOWN,.21f)
                    pointer(t,40,MotionEvent.ACTION_MOVE,.35f)
                    pointer(t,70,MotionEvent.ACTION_MOVE,.64f)
                    pointer(t,92,MotionEvent.ACTION_UP,.64f)
                    pointer(t+110,0,MotionEvent.ACTION_DOWN,.32f)
                    pointer(t+110,36,MotionEvent.ACTION_UP,.32f)
                }
                val motion=mouse.poll(4,TimeUnit.SECONDS)?:error("No relative pointer packet")
                check(motion.getString("t")=="qa.move" && motion.getInt("op")==Proto.UDP_MOVE && motion.getInt("dx")>0)
                for (value in listOf(1,0)) {
                    val data=mouse.poll(4,TimeUnit.SECONDS)?:error("No mouse click")
                    check(data.getString("t")=="qa.button" && data.getInt("key")==0 && data.getInt("down")==value)
                }
                check(taps.isEmpty() && starts.get()==streamsBeforeInput)
                report+="PASS touchpad move and click on the visible video, no absolute input, echo ${now()-at} ms"
            } else {
                ui {
                    val t=SystemClock.uptimeMillis()
                    pointer(t,0,MotionEvent.ACTION_DOWN,.5f)
                    pointer(t,24,MotionEvent.ACTION_UP,.5f)
                }
                val tap=taps.poll(4,TimeUnit.SECONDS)?:error("Missing tap")
                check(abs(tap.getDouble("x")-.5)<.01 && abs(tap.getDouble("y")-.5)<.01)
                report+="PASS tap to echo ${now()-at} ms"
            }
            check(starts.get()==streamsBeforeInput) { "Input restarted the stream" }
            if(cfg.optBoolean("showStats")) {
                ui { page.openSettings() }
                Thread.sleep(800)
                val info=runner.uiAutomation.takeScreenshot()
                File(dir,"info.png").outputStream().use{info.compress(Bitmap.CompressFormat.PNG,100,it)}
                info.recycle()
                runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                runner.waitForIdleSync()
            }
            if(cfg.optBoolean("resumeVideo")) {
                val prior=video.get()
                val resume=now()
                connection.sendJson(JSONObject().put("t","qa.resume"))
                while(now()-resume < 4000 && (video.get()<prior+4 || synchronized(times) { times.last() < resume })) Thread.sleep(25)
                ui { check(display.textLayer.size==null && !display.textLayer.refining) { "Stale text over moving image" } }
                check(starts.get()==1 && video.get()>=prior+4 && synchronized(times){times.last()>resume}) { "No resumed motion" }
                report+="PASS video after text in one stream, first displayed in ${synchronized(times){times.first{it>resume}}-resume} ms"
            }
            if(cfg.optBoolean("readText")) {
                ui { zoomButton("Весь экран").performClick() }
                Thread.sleep(170)
                ui { check(!display.navigator.isShown && display.picture.width() <= display.width+1f) }
                check(mouse.isEmpty() && taps.isEmpty())
                report+="PASS fit screen restored"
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
            Prefs.screenTouchpad=previousPad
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
