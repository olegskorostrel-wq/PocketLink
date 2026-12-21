package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Isolated SDK image and qa/tablet loopback fixture only. No desktop or real input. */
object TabletQa {
    private fun packets() {
        val data=ByteArray(262144+67){it.toByte()}
        fun part(start:Int,count:Int,sequence:Int=1,id:Long=42,w:Int=1280,total:Int=data.size)=
            java.nio.ByteBuffer.allocate(TabletFrames.HEADER+count).putLong(id).putInt(sequence)
                .put(TabletFrames.AVC.toByte()).putShort(w.toShort()).putShort(720).putInt(start).putInt(total)
                .put(data,start,count).array()
        val f=TabletFrames(42)
        check(f.accept(part(0,262144))==null)
        check(f.accept(part(0,5,id=41))==null)
        check(checkNotNull(f.accept(part(262144,67))).data.contentEquals(data))
        check(runCatching { f.accept(part(0,3)) }.isFailure)
        for(p in listOf(part(0,1,w=4096),part(0,5,w=1279),part(1,2),part(0,2,total=1),part(0,2,total=Int.MAX_VALUE),
            part(0,262145),part(0,3,sequence=2),ByteArray(24))) {
            check(runCatching {TabletFrames(42).accept(p)}.isFailure)
        }
        for (rate in listOf(15,30,60)) {
            val stamp = (54321L*1_000_000L/rate)*1000L
            check(TabletFrames.presented(stamp,rate,54323)==54321)
            check(TabletFrames.presented(0,rate,0)==0)
            check(TabletFrames.presented(Long.MAX_VALUE,rate,4)==4)
        }
        val mixed=TabletFrames(42)
        mixed.accept(part(0,3))
        check(runCatching {mixed.accept(part(3,3,w=1920))}.isFailure)
        val (sps,pps)=TabletFrames.config(byteArrayOf(0,0,1,103,10,0,0,0,1,104,11,0,0,1,101,12))
        check(sps.contentEquals(byteArrayOf(0,0,0,1,103,10)) && pps.contentEquals(byteArrayOf(0,0,0,1,104,11)))
        check(runCatching { TabletFrames.config(byteArrayOf(0,0,1,103,42)) }.isFailure)
    }

