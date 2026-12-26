package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Emulator only. No sockets, commands, real pairings or desktop input. */
object PointerQa {
    fun run(runner: Instrumentation) {
        val ctx = runner.targetContext
        check(ctx.packageName.endsWith(".reconnectqa"))
        check(android.os.Build.MODEL.contains("sdk",true) || android.os.Build.FINGERPRINT.contains("generic"))
        Hub.init(ctx)
        check(Prefs.pcs().isEmpty())
        Prefs.autoConnect = false
        SetupState.finish(ctx)
        val reports = mutableListOf<String>()
        fun test(label: String, checkCase: () -> Unit) {
            reports += runCatching { checkCase(); "PASS $label" }.getOrElse {
                "FAIL $label ${it.message} ${it.stackTrace.firstOrNull{entry->entry.fileName=="PointerQa.kt"}}"
            }
        }
        fun ui(f: () -> Unit) {
            var failure: Throwable? = null
            runner.runOnMainSync { try { f() } catch (e: Throwable) { failure = e } }
            failure?.let { throw it }
        }
        fun flatten(v: View): List<View> = if (v.visibility != View.VISIBLE) emptyList() else
            listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { flatten(v.getChildAt(it)) } else emptyList()
        val folder = File(ctx.getExternalFilesDir(null),"pointer-qa").apply { mkdirs() }
        fun stable(ms: Long = 260) { runner.waitForIdleSync(); Thread.sleep(ms); runner.waitForIdleSync() }
        fun shot(name: String) {
            stable()
            val b = requireNotNull(runner.uiAutomation.takeScreenshot())
            try { File(folder,"$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG,100,it) } }
            finally { b.recycle() }
        }
        val wire = ByteArrayOutputStream()
        val pc = PcConnection(object : PcConnection.Listener {
            override fun onConnected(host: String) {}
            override fun onDisconnected(reason: String) {}
            override fun onAuthFailed(reason: Int) {}
            override fun onClipboard(text: String) {}
            override fun onJson(msg: JSONObject) {}
            override fun onScreen(jpeg: ByteArray) {}
            override fun onTransfer(t: Transfer) {}
            override fun openIncomingFile(name: String, size: Long): IncomingTarget? = null
        })
        fun field(name: String) = pc.javaClass.getDeclaredField(name).apply { isAccessible = true }
        val control = field("control").get(pc) as ExecutorService
        val taps = mutableListOf<JSONObject>()
        fun frames(): List<String> {
            control.submit {}.get(2, TimeUnit.SECONDS)
            val input = DataInputStream(wire.toByteArray().inputStream())
            val result = mutableListOf<String>()
            while (input.available()>0) {
                val count = input.readInt()
                val type = input.readUnsignedByte()
                val bytes = ByteArray(count-1)
                input.readFully(bytes)
                val data = DataInputStream(bytes.inputStream())
                result += when(type) {
                    Proto.BUTTON -> "b${data.readUnsignedByte()}:${data.readUnsignedByte()}"
                    Proto.POINTER -> "p${data.readUnsignedByte()}:${data.readShort()},${data.readShort()}"
                    Proto.MSG -> JSONObject(String(bytes)).also {
                        if (it.optString("t") == "screen.tap") taps.add(it)
                    }.optString("t")
                    else -> "other"
                }
            }
            wire.reset()
            return result
        }
        val act = runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val backupAllow = Hub.allow
        val backupStatus = Hub.status
        val backupName = Hub.pcName
        val originalControl = Prefs.screenControl
        val originalTouchpad = Prefs.screenTouchpad
        val originalKeyboard = Prefs.screenAutoKeyboard
        val left = listOf("b0:1","b0:0")
        try {
            check(Hub.conn==null)
            field("out").set(pc,wire)
            field("isConnected").setBoolean(pc,true)
            lateinit var remote: RemotePage
            lateinit var pad: TouchpadView
            fun label(text: String) = flatten(act.window.decorView).filterIsInstance<TextView>().first { it.text.toString()==text }
            fun event(v: View, action: Int, down: Long, elapsed: Long, x: Float=.45f, y: Float=.55f) {
                val e = MotionEvent.obtain(down,down+elapsed,action,x*v.width,y*v.height,0)
                try { v.dispatchTouchEvent(e) } finally { e.recycle() }
            }
            fun tap(v: View, duration: Long, x:Float=.45f, start:Long=SystemClock.uptimeMillis()-duration, y:Float=.55f) {
                event(v, MotionEvent.ACTION_DOWN,start,0,x,y)
                event(v, MotionEvent.ACTION_UP,start,duration,x,y)
            }
            fun two(v: View, x: Float, motion: Boolean = false, previousDown: Long? = null) {
                val start = previousDown ?: (SystemClock.uptimeMillis()-80)
                val elapsedBefore = if (previousDown == null) 0L else SystemClock.uptimeMillis() - start
                val ids = Array(2) { i -> MotionEvent.PointerProperties().apply {
                    id = i; toolType = MotionEvent.TOOL_TYPE_FINGER
                } }
                fun both(action: Int, elapsed: Long, y: Float) {
                    val points = Array(2) { i -> MotionEvent.PointerCoords().also {
                        it.x = (x + .16f * i) * v.width; it.y = y * v.height; it.pressure = 1f
                    } }
                    val e = MotionEvent.obtain(start, start + elapsedBefore + elapsed, action, 2, ids, points, 0, 0, 1f, 1f, 0, 0,
                        android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                    try { v.dispatchTouchEvent(e) } finally { e.recycle() }
                }
                val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
                if (previousDown == null) event(v,MotionEvent.ACTION_DOWN,start,0,x)
                both(MotionEvent.ACTION_POINTER_DOWN or second, 15, .55f)
                val y = if (motion) .22f else .55f
                if (motion) both(MotionEvent.ACTION_MOVE, 43, y)
                both(MotionEvent.ACTION_POINTER_UP or second, 60, y)
                event(v,MotionEvent.ACTION_UP,start,elapsedBefore+80,x,y)
            }
            ui {
                Hub.allow = JSONObject().put("keyboard",true).put("screen",true).put("audio",true)
                Hub.conn=pc; Hub.state=Hub.State.ONLINE; Hub.pcName="Домашний ПК"
                Hub.status = JSONObject().put("volume",42).put("media",JSONObject().put("title","Вечерняя прогулка").put("playing",true))
                act.onHub("config",null)
                remote = RemotePage(act)
                act.openUtility(remote)
                pad = flatten(remote.root).filterIsInstance<TouchpadView>().single()
            }
            shot("remote")
            frames()
            // Read the same wire format as the PC, including any unexpected clicks after the hold.
            fun edgeTest(name: String, runCase: () -> Unit) = test(name) {
                val enabled = Prefs.edgeMotion
                ui { pad.cancelGesture(); Prefs.edgeMotion = true }
                frames()
                try {
                    runCase()
                } finally {
                    ui {
                        pad.cancelGesture()
                        Prefs.edgeMotion = enabled
                        Hub.allow.put("keyboard", true)
                    }
                }
            }
            fun signal(action: Int, start: Long, x: Float, y: Float) = ui {
                event(pad, action, start, SystemClock.uptimeMillis() - start, x, y)
            }
            fun begin(x: Float, y: Float) = SystemClock.uptimeMillis().also {
                signal(MotionEvent.ACTION_DOWN, it, x, y)
            }
            fun noTail() {
                Thread.sleep(130)
                check(frames().isEmpty()) { "motion continued after stop" }
            }
            fun direction(items: List<String>, dx: Int, dy: Int) {
                check(items.size >= 2 && items.all { it.startsWith("p1:") }) { "frames ${items.take(5)}" }
                val steps = items.map { it.substringAfter(':').split(',').map(String::toInt) }
                val x = steps.sumOf { it[0] }
                val y = steps.sumOf { it[1] }
                check(x.compareTo(0) == dx && y.compareTo(0) == dy) { "delta $x,$y" }
                if (dx != 0 && dy != 0) check(kotlin.math.abs(kotlin.math.abs(x) - kotlin.math.abs(y)) <= 1)
            }
            edgeTest("a short edge tap still clicks and cannot start motion later") {
                val start = begin(.99f, .5f)
                Thread.sleep(180)
                signal(MotionEvent.ACTION_UP, start, .99f, .5f)
                Thread.sleep(400)
                check(frames() == left)
            }
            for ((dx,dy) in listOf(1 to 0, -1 to 0, 0 to -1, 0 to 1, 1 to -1, -1 to 1, 1 to 1, -1 to -1)) {
                edgeTest("stationary edge hold moves $dx,$dy without any button") {
                    val x = .5f + dx * .49f
                    val y = .5f + dy * .49f
                    val start = begin(x, y)
                    if (dx == 1 && dy == 0) {
                        Thread.sleep(180)
                        check(frames().isEmpty()) { "moved before dwell" }
                        Thread.sleep(410)
                        shot("edge-right")
                    } else {
                        Thread.sleep(675)
                        if (dx == 1 && dy == -1) shot("edge-corner")
                    }
                    signal(MotionEvent.ACTION_UP, start, x, y)
                    direction(frames(), dx, dy)
                    noTail()
                }
            }
            edgeTest("crossing the edge briefly does not start a timer in the middle") {
                val start = begin(.5f, .5f)
                signal(MotionEvent.ACTION_MOVE, start, .99f, .5f)
                Thread.sleep(140)
                signal(MotionEvent.ACTION_MOVE, start, .52f, .5f)
                frames()
                Thread.sleep(500)
                signal(MotionEvent.ACTION_UP, start, .52f, .5f)
                check(frames().isEmpty())
            }
            edgeTest("a swipe continues at the edge and stops when the finger returns") {
                val start = begin(.5f, .5f)
                signal(MotionEvent.ACTION_MOVE, start, .99f, .5f)
                frames()
                Thread.sleep(680)
                ui { direction(frames(), 1, 0) }
                signal(MotionEvent.ACTION_MOVE, start, .5f, .5f)
                frames()
                noTail()
                signal(MotionEvent.ACTION_UP, start, .5f, .5f)
                check(frames().isEmpty())
            }
            edgeTest("adding a second finger stops auto movement before scrolling") {
                val start = begin(.01f, .55f)
                Thread.sleep(660)
                ui {
                    direction(frames(), -1, 0)
                    two(pad, .01f, true, start)
                }
                val scroll = frames()
                check(scroll.isNotEmpty() && scroll.all { it.startsWith("p2:") })
                noTail()
            }
            edgeTest("Android input dispatch reaches the edge and releases it without a click") {
                val location = IntArray(2)
                ui {
                    pad.getLocationOnScreen(location)
                    location[0] += pad.width - minOf(pad.width / 18, (13 * pad.resources.displayMetrics.density).toInt())
                    location[1] += pad.height / 2
                }
                val start = SystemClock.uptimeMillis()
                fun inject(action: Int) {
                    val e = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                        location[0].toFloat(), location[1].toFloat(), 0)
                    e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try { runner.sendPointerSync(e) } finally { e.recycle() }
                }
                inject(MotionEvent.ACTION_DOWN)
                try { Thread.sleep(740) } finally { inject(MotionEvent.ACTION_UP) }
                stable(100)
                direction(frames(), 1, 0)
                noTail()
            }
            edgeTest("leaving the touchpad during an active hold stops the timer") {
                val start = begin(.5f, .01f)
                Thread.sleep(650)
                ui { direction(frames(), 0, -1) }
                signal(MotionEvent.ACTION_MOVE, start, .5f, -.02f)
                frames()
                noTail()
                signal(MotionEvent.ACTION_UP, start, .5f, -.02f)
                check(frames().isEmpty())
            }
            edgeTest("held drag keeps exactly one button pair through edge motion and cancel") {
                val start = begin(.5f, .5f)
                Thread.sleep(ViewConfiguration.getLongPressTimeout()+140L)
                signal(MotionEvent.ACTION_MOVE, start, .01f, .5f)
                check(frames().filter { it.startsWith("b") } == listOf("b0:1"))
                Thread.sleep(650)
                shot("edge-drag")
                signal(MotionEvent.ACTION_CANCEL, start, .01f, .5f)
                val sent = frames()
                check(sent.last() == "b0:0")
                direction(sent.dropLast(1), -1, 0)
                noTail()
            }
            edgeTest("loss of input permission stops held movement even before a UI update") {
                val start = begin(.99f, .5f)
                Thread.sleep(660)
                ui { Hub.allow.put("keyboard",false) }
                direction(frames(), 1, 0)
                Thread.sleep(130)
                ui { Hub.allow.put("keyboard",true) }
                signal(MotionEvent.ACTION_UP, start, .99f, .5f)
                noTail()
            }
            edgeTest("disabling edge motion restores long press to drag on the border") {
                Prefs.edgeMotion = false
                val start = begin(.01f, .5f)
                Thread.sleep(maxOf(650L, ViewConfiguration.getLongPressTimeout()+120L))
                signal(MotionEvent.ACTION_UP, start, .01f, .5f)
                check(frames()==left)
                noTail()
            }
            edgeTest("opening settings stops pending edge movement and prevents clicks") {
                val start = begin(.99f, .5f)
                ui { remote.openSettings() }
                stable(560)
                try {
                    shot("edge-settings")
                    val root = requireNotNull(runner.uiAutomation.rootInActiveWindow)
                    val toggle = root.findAccessibilityNodeInfosByText("Движение у края").single { it.isCheckable }
                    check(toggle.isChecked)
                    check(toggle.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                    stable()
                    check(!Prefs.edgeMotion)
                    shot("edge-disabled")
                } finally {
                    runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    stable()
                }
                shot("edge-after-switch-off")
                signal(MotionEvent.ACTION_UP, start, .99f, .5f)
                check(frames().isEmpty())
            }
            test("stationary touch at 280 ms clicks exactly once") {
                ui { tap(pad,280) }
                val seen = frames()
                check(seen==left) { "got $seen" }
            }
            test("quick tap and nearby second tap give two down/up pairs") {
                ui {
                    val start=SystemClock.uptimeMillis()-160
                    tap(pad,50,.72f,start)
                    tap(pad,50,.72f,start+105)
                }
                check(frames()==left+left)
            }
            test("dedicated mouse keys send the expected wire codes") {
                ui {
                    label("Левая").performClick()
                    label("Правая").performClick()
                    flatten(remote.root).single{it.contentDescription=="Средняя кнопка мыши, колесо"}.performClick()
                }
                check(frames()==left+listOf("b1:1","b1:0","b2:1","b2:0"))
            }
            test("cancelled second touch does not create an extra left click") {
                val start = SystemClock.uptimeMillis()-180
                ui {
                    tap(pad,50,.28f,start)
                    event(pad,MotionEvent.ACTION_DOWN,start+100,0,.28f)
                    event(pad,MotionEvent.ACTION_CANCEL,start+100,60,.28f)
                }
                val got = frames()
                check(got == left) { "got $got" }
            }
            test("right click after a nearby left click never starts dragging") {
                ui { tap(pad,40,.42f,SystemClock.uptimeMillis()-180); two(pad,.42f) }
                val got = frames()
                check(got == left + listOf("b1:1","b1:0")) { "got $got" }
            }
            test("two-finger scroll after a tap emits no extra left or right click") {
                ui { tap(pad,40,.47f,SystemClock.uptimeMillis()-180); two(pad,.47f,true) }
                val got = frames()
                check(got.take(2) == left && got.size > 2 && got.drop(2).all { it.startsWith("p2:") }) { "got $got" }
            }
            test("second finger movement after a tap still supports drag") {
                val start = SystemClock.uptimeMillis()-240
                ui {
                    tap(pad,50,.28f,start)
                    event(pad,MotionEvent.ACTION_DOWN,start+100,0,.28f)
                    event(pad,MotionEvent.ACTION_MOVE,start+100,40,.4f)
                    event(pad,MotionEvent.ACTION_MOVE,start+100,70,.6f)
                    event(pad,MotionEvent.ACTION_UP,start+100,90,.6f)
                }
                val got = frames()
                check(got.take(3)==left+left.first() && got.last()==left.last() &&
                    got.subList(3,got.lastIndex).any { it.startsWith("p1:") }) { "got $got" }
            }
            test("move, press, drag and release keep order under a busy control writer") {
                val wait = CountDownLatch(1)
                val started = CountDownLatch(1)
                control.execute { started.countDown(); wait.await(2,TimeUnit.SECONDS) }
                try {
                    check(started.await(1,TimeUnit.SECONDS))
                    pc.move(7,3); pc.button(0,true); pc.move(8,4); pc.button(0,false)
                    Thread.sleep(110)
                } finally { wait.countDown() }
                val got = frames()
                check(got==listOf("p1:7,3","b0:1","p1:8,4","b0:0")){"got $got"}
            }
            test("cancelled long press releases the held button exactly once") {
                val start=SystemClock.uptimeMillis()
                ui { event(pad,MotionEvent.ACTION_DOWN,start,0,.2f) }
            stable(ViewConfiguration.getLongPressTimeout()+130L)
                ui { event(pad,MotionEvent.ACTION_CANCEL,start,SystemClock.uptimeMillis()-start,.2f) }
                check(frames()==left)
            }
            test("connection permission removal prevents mouse traffic") {
                ui {
                    Hub.allow.put("keyboard",false)
                    remote.onHub("config",null)
                    label("Левая").performClick()
                    tap(pad,65)
                }
                val got=frames()
                check(got.isEmpty()) { "got $got" }
            }
            ui { Hub.allow.put("keyboard",true); remote.onHub("config",null) }
            test("old drag does not follow a switched connection") {
                val start=SystemClock.uptimeMillis()
                ui { event(pad,MotionEvent.ACTION_DOWN,start,0,.18f) }
                stable(android.view.ViewConfiguration.getLongPressTimeout()+130L)
                ui {
                    Hub.conn=null; Hub.state=Hub.State.OFF; remote.onHub("state",null)
                    event(pad,MotionEvent.ACTION_UP,start,SystemClock.uptimeMillis()-start,.18f)
                    Hub.conn=pc; Hub.state=Hub.State.ONLINE; remote.onHub("state",null)
                }
                check(frames()==left)
            }
            test("loss of window focus releases a drag without a second click") {
                val start=SystemClock.uptimeMillis()
                ui { event(pad,MotionEvent.ACTION_DOWN,start,0,.4f) }
                stable(ViewConfiguration.getLongPressTimeout()+140L)
                ui {
                    act.onWindowFocusChanged(false)
                    event(pad,MotionEvent.ACTION_UP,start,SystemClock.uptimeMillis()-start,.4f)
                    act.onWindowFocusChanged(true)
                }
                check(frames()==left)
            }
            test("a dedicated key held across a disconnected session cannot click on reconnect") {
                val start=SystemClock.uptimeMillis()
                ui { event(label("Левая"),MotionEvent.ACTION_DOWN,start,0) }
                stable(180)
                ui {
                    Hub.conn=null; Hub.state=Hub.State.OFF; remote.onHub("state",null)
                    Hub.conn=pc; Hub.state=Hub.State.ONLINE; remote.onHub("state",null)
                    event(label("Левая"),MotionEvent.ACTION_UP,start,SystemClock.uptimeMillis()-start)
                }
                stable()
                check(frames().isEmpty())
            }
            test("Windows refusal is explained on the active remote") {
                ui { act.onHub("json",JSONObject().put("t","denied").put("what","mouse").put("reason","elevated").put("source","remote")) }
                shot("higher")
                ui { check(flatten(act.window.decorView).filterIsInstance<TextView>().any { it.text.contains("правами") }) }
            }
            test("next valid left click after a refused one is delivered once") {
                ui { label("Левая").performClick() }
                check(frames()==left)
            }
            ui { act.navigateBack() }
            shot("home")
            test("feedback is cleared on Back") {
                ui { check(flatten(act.window.decorView).filterIsInstance<TextView>().none{ it.text.contains("правами") }) }
            }
            lateinit var page: ScreenPage
            lateinit var display: PcScreenView
            ui {
                Prefs.screenControl = true
                Prefs.screenTouchpad = false
                Prefs.screenAutoKeyboard = false
                page = ScreenPage(act)
                act.openUtility(page)
                display = flatten(page.root).filterIsInstance<PcScreenView>().single()
            }
            shot("screen-idle")
            val bitmap = Bitmap.createBitmap(1280,720,Bitmap.Config.ARGB_8888)
            val jpg = ByteArrayOutputStream()
            try {
                val canvas = Canvas(bitmap)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                canvas.drawColor(0xff171820.toInt())
                paint.color=0xff252735.toInt()
                canvas.drawRoundRect(160f,150f,1120f,570f,26f,26f,paint)
                paint.textSize=41f;paint.color=0xfff1ecf8.toInt()
                canvas.drawText("Проверка касаний",210f,235f,paint)
                paint.textSize=32f;paint.color=0xffbeb9cf.toInt()
                canvas.drawText("Тестовый кадр без подключения к ПК",210f,291f,paint)
                paint.color=0xff7048cc.toInt()
                canvas.drawRoundRect(824f,420f,1050f,514f,18f,18f,paint)
                paint.color=0xffffffff.toInt()
                canvas.drawText("Позже",885f,478f,paint)
                bitmap.compress(Bitmap.CompressFormat.JPEG,90,jpg)
            } finally { bitmap.recycle() }
            ui { label("Старт").performClick() }
            stable()
            test("keyboard unavailable before a visible frame") {
                ui { check(flatten(page.root).none{it.contentDescription=="Показать клавиатуру ПК"}) }
            }
            ui { page.onHub("screen",jpg.toByteArray()) }
            if (ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                stable(1100)
                // Only the Android first-use fullscreen tutorial on this QA emulator.
                runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Got it")
                    ?.firstOrNull{ it.packageName=="com.android.systemui" || it.packageName=="android" }
                    ?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                stable(320)
                ui { page.onHub("screen",jpg.toByteArray()) }
            }
            shot("screen")
            frames()
            test("keyboard control leaves the picture accessible and can move in landscape") {
                ui {
                    val key = flatten(page.root).single { it.contentDescription=="Показать клавиатуру ПК" }
                    val original = android.graphics.Rect()
                    val image = android.graphics.Rect()
                    key.getGlobalVisibleRect(original); display.getGlobalVisibleRect(image)
                    check(original.width() > 0 && image.width() > 0) { "$original / $image" }
                    if (ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                        val start = SystemClock.uptimeMillis() - 150
                        event(key, MotionEvent.ACTION_DOWN, start, 0)
                        event(key, MotionEvent.ACTION_MOVE, start, 65, -display.width.toFloat()/key.width, -.5f)
                        event(key, MotionEvent.ACTION_UP, start, 135)
                    } else check(!android.graphics.Rect.intersects(original,image))
                }
                if (ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                    shot("screen-dock")
                    ui {
                        val key = flatten(page.root).single { it.contentDescription=="Показать клавиатуру ПК" }
                        check(key.x < key.width) { "dock x=${key.x}" }
                    }
                }
                check(frames().isEmpty())
            }
            fun point(x:Float, y:Float): Pair<Float,Float> {
                val m=minOf(display.width/1280f,display.height/720f)
                return (.5f+(x-.5f)*m*1280/display.width) to (.5f+(y-.5f)*m*720/display.height)
            }
            test("two screen taps each use their own coordinates including lower button") {
                taps.clear()
                ui {
                    val start=SystemClock.uptimeMillis()-200
                    val p=point(.73f,.65f)
                    val q=point(.75f,.66f)
                    tap(display,55,p.first,start,p.second)
                    tap(display,50,q.first,start+100,q.second)
                }
                val got=frames()
                check(got==listOf("screen.tap","screen.tap") && taps.size==2) { "got $got" }
                taps.forEachIndexed { index, msg ->
                    check(msg.getInt("btn")==0 && kotlin.math.abs(msg.getDouble("x")-(.73+index*.02))<.003 &&
                        kotlin.math.abs(msg.getDouble("y")-(.65+index*.01))<.003) { "point $msg" }
                }
            }
            test("screen pinch, black bars and cancelled touch send no clicks") {
                ui {
                    two(display,.32f,true)
                    val start=SystemClock.uptimeMillis()-50
                    event(display,MotionEvent.ACTION_DOWN,start,0,.2f,.5f)
                    event(display,MotionEvent.ACTION_CANCEL,start,40,.2f,.5f)
                    if (display.width*9 < display.height*15) tap(display,50,.5f,y=.001f)
                    if (display.width*9 > display.height*17) tap(display,50,.001f,y=.5f)
                }
                val got=frames()
                check(got.isEmpty()) { "got $got" }
            }
            test("view-only and revoked input permission both block screen taps") {
                ui {
                    Prefs.screenControl=false;tap(display,45,.4f,y=.5f)
                    Prefs.screenControl=true;Hub.allow.put("keyboard",false)
                    page.onHub("config",null)
                    tap(display,65,.4f,y=.5f)
                }
                val got=frames()
                check(got.isEmpty()) { "got $got" }
            }
            ui { Hub.allow.put("keyboard",true);page.onHub("config",null) }
            test("screen denial appears over the frame without changing its size") {
                // The input selector returns with the permission. Finish that layout
                // before measuring the separate effect of the warning overlay.
                stable()
                val before = display.height
                ui { act.onHub("json",JSONObject().put("t","denied").put("what","mouse").put("reason","elevated").put("source","screen")) }
                shot("screen-higher")
                ui {
                    check(display.height==before) { "height changed from $before to ${display.height}" }
                    check(flatten(act.window.decorView).filterIsInstance<TextView>().any{it.text.contains("правами")})
                }
            }
            test("stale frame plus a corrupt JPEG cannot enable a click or keyboard") {
                stable(4650)
                ui { page.onHub("screen",byteArrayOf(1,2,3)) }
                stable(1030)
                ui { tap(display,75,.5f,y=.5f) }
                shot("screen-stale")
                check(frames().isEmpty())
                ui {
                    check(flatten(page.root).none{it.contentDescription=="Показать клавиатуру ПК"})
                    check(flatten(act.window.decorView).filterIsInstance<TextView>().any{it.text.contains("устарело")})
                }
            }
            test("first fresh frame restores keyboard and accepts just one new click") {
                ui { page.onHub("screen",jpg.toByteArray()) }
                stable()
                ui {
                    check(flatten(page.root).count{it.contentDescription=="Показать клавиатуру ПК"} == 1)
                    check(flatten(act.window.decorView).filterIsInstance<TextView>().none{it.text.contains("устарело")})
                    tap(display,45,.4f,y=.5f)
                }
                check(frames()==listOf("screen.tap"))
            }
            val landscapeScreen=ctx.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
            fun choosePad() {
                ui {
                    if (!landscapeScreen) label("Тачпад").performClick()
                    else flatten(page.root).single { it.contentDescription?.startsWith("Режим управления") == true }.performClick()
                }
                if (landscapeScreen) {
                    stable()
                    val choice=runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Тачпад поверх экрана")?.firstOrNull()
                    check(choice?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)==true) { "landscape mode picker" }
                }
                stable()
            }
            fun refreshImage() { ui { page.onHub("screen",jpg.toByteArray()) }; stable(140) }
            lateinit var over:TouchpadView
            test("enable screen touchpad without restarting stream") {
                refreshImage()
                choosePad()
                ui {
                    over=flatten(page.root).filterIsInstance<TouchpadView>().single()
                    check(page.padActive && over.width==display.width && over.height==display.height)
                }
                check(frames().isEmpty())
            }
            test("screen pad sends relative motion and never warps or taps") {
                val t=SystemClock.uptimeMillis()-120
                ui {
                    event(over,MotionEvent.ACTION_DOWN,t,0,.2f,.3f)
                    event(over,MotionEvent.ACTION_MOVE,t,38,.29f,.30f)
                    event(over,MotionEvent.ACTION_MOVE,t,76,.6f,.37f)
                    event(over,MotionEvent.ACTION_UP,t,110,.6f,.37f)
                }
                val sent=frames()
                check(sent.isNotEmpty() && sent.all{it.startsWith("p1:")}){"$sent"}
            }
            test("screen pad clicks on black bars, two-finger right click and scrolling") {
                ui { tap(over,50,.37f,y=.055f); two(over,.42f) }
                check(frames()==left+listOf("b1:1","b1:0"))
                ui { two(over,.30f,true) }
                val scroll=frames()
                check(scroll.isNotEmpty() && scroll.all{it.startsWith("p2:")})
                if (!landscapeScreen) {
                    ui { label("Левая").performClick();label("Колесо").performClick();label("Правая").performClick() }
                    check(frames()==left+listOf("b2:1","b2:0","b1:1","b1:0"))
                }
            }
            test("screen pad long drag releases exactly once when cancelled or revoked") {
                refreshImage()
                for (revoke in listOf(false,true)) {
                    val t=SystemClock.uptimeMillis()
                    ui { event(over,MotionEvent.ACTION_DOWN,t,0,.55f,.5f) }
                    stable(android.view.ViewConfiguration.getLongPressTimeout()+180L)
                    ui {
                        event(over,MotionEvent.ACTION_MOVE,t,750,.69f,.5f)
                        if(revoke) { Hub.allow.put("keyboard",false); page.onHub("config",null) }
                        else page.cancelPointer()
                        event(over,MotionEvent.ACTION_UP,t,830,.69f,.5f)
                    }
                    val got=frames()
                    check(got.size>=3 && got.first()=="b0:1" && got.last()=="b0:0" && got.drop(1).dropLast(1).all{it.startsWith("p1:")}){"$got"}
                    ui { Hub.allow.put("keyboard",true);page.onHub("config",null) }
                }
            }
            test("screen pad keeps moving at an edge, then stops at release") {
                refreshImage()
                val edge=Prefs.edgeMotion
                val t=SystemClock.uptimeMillis()
                try {
                    ui { Prefs.edgeMotion=true; event(over,MotionEvent.ACTION_DOWN,t,0,.99f,.5f) }
                    stable(730)
                    ui { event(over,MotionEvent.ACTION_UP,t,760,.99f,.5f) }
                    val got=frames()
                    check(got.isNotEmpty() && got.all{it.startsWith("p1:")}){"$got"}
                    stable(100)
                    check(frames().isEmpty())
                } finally { Prefs.edgeMotion=edge }
            }
            refreshImage()
            shot("screen-pad")
            test("stale screen pad releases a held button and cannot send a late click") {
                val t=SystemClock.uptimeMillis()
                ui { event(over,MotionEvent.ACTION_DOWN,t,0,.49f,.5f) }
                stable(android.view.ViewConfiguration.getLongPressTimeout()+180L)
                check(frames()==listOf("b0:1"))
                stable(5050)
                ui {
                    check(!over.isShown)
                    event(over,MotionEvent.ACTION_UP,t,6000,.49f,.5f)
                }
                check(frames()==listOf("b0:0"))
                refreshImage()
                ui { check(over.isShown && page.padActive) }
            }
            test("screen pad restores direct clicks and respects view-only") {
                if(landscapeScreen)return@test
                ui { label("Просмотр").performClick() }
                stable()
                ui { check(!Prefs.screenControl && !over.isShown);tap(display,45,.45f,y=.5f) }
                check(frames().isEmpty())
                ui { label("Касания").performClick() }
                stable()
                ui { check(!page.padActive);tap(display,45,.4f,y=.5f) }
                check(frames()==listOf("screen.tap"))
            }
            ui { act.navigateBack() }
            stable()
            test("leaving the screen stops streaming and clears the message") {
                check("screen.stop" in frames())
                ui { check(flatten(act.window.decorView).filterIsInstance<TextView>().none{it.text.contains("правами")}) }
            }
        } catch (e:Throwable) {
            reports+="FAIL setup ${e.javaClass.simpleName} ${e.message} ${e.stackTrace.firstOrNull()}"
        } finally {
            ui {
                Hub.conn=null; Hub.state=Hub.State.OFF; Hub.allow=backupAllow; Hub.status=backupStatus; Hub.pcName=backupName
                Prefs.screenControl=originalControl; Prefs.screenAutoKeyboard=originalKeyboard; Prefs.screenTouchpad=originalTouchpad
                act.finish()
            }
            pc.disconnect()
            runner.waitForIdleSync()
        }
        runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply{putString("stream",reports.joinToString("\n",postfix="\n"))})
    }
}
