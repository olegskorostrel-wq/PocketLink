package com.pocketlink.app.qa

import android.app.AlertDialog
import android.app.Instrumentation
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONObject

/** Called only by TabletQa on the disposable API 35 AVD with an emulated front lens. */
internal class TabletCameraQa(
    private val r: Instrumentation,
    private val page: TabletPage,
    private val query: (Boolean?, Array<out Pair<String,Any>>) -> JSONObject,
    private val shot: (String) -> Unit,
    private val pass: (String) -> Unit
) {
    private val ctx = r.targetContext
    private val start = "Включить фронтальную камеру"
    private val stop = "Остановить фронтальную камеру"

    private fun <V> ui(action: () -> V): V {
        var result: Result<V>? = null
        r.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    private fun await(label: String, timeout: Long = 7500, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timeout: $label" }
            Thread.sleep(65)
        }
    }

    private fun tree(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { tree(v.getChildAt(it)) } else emptyList()

    private fun visible(label: String) = ui {
        tree(page.root).singleOrNull { it.isShown && it.contentDescription == label }
    }

    private fun touch(label: String) {
        await(label) { visible(label) != null }
        val point = ui {
            val v = checkNotNull(tree(page.root).singleOrNull { it.isShown && it.contentDescription == label })
            val xy = IntArray(2)
            v.getLocationOnScreen(xy)
            check(v.width > 0 && v.height > 0 && xy[0] >= 0 && xy[1] >= 0 &&
                xy[0]+v.width <= page.root.resources.displayMetrics.widthPixels &&
                xy[1]+v.height <= page.root.resources.displayMetrics.heightPixels) { "Clipped: $label" }
            (xy[0]+v.width/2f) to (xy[1]+v.height/2f)
        }
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            try { r.sendPointerSync(e) } finally { e.recycle() }
            Thread.sleep(45)
        }
    }

    private fun dialog(s: TabletStage): AlertDialog {
        var found: AlertDialog? = null
        await("camera dialog") {
            found = ui { (s.javaClass.getDeclaredField("menu").apply { isAccessible=true }.get(s) as? AlertDialog)
                ?.takeIf { it.isShowing && it.window?.decorView?.hasWindowFocus() == true } }
            found != null
        }
        return checkNotNull(found)
    }

    private fun dismiss(d: AlertDialog, accept: Boolean) {
        ui { d.getButton(if (accept) AlertDialog.BUTTON_POSITIVE else AlertDialog.BUTTON_NEGATIVE).performClick() }
        await("camera dialog closed") { ui { !d.isShowing } }
    }

    fun host(vararg params: Pair<String,Any>) = query(null, params)
    private fun setup(vararg params: Pair<String,Any>) = query(true, arrayOf("camera" to true, *params))
    private fun tools() {
        if (visible("Панель второго экрана") != null) touch("Панель второго экрана")
    }

    private fun confirm(s: TabletStage, capture: Boolean = false) {
        tools()
        touch(start)
        val d = dialog(s)
        if (capture) shot("20-consent")
        check(ui { d.getButton(AlertDialog.BUTTON_POSITIVE).text == "Включить" })
        dismiss(d, true)
    }

    private fun permission(allow: Boolean) {
        val button = if (allow) "permission_allow_foreground_only_button" else "permission_deny_button"
        val automation = r.uiAutomation
        val info = automation.serviceInfo
        val oldFlags = info.flags
        var choice: AccessibilityNodeInfo? = null
        // API 35 can render the denial label with a typographic apostrophe. Look up the
        // controller's resource ID first. Never choose by coordinates or button order.
        try {
            info.flags = oldFlags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            await("Android camera permission") {
                val root = automation.rootInActiveWindow ?: return@await false
                val pkg = root.packageName.toString()
                if (pkg !in setOf("com.android.permissioncontroller","com.google.android.permissioncontroller")) return@await false
                val label = if (allow) "While using the app" else "Don't allow"
                val ids = setOf(pkg, "com.android.permissioncontroller")
                choice = ids.asSequence()
                    .flatMap { root.findAccessibilityNodeInfosByViewId("$it:id/$button").asSequence() }
                    .firstOrNull { it.isEnabled && it.isClickable && it.isVisibleToUser }
                    ?: root.findAccessibilityNodeInfosByText(if (allow) "While using" else "allow")
                        .singleOrNull { it.isEnabled && it.isClickable && it.isVisibleToUser &&
                            it.text?.toString()?.replace('’', '\'') == label }
                choice != null
            }
            shot("21-permission")
            check(checkNotNull(choice).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        } finally {
            info.flags = oldFlags
            automation.serviceInfo = info
        }
    }

    fun checkSelfView(stage: TabletStage) {
        await("self view showing outgoing video") {
            ui {
                val view=tree(stage).filterIsInstance<CameraPreview>().single()
                val tile=view.parent as View
                view.isShown && view.hasFrame && tile.left>=0 && tile.top>=0 && tile.right<=stage.width &&
                    tile.bottom<=stage.height && kotlin.math.abs(view.width.toFloat()/view.height-view.aspect)<.025f
            }
        }
    }

    fun testPreview(stage: TabletStage) {
        checkSelfView(stage)
        val before=host()
        val tile=checkNotNull(visible("Увеличить своё видео"))
        val width=ui { tile.width }
        touch("Увеличить своё видео")
        await("change of size") { ui { tile.width>width } }
        shot("41-large")
        touch("Уменьшить своё видео")
        await("size restored") { ui { tile.width==width } }
        val (x,y)=ui {
            val p=IntArray(2)
            tile.getLocationOnScreen(p)
            (p[0]+tile.width*.45f) to (p[1]+tile.height*.65f)
        }
        val begin=SystemClock.uptimeMillis()
        for (i in 0..10) {
            val action=when(i){0->MotionEvent.ACTION_DOWN;10->MotionEvent.ACTION_UP;else->MotionEvent.ACTION_MOVE}
            val e=MotionEvent.obtain(begin,SystemClock.uptimeMillis(),action,x*(1f-i*.068f),y*(1f-i*.032f),0)
            e.source=InputDevice.SOURCE_TOUCHSCREEN
            try { r.sendPointerSync(e) } finally { e.recycle() }
            Thread.sleep(35)
        }
        await("tile moves") { ui { tile.left < stage.width/2 && tile.width==width } }
        checkSelfView(stage)
        shot("42-drag")
        touch("Скрыть своё видео")
        await("hidden preview drops frame") {
            ui { tree(stage).filterIsInstance<CameraPreview>().single().let { !it.isShown && !it.hasFrame } }
        }
        check(live().getLong("cameraFrames")>before.getLong("cameraFrames"))
        shot("43-hidden")
        tools()
        touch("Показать своё видео")
        checkSelfView(stage)
        shot("44-return")
        val after=host()
        for (key in listOf("taps","pen","mouse","cameraStarts","cameraStops","audioPackets"))
            check(after.getInt(key)==before.getInt(key)){"Preview gesture leaked: $key"}
        pass("Visible self view resizes, drags and hides, no pointer leakage, new frames after show without camera restart")
    }

    fun stopped() {
        await("camera released") { !PhoneCameraService.active && host().let { !it.getBoolean("prepared") && !it.getBoolean("cameraActive") && !it.getBoolean("cameraIndicator") } }
    }

    fun live(): JSONObject {
        await("front frames at Windows", 12000) {
            PhoneCameraService.active && host().optBoolean("cameraActive")
        }
        val info = host("decode" to true)
        check(info.getBoolean("front") && info.getBoolean("valid") && info.getBoolean("prepared"))
        check(info.getBoolean("cameraIndicator") && info.getInt("audioPackets") == 0)
        return info
    }

    fun begin(s: TabletStage, capture: Boolean = false): JSONObject {
        confirm(s, capture)
        if (ctx.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            permission(true)
        val info = live()
        await("working camera indicator") { visible(stop) != null }
        check(Prefs.cameraFacing == "back")
        if (capture) {
            readPixels(true)
            checkSelfView(s)
            shot("22-live")
            pass("Visible consent, front JPEG decoded by Windows ${info.getString("cameraSize")}, angle ${info.getInt("angle")}, no microphone, rear preference retained")
        }
        return info
    }

    fun denied(s: TabletStage) {
        val count = host().getInt("cameraStarts")
        confirm(s, true)
        permission(false)
        val d = dialog(s)
        shot("23-denied")
        check(ui { d.findViewById<TextView>(android.R.id.message).text.contains("Разрешите") })
        dismiss(d,true)
        stopped()
        check(host().getInt("cameraStarts")==count)
        pass("Denied Android permission: camera never prepared, monitor stays live")
    }

    fun sample(label: String, ms: Long, measure: (Long) -> Unit) {
        val a = live()
        val at = SystemClock.elapsedRealtime()
        measure(ms)
        val b = live()
        val dt = SystemClock.elapsedRealtime()-at
        val frames = b.getLong("cameraFrames") - a.getLong("cameraFrames")
        check(frames > 1 && a.getInt("cameraStarts") == b.getInt("cameraStarts"))
        pass("$label · ${b.getString("cameraSize")} · $frames JPEG in ${dt}ms (${frames*10000/dt/10.0} fps), no audio")
    }

    fun details(s: TabletStage) {
        tools()
        touch("Сведения о передаче")
        val d = dialog(s)
        val info = ui { d.findViewById<TextView>(android.R.id.message).text.toString() }
        val rate = info.substringAfter("Фронтальная камера → ПК · ", "").substringBefore("\n\n")
        check(rate.contains("кадр/с") && rate.contains("Мбит/с") && info.substringBefore(rate).contains("кадр/с"))
        check(rate.substringAfter("\n").substringBefore(" ").replace(',', '.').toDouble() > 0)
        shot("38-details")
        val stale = host("staleStop" to true)
        check(stale.getBoolean("staleRejected") && stale.getBoolean("cameraIndicator"))
        pass("Windows camera indicator follows received frames, stale session cannot stop the live device")
        host("cameraStop" to true)
        stopped()
        await("camera line removed from open details") {
            ui { d.isShowing && !d.findViewById<TextView>(android.R.id.message).text.contains("Фронтальная камера") }
        }
        check(host().getBoolean("attached"))
        shot("39-details-stopped")
        dismiss(d, true)
        pass("Separate desktop and outgoing camera measurements, PC stop refreshes open details · " + rate.replace('\n',' '))
    }

    fun stopWhileTyping() {
        val active = checkNotNull(visible(stop))
        val keyboard = ui { tree(page.root).filterIsInstance<ScreenKeyboard>().single() }
        ui {
            check(active.parent === keyboard.parent && active.top >= 0 && active.bottom <= (keyboard.parent as View).height)
            check(active.left >= keyboard.right)
        }
        touch(stop)
        stopped()
        readPixels(false)
        check(ui { keyboard.isShown } && host().getBoolean("attached"))
        shot("37-keyboard-stopped")
        pass("Stop control stays inside text bar, stops video by real tap and leaves the keyboard and monitor open")
    }

    fun quickStop() {
        await("collapsed control") { visible("Панель второго экрана") != null }
        shot("24-collapsed")
        touch(stop)
        stopped()
        readPixels(false)
        val before = host().getLong("cameraFrames")
        Thread.sleep(370)
        check(host().getLong("cameraFrames") == before && host().getBoolean("attached"))
        check(visible("Скрыть своё видео")==null && visible("Показать своё видео")==null)
        pass("Compact stop control halts only camera; no new accepted frames")
    }

    fun checks(s: TabletStage) {
        val initial = host().getInt("cameraStarts")
        tools()
        touch(start)
        dismiss(dialog(s),false)
        check(host().getInt("cameraStarts")==initial)
        setup("denyCamera" to true)
        await("PC denies camera") { !Hub.can("camera") }
        tools()
        touch(start)
        val blocked = dialog(s)
        shot("25-no-pc-permission")
        dismiss(blocked,true)
        check(host().getInt("cameraStarts")==initial && !PhoneCameraService.active)
        setup("cameraMode" to "missing")
        await("PC allows camera") { Hub.can("camera") }
        confirm(s)
        val missing = dialog(s)
        shot("26-no-component")
        check(ui { missing.findViewById<TextView>(android.R.id.message).text.contains("PocketLink Camera") })
        dismiss(missing,true)
        stopped()
        pass("Cancelled consent, denied PC permission and missing component do not interrupt the desktop")
        setup("cameraMode" to "slow")
        confirm(s)
        host("stale" to true)
        Thread.sleep(220)
        check(!PhoneCameraService.active)
        shot("27-pending")
        touch("Отменить запуск камеры")
        Thread.sleep(1950)
        stopped()
        pass("A reply for another request and a delayed start after cancellation are ignored")
        setup()
        repeat(3) {
            begin(s)
            touch(stop)
            stopped()
        }
        pass("Three immediate stops and restarts after the first visible frame")
        begin(s)
        setup("denyCamera" to true)
        stopped()
        setup()
        await("PC re-enabled") { Hub.can("camera") }
        check(!PhoneCameraService.active)
        begin(s)
        query(true, emptyArray())
        await("camera module revoked") { !Hub.remoteModuleEnabled("camera") }
        stopped()
        tools()
        check(visible(start)==null && visible(stop)==null)
        shot("28-disabled")
        setup()
        await("camera module back") { Hub.remoteModuleEnabled("camera") && Hub.can("camera") }
        begin(s)
        ui { Modules.setEnabled(ctx,"camera",false) }
        stopped()
        tools()
        await("local module disabled") { visible(start)==null && visible(stop)==null }
        ui { Modules.setEnabled(ctx,"camera",true) }
        await("local module re-enabled") { visible(start)!=null }
        check(!PhoneCameraService.active && host().getBoolean("attached"))
        pass("Stop from PC, PC grant revocation and disabling either module stop camera with no automatic restart")
    }


    fun noFront(s: TabletStage) {
        val n = host().getLong("cameraFrames")
        confirm(s)
        if (!Features.granted(android.Manifest.permission.CAMERA)) permission(true)
        val d = dialog(s)
        shot("31-no-front")
        check(ui { d.findViewById<TextView>(android.R.id.message).text.contains("Фронтальная камера недоступна") })
        dismiss(d,true)
        stopped()
        check(host().getLong("cameraFrames")==n)
        pass("Without a front camera no rear frame is sent and the desktop stays open")
    }

    fun independent(act: MainActivity, startMonitor: () -> TabletStage, back: () -> Unit) {
        val web = ui {
            Prefs.cameraFacing = "front"
            WebcamPage(act).also { act.openUtility(it) }
        }
        await("webcam page") { ui { web.root.isShown && web.root.alpha == 1f } }
        fun webButton(label: String) = ui {
            tree(web.root).filterIsInstance<TextView>().single { it.isShown && it.isClickable && it.text.toString()==label }.performClick()
        }
        val two = ui { tree(web.root).filterIsInstance<TextView>().any { it.isShown && it.text=="Задняя" } }
        if (two) {
            webButton("Задняя")
            check(Prefs.cameraFacing=="back" && !PhoneCameraService.active)
            webButton("Передняя")
            check(Prefs.cameraFacing=="front" && !PhoneCameraService.active)
        }
        shot("31-webcam-setup")
        webButton("Использовать как веб-камеру")
        val n=live().getInt("cameraStarts")
        fun hasVideo() = ui { tree(web.root).filterIsInstance<CameraPreview>().single().hasFrame }
        await("standalone preview") { hasVideo() }
        fun controlsVisible() = ui {
            val widgets = tree(web.root)
            val preview = widgets.filterIsInstance<CameraPreview>().single()
            val stop = widgets.filterIsInstance<TextView>().single { it.text.toString()=="Остановить веб-камеру" }
            val format = PhoneCameraService.outputFormat ?: return@ui false
            val label = widgets.filterIsInstance<TextView>().singleOrNull { it.text.toString()==format } ?: return@ui false
            listOf(preview,stop,label).all { v ->
                val rect=android.graphics.Rect()
                v.getGlobalVisibleRect(rect) && rect.width()==v.width && rect.height()==v.height
            }
        }
        await("webcam picture, stream format and stop button visible",3600) { controlsVisible() }
        shot("32-standalone")
        pass("Webcam picture, actual stream format and stop button fit without scrolling")
        if (two) {
            for ((label, front) in listOf("Задняя" to false, "Передняя" to true)) {
                val previous = host().getLong("cameraFrames")
                webButton(label)
                await("stream switch $label",12000) {
                    host().let { it.optBoolean("cameraActive") && it.getLong("cameraFrames")>previous &&
                        it.getBoolean("front")==front } && hasVideo()
                }
                check(host("decode" to true).let { it.getBoolean("valid") && it.getInt("audioPackets")==0 })
                shot(if (front) "32b-front" else "32a-back")
            }
            pass("Visible lens selector switches rear and front live, matching decoded frames on Windows without audio")
        }
        back()
        await("tablet page after standalone") { ui { page.root.isShown && page.root.alpha==1f } }
        val joined = startMonitor()
        checkSelfView(joined)
        check(visible("Остановить веб-камеру") != null)
        check(visible("Скрыть своё видео") != null)
        check(live().getInt("cameraStarts")==n)
        shot("33-existing")
        pass("Existing webcam shows local video on the second display without starting another capture")
        back()
        await("standalone remains") { !host().getBoolean("attached") }
        val count=live().getLong("cameraFrames")
        Thread.sleep(470)
        check(live().let { it.getInt("cameraStarts")==n && it.getLong("cameraFrames")>count })
        ui { act.openUtility(web) }
        await("standalone preview after display") {
            ui { web.root.isShown && web.root.alpha==1f && tree(web.root).filterIsInstance<CameraPreview>().single().hasFrame }
        }
        check(live().getInt("cameraStarts")==n)
        webButton("Остановить веб-камеру")
        stopped()
        back()
        await("return after independent") { ui { page.root.isShown && page.root.alpha==1f } }
        ui { Prefs.cameraFacing = "back" }
        pass("Standalone camera survives entering and leaving monitor, no restart, can be stopped on its own page")
    }

    fun readPixels(expect: Boolean) {
        await("isolated Windows camera source output") {
            val probe = host("readFrame" to true)
            probe.getLong("served") > 0 && probe.getBoolean("colored") == expect
        }
        pass(if (expect) "Actual Windows PhoneFrameReader returned visible pixels through the isolated pipe"
             else "Windows PhoneFrameReader returned black pixels after stop")
    }

    fun slowStart(s: TabletStage) {
        setup("cameraMode" to "slow")
        confirm(s)
        await("pending start") { visible("Отменить запуск камеры") != null }
    }

    fun verifyRotation(before: JSONObject) {
        Thread.sleep(620)
        val now = live()
        check(before.getInt("cameraStarts") == now.getInt("cameraStarts"))
        check(before.getLong("cameraFrames") < now.getLong("cameraFrames"))
        check(kotlin.math.abs(now.getInt("angle") - before.getInt("angle")) % 180 == 90)
        readPixels(true)
        shot("29-portrait")
        pass("Rotation retains camera session and changes JPEG direction ${before.getInt("angle")} to ${now.getInt("angle")} degrees")
    }
}