    fun run(r: Instrumentation, args: Bundle) {
        val ctx=r.targetContext
        check(ctx.packageName.endsWith(".tab16.reconnectqa") && android.os.Build.MODEL.contains("sdk",true))
        Hub.init(ctx)
        check(Prefs.pcs().all { it.host=="127.0.0.1" })
        val originalAuto=Prefs.autoConnect
        val theme=Prefs.themeMode
        val originalEnabled=Modules.enabled(ctx,"tablet")
        val store=ctx.getSharedPreferences("second-display",Context.MODE_PRIVATE)
        val snapshot=store.all
        val reports=mutableListOf<String>()
        val folder=File(ctx.getExternalFilesDir(null),"tablet-qa").apply { mkdirs() }
        folder.listFiles()?.filter { it.extension=="png" }?.forEach { it.delete() }
        val events=LinkedBlockingQueue<JSONObject>()
        val statuses=mutableListOf<String>()
        val observer=object: Hub.Observer {
            override fun onHub(ev:String,data:Any?) {
                if(ev=="json" && data is JSONObject) when(data.optString("t")){
                    "qa.tablet.result" -> events.offer(data)
                    "tablet.state" -> statuses+=data.optString("code")
                }
            }
        }
        fun <V> ui(action:()->V):V {
            var value:Result<V>?=null
            r.runOnMainSync {value=runCatching(action)}
            return checkNotNull(value).getOrThrow()
        }
        fun pass(label:String) { reports+="PASS $label" }
        fun until(label:String,timeout:Long=9000,condition:()->Boolean) {
            val end=SystemClock.elapsedRealtime()+timeout
            while(!condition()) { check(SystemClock.elapsedRealtime()<end){"Timeout: $label"};Thread.sleep(65) }
        }
        var tag=10L
        fun host(grant:Boolean?=null, vararg kv:Pair<String,Any>):JSONObject {
            val id=++tag
            val o=JSONObject().put("t",if(grant==null)"qa.tablet.status" else "qa.tablet.grant").put("id",id)
            if(grant!=null)o.put("grant",grant)
            kv.forEach{(k,v)->o.put(k,v)}
            Hub.send(o)
            val deadline=SystemClock.elapsedRealtime()+5500
            while(SystemClock.elapsedRealtime()<deadline){
                val j=events.poll(300,TimeUnit.MILLISECONDS)?:continue
                if(j.optLong("id")==id)return j
            }
            error("No reply to ${o.optString("t")} #$id from lab (${Hub.state})")
        }
        fun all(v:View):List<View> = listOf(v)+
            (if(v is ViewGroup)(0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList())
        fun shot(name:String) {
            Thread.sleep(330)
            val b=checkNotNull(r.uiAutomation.takeScreenshot())
            File(folder,"$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG,100,it) }
            b.recycle()
        }
        Prefs.autoConnect=false
        args.getString("theme")?.let { Prefs.themeMode=it }
        store.edit().clear().commit()
        val act=r.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val page=ui { TabletPage(act) }
        fun views()=all(page.root)
        fun textContains(part:String)=ui { views().filterIsInstance<TextView>().any { it.text.contains(part) } }
        fun click(label:String)=ui {
            val match=views().firstOrNull { it.isClickable && (it.contentDescription==label || (it is TextView && it.text.toString()==label)) }
            checkNotNull(match){"No button: $label"}.performClick()
        }
        fun stage()=ui {views().filterIsInstance<TabletStage>().singleOrNull() }
        fun field(v:Any,name:String)=v.javaClass.getDeclaredField(name).apply { isAccessible=true }.get(v)
        fun frames(v:TabletStage)=ui { field(v,"frames") as Int }
        fun waitStage(previous:TabletStage?=null):TabletStage {
            until("first visible frames",14500) {stage()?.let { it!==previous && frames(it)>=3 }==true}
            return checkNotNull(stage())
        }
        fun start():TabletStage { click("Расширить рабочий стол");return waitStage() }
        fun stopped() {
            until("stage closed"){stage()==null}
            until("monitor detached"){!host().getBoolean("attached")}
            check(host().let { it.getInt("starts")==it.getInt("stops") })
        }
        fun back()=ui {act.onBackPressedDispatcher.onBackPressed()}
        fun tools()=ui { views().firstOrNull { it.contentDescription=="Панель второго экрана" && it.isShown }?.performClick() }
        fun gesture(tool:Int,action:Int) = ui {
            val area=views().single { it.contentDescription=="Рабочий стол второго монитора" }
            val props=MotionEvent.PointerProperties().apply { id=1;toolType=tool }
            val coords=MotionEvent.PointerCoords().apply { x=area.width*.32f;y=area.height*.54f;pressure=.45f;size=.2f }
            val now=SystemClock.uptimeMillis()
            val source=when(tool){MotionEvent.TOOL_TYPE_MOUSE->InputDevice.SOURCE_MOUSE;MotionEvent.TOOL_TYPE_STYLUS->InputDevice.SOURCE_STYLUS;else->InputDevice.SOURCE_TOUCHSCREEN}
            val e=MotionEvent.obtain(now,now,action,1,arrayOf(props),arrayOf(coords),0,0,1f,1f,0,0,source,0)
            try { area.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        fun tap(tool:Int) {
            gesture(tool,MotionEvent.ACTION_DOWN)
            Thread.sleep(45)
            gesture(tool,MotionEvent.ACTION_UP)
        }
        fun dragPanel(s:TabletStage) {
            until("collapsed handle",5600) { ui { views().any { it.isShown && it.contentDescription=="Панель второго экрана" } } }
            val (from,to)=ui {
                val handle=views().single { it.contentDescription=="Панель второго экрана" }
                val xy=IntArray(2);handle.getLocationOnScreen(xy)
                val point=android.graphics.Point(xy[0]+handle.width/2,xy[1]+handle.height/2)
                point to android.graphics.Point(s.width/10,s.height*3/5)
            }
            val down=SystemClock.uptimeMillis()
            fun event(action:Int,x:Int,y:Int) {
                val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y.toFloat(),0)
                e.source=InputDevice.SOURCE_TOUCHSCREEN
                try { r.sendPointerSync(e) } finally { e.recycle() }
            }
            event(MotionEvent.ACTION_DOWN,from.x,from.y)
            Thread.sleep(45)
            event(MotionEvent.ACTION_MOVE,to.x,to.y)
            Thread.sleep(80)
            event(MotionEvent.ACTION_UP,to.x,to.y)
            until("panel preference") { store.getBoolean("panelLeft",false) }
            check(ui { views().single { it.contentDescription=="Панель второго экрана" }.left<s.width/4 })
        }
        fun mode(s:TabletStage,i:Int) {
            tools()
            click("Режим ввода")
            val d=ui { field(s,"menu") as android.app.AlertDialog }
            until("mode menu"){ui {d.isShowing && d.listView.childCount>=3}}
            if(i==2)shot("13-mode")
            ui {d.listView.performItemClick(d.listView.getChildAt(i),i,i.toLong())}
            until("close mode menu"){ui { !d.isShowing && act.hasWindowFocus() }}
        }
        fun textureSample():IntArray {
            val plane=ui { views().filterIsInstance<SurfaceView>().singleOrNull() }
            val b=if(plane==null)ui {checkNotNull(views().filterIsInstance<TextureView>().single().getBitmap(200,125))}
            else {
                val copy=Bitmap.createBitmap(200,125,Bitmap.Config.ARGB_8888)
                val result=LinkedBlockingQueue<Int>()
                ui { PixelCopy.request(plane,copy,{ result.offer(it) },Hub.main) }
                check(result.poll(3,TimeUnit.SECONDS)==PixelCopy.SUCCESS){"PixelCopy failed"}
                copy
            }
            val data=IntArray(b.width*b.height)
            b.getPixels(data,0,b.width,0,0,b.width,b.height);b.recycle()
            check(data.distinct().size>48){"Blank texture"}
            return data
        }
        fun measure(s:TabletStage,ms:Long,label:String) {
            val captured=host().getInt("frames")
            val count=frames(s)
            val seq=ui {field(s,"lastSeq") as Int}
            val whenMs=SystemClock.elapsedRealtime()
            val begin=textureSample()
            Thread.sleep(ms)
            val end=textureSample()
            val visible=frames(s)-count
            val elapsed=SystemClock.elapsedRealtime()-whenMs
            val output=if (ui {field(s,"direct") as Boolean}) "SurfaceView" else "TextureView"
            check(stage()===s && visible>0 && !end.contentEquals(begin)){"Picture did not move"}
            val decoder=ui {field(checkNotNull(field(s,"decoder")),"decoderName") as String}
            val fps=visible*10000/elapsed/10.0
            val progressed=ui {field(s,"lastSeq") as Int}-seq
            val made=host().getInt("frames")-captured
            pass("$label · ${host().getString("lastMode")} · $decoder $output · $visible rendered in ${elapsed}ms ($fps fps), sequence +$progressed, ~${made} captured, texture changed")
        }
        val suite=args.getString("focus")?:"all"
        val dual = suite.startsWith("dual")
        val initialCamera = Modules.enabled(ctx,"camera")
        val initialFacing = Prefs.cameraFacing
        val initialQuality = Prefs.cameraQuality
        try {
            if (dual) ui {
                if (!initialCamera) Modules.setEnabled(ctx,"camera",true)
                Prefs.cameraFacing = "back"
                Prefs.cameraQuality = args.getString("quality") ?: "balanced"
            }
            packets()
            pass("Fragment bounds, stale sequence, codec data and presented frame PTS")
            ui {
                Hub.observe(observer)
                Modules.setEnabled(ctx,"tablet",true)
                Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else args.getString("pairing")?:error("Missing fixture"))
            }
            until("TLS",18000) { Hub.state==Hub.State.ONLINE && Hub.connectedId!=null &&
                Prefs.pcByHost("127.0.0.1")?.fingerprint==Hub.connectedId && Hub.supportsTablet }
            val saved=checkNotNull(Prefs.pcByHost("127.0.0.1"))
            pass("Pin and TLS connection to test desktop")
            if (suite=="dual-camera10") {
                host(true,"camera" to true)
                until("camera permission on the test PC"){Hub.can("camera") && Hub.remoteModuleEnabled("camera")}
                if (args.getString("lens")=="front") ui { Prefs.cameraFacing="front" }
                val web=ui { WebcamPage(act).also { act.openUtility(it) } }
                fun label(value:String)=all(web.root).filterIsInstance<TextView>().firstOrNull {
                    it.isShown && it.text.toString()==value
                }
                fun press(value:String)=ui { check(checkNotNull(label(value)).performClick()) }
                until("webcam page"){ui { web.root.isShown && web.root.alpha==1f && label("Использовать как веб-камеру")!=null }}
                shot("camera-idle")
                if (args.getString("help")=="true") {
                    fun tapUi(text:String) {
                        val root = checkNotNull(r.uiAutomation.rootInActiveWindow)
                        val node = root.findAccessibilityNodeInfosByText(text).first { it.text?.toString()==text }
                        check(node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                        r.waitForIdleSync()
                    }
                    ui { web.openSettings() }
                    r.waitForIdleSync()
                    tapUi("Работа в фоне")
                    shot("camera-help")
                    tapUi("Разрешения Android")
                    until("background permission settings"){!ui { web.root.isShown }}
                    shot("camera-permissions")
                    back()
                    until("camera after settings"){ui {web.root.isShown && web.root.alpha==1f}}
                    check(!PhoneCameraService.active)
                    pass("Background help and return leave camera stopped")
                }
                press("Использовать как веб-камеру")
                until("measured local rate",16000) { ui {
                    val format=PhoneCameraService.outputFormat
                    format!=null && format.contains("Отправка") && label(format)!=null &&
                        all(web.root).filterIsInstance<CameraPreview>().any{it.hasFrame}
                }}
                shot("camera-stream")
                val background = args.getString("background")=="true"
                if (background) {
                    check(r.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
                    until("PocketLink is in the background"){!Hub.uiVisible && !ui { web.root.isShown }}
                }
                val preview=ui { all(web.root).filterIsInstance<CameraPreview>().single() }
                val frameField=CameraPreview::class.java.getDeclaredField("frame").apply { isAccessible=true }
                var previousFrame:Any?=null
                var shownFrames=0
                val countDraws=android.view.ViewTreeObserver.OnDrawListener {
                    val image=frameField.get(preview)
                    if (image!=null && previousFrame!==image) shownFrames++
                    previousFrame=image
                }
                if (!background) ui { preview.viewTreeObserver.addOnDrawListener(countDraws) }
                val before=host().getLong("cameraFrames")
                val start=SystemClock.elapsedRealtime()
                r.sendStatus(0,Bundle().apply{putString("stream","CAMERA_GRAPH_READY\n")})
                Thread.sleep(args.getString("holdMs")?.toLongOrNull()?.coerceIn(2000L,300000L)?:12000L)
                val state=host()
                val ms=SystemClock.elapsedRealtime()-start
                val frames=state.getLong("cameraFrames")-before
                check(frames>3 && state.getInt("audioPackets")==0)
                if (!background) {
                    ui { preview.viewTreeObserver.removeOnDrawListener(countDraws) }
                    check(shownFrames>0)
                    pass("Self preview drew $shownFrames frames in ${ms}ms")
                    shot("camera-stable")
                }
                if (state.has("receivedChanges")) pass("Received JPEG changes ${state.getLong("receivedChanges")}, sent ${state.getLong("sentChanges")}/${state.getLong("sentCount")} to DirectShow")
                pass("Camera2 to TLS receiver: $frames JPEG in ${ms}ms · ${PhoneCameraService.outputFormat?.replace('\n',' ')}")
                if (background) {
                    check(!Hub.uiVisible && PhoneCameraService.active && state.getBoolean("cameraActive"))
                    check(state.getInt("cameraStarts")==1 && state.getInt("cameraStops")==0)
                    val manager=ctx.getSystemService(android.app.NotificationManager::class.java)
                    val notification=manager.activeNotifications.first { it.notification.channelId=="camera" }.notification
                    notification.actions.first { it.title.toString()=="Остановить" }.actionIntent.send()
                    until("notification stop reaches Windows"){!PhoneCameraService.active && !host().getBoolean("cameraActive")}
                    check(host().getInt("cameraStops")==0) { "Android stop removed virtual endpoint" }
                    pass("Background remained live without a restart, notification stop cleared frames")
                    return
                }
                press("Остановить веб-камеру")
                until("no camera after stop") { !PhoneCameraService.active && !host().getBoolean("cameraActive") }
                shot("camera-stopped")
                val otherLens=if (Prefs.cameraFacing=="front") "Задняя" else "Передняя"
                if (ui { label(otherLens)!=null }) {
                    press(otherLens)
                    press("Использовать как веб-камеру")
                    until("front camera",13000){ PhoneCameraService.outputFormat?.contains("Отправка")==true }
                    shot(if (otherLens=="Задняя") "camera-rear" else "camera-front")
                    host(true,"camera" to true,"denyCamera" to true)
                    until("PC access revoked"){!Hub.can("camera") && !PhoneCameraService.active && !host().getBoolean("cameraActive")}
                    shot("camera-denied")
                    pass("Switch lens and revoke access without reopening capture")
                }
                return
            }
            host(false)
            ui { act.openUtility(page) }
            until("permission prompt"){textContains("разрешите доступ этому устройству")}
            check(!textContains("Расширить рабочий стол") && !textContains("Подключиться по USB"))
            until("transition"){ui { page.root.alpha==1f && page.root.isLaidOut }}
            shot("01-denied")
            host(true,"unreserved" to true)
            until("reserve prompt"){textContains("выделите его")}
            shot("02-reserve")
            host(true,"noScreen" to true)
            until("screen grant prompt"){textContains("Разрешите просмотр экрана")}
            pass("Separate per-device module and screen grants, missing display instructions")
            host(true,"missing" to true)
            until("ready"){textContains("Расширить рабочий стол")}
            click("Расширить рабочий стол")
            until("missing monitor"){stage()==null && ui {statuses.isNotEmpty()} }
            shot("03-no-driver")
            check(!host().getBoolean("attached"))
            pass("Unplugged display reports error and closes presentation")
            host(true,"camera" to dual)
            until("camera module state"){Hub.remoteModuleEnabled("camera")==dual}
            click("720p");click("Слева")
            shot("04-ready")
            if(textContains("Windows не видит виртуальный монитор"))reports+="FAIL Outdated driver error after PC status change"
            val s=start()
            // On a fresh API 35 emulator Android shows its own full-screen tutorial.
            // Acknowledge only that tutorial, never a permission dialog.
            Thread.sleep(950)
            val system=r.uiAutomation.rootInActiveWindow
            if (system!=null && system.packageName?.toString() in setOf("com.android.systemui","android")
                && system.findAccessibilityNodeInfosByText("Viewing full screen").isNotEmpty()) {
                val ok=system.findAccessibilityNodeInfosByText("Got it")
                    .single { it.text?.toString()=="Got it" && it.isClickable }
                check(ok.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                until("tutorial closed"){ ui { act.hasWindowFocus() } }
                pass("Acknowledged Android's full-screen tutorial on this QA emulator")
            }
            check(host().getString("lastMode").contains("at -"))
            shot("05-live")
            measure(s,4500,"H264 requested 720p/30 on left")
            if (suite=="all" || suite=="panel") {
                val baseline=host()
                dragPanel(s)
                shot("14-handle")
                check(host().getInt("taps")==baseline.getInt("taps"))
                pass("Docking handle moves to opposite edge without touching the PC")
                mode(s,2)
                tap(MotionEvent.TOOL_TYPE_FINGER)
                Thread.sleep(175)
                check(host().getInt("taps")==baseline.getInt("taps"))
                mode(s,1)
                tap(MotionEvent.TOOL_TYPE_FINGER)
                until("mouse mode tap"){host().getInt("mouse")>=baseline.getInt("mouse")+2}
                mode(s,0)
                pass("View-only blocks input and mouse mode translates finger tap")
            }
            if(suite=="all" || suite=="ime") {
                val before=host()
                tap(MotionEvent.TOOL_TYPE_FINGER)
                tap(MotionEvent.TOOL_TYPE_STYLUS)
                tap(MotionEvent.TOOL_TYPE_MOUSE)
                until("touch, stylus and mouse"){ val j=host();listOf("taps","pen","mouse").all { j.getInt(it)>=before.getInt(it)+2 } }
                pass("Touch, mouse and stylus reach Windows input test sinks")
                tools()
                click("Клавиатура")
                until("IME"){ui { views().filterIsInstance<ScreenKeyboard>().any {it.isShown} }}
                until("system keyboard",4400) { ui { act.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true } }
                shot("06-keyboard")
                ui {
                    val area=views().single { it.contentDescription=="Рабочий стол второго монитора" }
                    val input=views().filterIsInstance<ScreenKeyboard>().single()
                    val box=input.parent as View
                    check(area.top>=0 && area.bottom<=box.top && area.width<=s.width){"Keyboard covers monitor"}
                    check(kotlin.math.abs(area.width*720.0/1280-area.height)<2.0){"Aspect ratio"}
                }
                pass("Visible system keyboard, whole monitor and controls fit without distortion")
                ui { views().filterIsInstance<ScreenKeyboard>().single().onCreateInputConnection(EditorInfo()).commitText("Проверка 123",1) }
                until("key text"){host().getInt("keys")>before.getInt("keys")}
                click("Скрыть клавиатуру")
                until("keyboard hidden"){ ui { act.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false } }
                Thread.sleep(250)
                pass("On-screen keyboard sends text to isolated test sink")
                tools();click("Сведения о передаче")
                shot("07-details")
                r.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                until("details closed"){ui { act.hasWindowFocus() }}
                host(true,"readOnly" to true)
                until("keyboard permission disabled"){!Hub.can("keyboard")}
                val old=host().getInt("taps")
                tap(MotionEvent.TOOL_TYPE_FINGER)
                Thread.sleep(200)
                check(host().getInt("taps")==old && stage()===s)
                host(true)
                until("keyboard permission restored"){Hub.can("keyboard")}
                pass("Read-only change blocks new input while video continues")
            }
            if (dual) {
                val cam = TabletCameraQa(r,page,::host,::shot,::pass)
                if (suite == "dual-rear") {
                    cam.noFront(s)
                    measure(s,1500,"After no front lens")
                } else if (suite == "dual-deny") {
                    cam.denied(s)
                    measure(s,1500,"After denial")
                } else {
                    val before = cam.begin(s, true)
                    cam.sample("Concurrent camera",4500) { measure(s,it,"Concurrent H264 requested 720p/30") }
                    if (suite == "dual-handoff" || suite == "dual-park") {
                        ui { Prefs.autoConnect = true }
                        Hub.send(JSONObject().put("t","qa.tablet.handoff"))
                        until("second device takes over",8000) {
                            Hub.state==Hub.State.OFF && Hub.conn==null && stage()==null && !PhoneCameraService.active
                        }
                        // Cover foreground and background retry intervals with auto-connect enabled.
                        Thread.sleep(2500)
                        check(Hub.state==Hub.State.OFF && Hub.conn==null && stage()==null && !PhoneCameraService.active)
                        check(Prefs.pcByHost("127.0.0.1")?.key==saved.key && saved.key!=null)
                        shot("46-switched")
                        pass("Second device takes control, Android closes both streams and does not reconnect on its own")
                        check(Prefs.lastPc()?.fingerprint==saved.fingerprint)
                        ui { Hub.foreground() }
                        r.waitForIdleSync()
                        Thread.sleep(1000)
                        check(Hub.state==Hub.State.OFF && Hub.conn==null) { "Android took control back on foreground: ${Hub.state}" }
                        check(Prefs.autoConnect && Prefs.handoffPending && Prefs.autoConnectPc()==null && !Hub.serviceAlive)
                        pass("Foreground and service restoration leave the other device in control")
                        check(textContains("ПК завершил сеанс") && !textContains("Сначала выполните сопряжение"))
                        // A separate cold launch on this disposable AVD tests persisted handoff.
                        if (suite == "dual-park") return
                        click("Подключиться снова")
                        until("manual return",18000){Hub.state==Hub.State.ONLINE && Hub.connectedId==saved.fingerprint}
                        until("second device notified",5000){host().getInt("handoff")==1}
                        stopped();cam.stopped();cam.readPixels(false)
                        check(!PhoneCameraService.active && stage()==null)
                        check(!Prefs.handoffPending && Prefs.autoConnectPc()?.fingerprint==saved.fingerprint)
                        pass("Saved Android pairing reconnects on demand without restarting the camera or display")
                        val oldConnection=checkNotNull(Hub.conn)
                        Hub.send(JSONObject().put("t","qa.tablet.loss"))
                        until("ordinary network loss",16000) {
                            Hub.conn!==oldConnection && Hub.state==Hub.State.ONLINE && Hub.connectedId==saved.fingerprint
                        }
                        stopped();cam.stopped()
                        check(!PhoneCameraService.active && stage()==null && !Prefs.handoffPending)
                        pass("Normal connection loss retries with the same key and leaves both streams off")
                        return
                    }
                    if (suite == "dual" || suite == "dual-tile") cam.testPreview(s)
                    if (suite == "dual") {
                        cam.details(s)
                        cam.begin(s)
                    }
                    val v=host()
                    tap(MotionEvent.TOOL_TYPE_FINGER)
                    tap(MotionEvent.TOOL_TYPE_STYLUS)
                    tap(MotionEvent.TOOL_TYPE_MOUSE)
                    until("concurrent touch, stylus and mouse"){ val j=host();listOf("taps","pen","mouse").all { j.getInt(it)>=v.getInt(it)+2 } }
                    tools(); click("Клавиатура")
                    until("system keyboard",4400) { ui { act.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true } }
                    shot("30-keyboard")
                    ui { views().filterIsInstance<ScreenKeyboard>().single().onCreateInputConnection(EditorInfo()).commitText("Встреча в 15:00",1) }
                    until("conference text"){host().getInt("keys")>v.getInt("keys")}
                    val stopInBar = suite == "dual-phone"
                    if (stopInBar) cam.stopWhileTyping()
                    click("Скрыть клавиатуру")
                    until("IME hidden") { ui { act.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false } }
                    Thread.sleep(310)
                    if (stopInBar) cam.begin(s)
                    check(cam.live().getLong("cameraFrames")>before.getLong("cameraFrames"))
                    pass("Touch, mouse, pen and Russian text with both video streams live")
                    cam.quickStop()
                    measure(s,1700,"After quick stop")
                    if (suite=="dual") {
                        cam.checks(s)
                        val rot = act.resources.configuration.orientation
                        val dest = if (rot==2) 0 else 1
                        val initial = cam.begin(s)
                        val turned: TabletStage
                        try {
                            check(r.uiAutomation.setRotation(dest))
                            until("concurrent rotation"){act.resources.configuration.orientation!=rot}
                            turned=waitStage(s)
                            cam.verifyRotation(initial)
                            cam.sample("Turned camera",2600) { measure(turned,it,"Turned monitor") }
                        } finally {
                            r.uiAutomation.setRotation(1-dest)
                        }
                        until("orientation restored"){act.resources.configuration.orientation==rot}
                        val restored=waitStage(turned)
                        cam.live()
                        check(restored===stage())
                        cam.checkSelfView(restored)
                        shot("45-returned")
                    } else cam.begin(s)
                }
                back()
                stopped()
                cam.stopped()
                pass("Leaving the display releases monitor and camera")
                if (suite=="dual-alone" || suite=="dual") {
                    cam.independent(act,::start,::back)
                }
                if (suite=="dual-usb") {
                    click("Подключиться по USB")
                    until("USB tablet and camera",18000){Hub.state==Hub.State.ONLINE && Hub.conn?.viaUsb==true &&
                        Hub.can("camera") && textContains("Вернуться к обычной связи")}
                    check(host().getBoolean("usb"))
                    click("Совместимость JPEG")
                    val usbStage=start()
                    cam.begin(usbStage)
                    val old=frames(usbStage)
                    val initial=host()
                    tap(MotionEvent.TOOL_TYPE_MOUSE)
                    cam.sample("USB listener with JPEG desktop",4000) { Thread.sleep(it) }
                    val rendered=frames(usbStage)-old
                    check(rendered>5 && initial.getInt("mouse") < host().getInt("mouse"))
                    pass("USB listener, $rendered desktop frames in ~4s, concurrent pointer delivered")
                    shot("34-usb")
                    Hub.send("qa.tablet.unplug")
                    until("lost USB"){Hub.state==Hub.State.OFF && stage()==null && !PhoneCameraService.active}
                    Thread.sleep(2100)
                    check(Hub.conn==null && stage()==null && !PhoneCameraService.active)
                    shot("35-usb-unplug")
                    ui { Hub.connectSaved(saved) }
                    until("normal recovery",17000){Hub.state==Hub.State.ONLINE && Hub.connectedId==saved.fingerprint}
                    stopped();cam.stopped();cam.readPixels(false)
                    pass("Lost USB stream stops camera and display without silent fallback")
                }
                if (suite=="dual-turns") {
                    click("Авто")
                    val landscape = act.resources.configuration.orientation
                    var current = start()
                    val first = cam.begin(current)
                    try {
                        repeat(4) { turn ->
                            val old = current
                            val prior = cam.live()
                            val rot = act.resources.configuration.orientation
                            check(r.uiAutomation.setRotation(if(rot==2)0 else 1))
                            until("turn #${turn+1}") { act.resources.configuration.orientation!=rot }
                            current = waitStage(old)
                            cam.verifyRotation(prior)
                            check(first.getInt("cameraStarts") == cam.live().getInt("cameraStarts"))
                            cam.sample("Rotation ${turn+1} camera",1700) {
                                measure(current,it,"Rotation ${turn+1} auto")
                            }
                            shot("40-turn-${turn+1}")
                        }
                    } finally {
                        r.uiAutomation.setRotation(if(landscape==2)1 else 0)
                    }
                    back();stopped();cam.stopped()
                    cam.readPixels(false)
                }
                if (suite=="dual-stress") {
                    click("1080p");click("60")
                    val wide=start()
                    cam.begin(wide)
                    repeat(5) { window ->
                        cam.sample("Camera interval ${window+1}",12000) {
                            measure(wide,it,"H264 requested 1080p/60, interval ${window+1}")
                        }
                    }
                    shot("36-steady")
                    back();stopped();cam.stopped()
                    cam.readPixels(false)
                }
                if (suite=="dual") {
                    cam.slowStart(start())
                    back();stopped()
                    Thread.sleep(2050)
                    cam.stopped()
                    pass("Leaving while preparing never starts a hidden camera")
                    host(true,"camera" to true)
                    cam.begin(start())
                    host(null, "displayStop" to true)
                    until("owner stops monitor and associated camera") { stage()==null && !PhoneCameraService.active }
                    stopped();cam.stopped();cam.readPixels(false)
                    check(Hub.state==Hub.State.ONLINE)
                    pass("Stopping the monitor from the PC also releases its front camera and keeps the pairing online")
                    val initial=start()
                    check(!PhoneCameraService.active)
                    cam.begin(initial)
                    ui { Hub.disconnect() }
                    until("disconnect both"){stage()==null && !PhoneCameraService.active && Hub.state!=Hub.State.ONLINE}
                    ui { Hub.connectSaved(saved) }
                    until("reconnect both",18000){Hub.state==Hub.State.ONLINE}
                    stopped();cam.stopped()
                    check(!PhoneCameraService.active && stage()==null)
                    pass("Loss of connection releases both streams; reconnect does not silently restart")
                }
            } else {
                back()
                stopped()
                pass("Back releases display and ends presentation")
            }
            if(suite=="all" || suite=="transport"){
                click("Справа");click("1080p");click("60")
                val high=start()
                if (suite=="all") {
                    check(ui { views().single {it.contentDescription=="Режим ввода"}.parent.let { it as View }.left<high.width/4 })
                    pass("Panel docking persists on next presentation")
                }
                measure(high,5300,"H264 requested 1080p/60")
                shot("08-1080")
                host(false)
                stopped()
                pass("Revocation in flight stops display")
                host(true)
                until("re-enabled"){textContains("Расширить рабочий стол")}
                click("Подключиться по USB")
                until("USB TLS",18000){Hub.state==Hub.State.ONLINE && Hub.conn?.viaUsb==true}
                until("USB grant"){textContains("Вернуться к обычной связи")}
                check(host().getBoolean("usb") && Prefs.pcById(saved.fingerprint)?.host==saved.host)
                shot("09-usb")
                click("720p");click("Совместимость JPEG")
                check(store.getBoolean("jpeg",false))
                val jpeg=start()
                val count=frames(jpeg)
                Thread.sleep(1800)
                val shown=frames(jpeg)-count
                val name=ui { field(checkNotNull(field(jpeg,"decoder")),"decoderName") }
                check(name=="JPEG" && shown>2)
                shot("10-jpeg")
                pass("Authenticated ADB reverse fixture uses saved PC, JPEG via USB listener, $shown frames in 1.8 s")
                back()
                stopped()
                click("Вернуться к обычной связи")
                until("normal loopback TLS"){Hub.state==Hub.State.ONLINE && Hub.conn?.viaUsb==false}
                check(!host().getBoolean("usb") && Hub.connectedId==saved.fingerprint)
                pass("Explicit return to normal transport, PC identity retained")
                click("Совместимость JPEG")
            }
            if (suite=="all" || suite=="unplug") {
                click("Подключиться по USB")
                until("USB use"){ Hub.state==Hub.State.ONLINE && Hub.conn?.viaUsb==true && textContains("Расширить рабочий стол") }
                start()
                check(host().getBoolean("usb"))
                Hub.send("qa.tablet.unplug")
                until("lost USB"){Hub.state==Hub.State.OFF && stage()==null}
                Thread.sleep(2400)
                check(Hub.conn==null && Hub.state==Hub.State.OFF && textContains("USB отключён"))
                shot("16-unplug")
                ui { Hub.connectSaved(saved) }
                until("normal recovery",17000){Hub.state==Hub.State.ONLINE && Hub.connectedId==saved.fingerprint}
                stopped()
                pass("USB interruption stops video and retains pairing without automatic LAN or relay fallback")
            }
            if (suite=="sleep" || suite=="dual-sleep") {
                val pm=ctx.getSystemService(android.os.PowerManager::class.java)
                fun powerKey(wake:Boolean) {
                    val command=if(wake) "input keyevent KEYCODE_WAKEUP" else "input keyevent KEYCODE_SLEEP"
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(r.uiAutomation.executeShellCommand(command))
                        .use { it.readBytes() }
                }
                check(pm.isInteractive)
                val sleeping=start()
                val sleeper=if (dual) TabletCameraQa(r,page,::host,::shot,::pass) else null
                sleeper?.begin(sleeping)
                val since=host().getInt("starts")
                try {
                    powerKey(false)
                    until("tablet screen off"){!pm.isInteractive}
                    stopped()
                } finally { powerKey(true) }
                until("tablet awake"){pm.isInteractive && ui { act.hasWindowFocus() }}
                until("return to settings"){textContains("Расширить рабочий стол")}
                check(stage()==null && host().getInt("starts")==since)
                sleeper?.stopped()
                sleeper?.readPixels(false)
                shot("17-awake")
                pass("Screen off detaches monitor and wake does not resume desktop streaming")
                val resumed=start()
                measure(resumed,1700,"Explicit restart after wake")
                back()
                stopped()
            }
            if(suite=="sustain" || suite=="native"){
                click("Справа");click(if (suite=="native") "Авто" else "1080p");click("60")
                val longStage=start()
                val expected=if(suite=="sustain") "1920x1080" else "2560x1600"
                check(host().getString("lastMode").startsWith(expected)){"Unexpected desktop mode"}
                val windows=if(suite=="sustain") 5 else 2
                for(i in 1..windows)measure(longStage,11000,"$suite requested 60 fps, interval $i")
                shot("15-steady")
                back()
                stopped()
                pass("Steady state monitor teardown")
            }
            if(suite=="all" || suite=="rotate"){
                click("Авто");click("30")
                val current=start()
                shot("11-auto")
                val beforeTurn=host()
                val rot=act.resources.configuration.orientation
                val dest=if(rot==2)0 else 1
                check(r.uiAutomation.setRotation(dest))
                until("rotation"){act.resources.configuration.orientation!=rot}
                val turned=waitStage(current)
                shot("12-turned")
                val afterTurn=host()
                check(afterTurn.getInt("starts")==beforeTurn.getInt("starts") &&
                    afterTurn.getInt("stops")==beforeTurn.getInt("stops") &&
                    afterTurn.getInt("resizes")==beforeTurn.getInt("resizes")+1){"Monitor was detached on rotation"}
                pass("Rotation retains the attached display and starts a fresh decoder")
                measure(turned,3000,"Rotated auto mode")
                ui { Hub.disconnect() }
                until("disconnect"){stage()==null && Hub.state!=Hub.State.ONLINE}
                ui { Hub.connectSaved(saved) }
                until("reconnect",18000){Hub.state==Hub.State.ONLINE}
                stopped()
                pass("Connection loss with screen open detaches monitor, no silent capture on reconnect")
                r.uiAutomation.setRotation(1-dest)
            }
        } catch(e:Throwable) {
            val line=e.stackTrace.firstOrNull { it.fileName=="TabletQa.kt" || it.fileName=="TabletCameraQa.kt" }?.let{"${it.fileName}:${it.lineNumber}"}
            reports+="FAIL Tablet ($line) ${e.javaClass.simpleName}: ${e.message?.take(100)} · "+ui { statuses.takeLast(5).joinToString() }
            runCatching {shot("99-failure")}
        } finally {
            ui {
                Hub.unobserve(observer)
                if (dual) {
                    PhoneCameraService.stop(ctx)
                    if (!initialCamera) Modules.setEnabled(ctx,"camera",false)
                    Prefs.cameraFacing=initialFacing
                    Prefs.cameraQuality=initialQuality
                }
                act.finish()
                Hub.disconnect()
                if(!originalEnabled)Modules.setEnabled(ctx,"tablet",false)
                Prefs.autoConnect=originalAuto
                Prefs.themeMode=theme
            }
            r.waitForIdleSync()
            val edit=store.edit().clear()
            for((k,v) in snapshot) when(v){is Int->edit.putInt(k,v);is Boolean->edit.putBoolean(k,v);is Float->edit.putFloat(k,v)}
            edit.commit()
            r.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
                Bundle().apply { putString("stream",reports.joinToString("\n")) })
        }
    }
}
