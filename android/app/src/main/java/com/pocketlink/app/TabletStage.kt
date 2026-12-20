package com.pocketlink.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Point
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import com.pocketlink.app.TabletStage.Mode.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.min
import kotlin.math.roundToInt

/** A session belongs to one authenticated connection and a fresh random stream id. */
@SuppressLint("ClickableViewAccessibility")
internal class TabletStage(
    private val act: MainActivity,
    val link: PcConnection,
    internal val requested: Point,
    private val rate: Int,
    private val jpeg: Boolean,
    private val left: Boolean,
    private val prefs: SharedPreferences,
    private val previous: Long?,
    private val camera: WebcamSession,
    private val finished: (TabletStage,String) -> Unit
) : FrameLayout(act), TextureView.SurfaceTextureListener {
    internal enum class Mode(val label: String) { TOUCH("Касания и перо"), MOUSE("Мышь"), VIEW("Только просмотр") }
    private val id = ThreadLocalRandom.current().nextLong(1,Long.MAX_VALUE)
    private var mode = Mode.entries.getOrNull(prefs.getInt("mode",0)) ?: TOUCH
    private var menu: AlertDialog? = null
    private var infoDialog: AlertDialog? = null
    // From Android 14 MediaCodec reports each rendered buffer. Let the system
    // composite the video plane directly, without repainting the entire UI.
    private val direct = android.os.Build.VERSION.SDK_INT >= 34 && !jpeg
    private val image = ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val area = FrameLayout(act)
    private val status = tv(act,"Включаем отдельный монитор…",15f,Color.WHITE,true)
    @Volatile private var decoder: TabletDecoder? = null
    private val incoming: (ByteArray)->Unit = { decoder?.accept(it) }
    private var alive = true
    private var started = false
    private var lastSeq = 0
    private var lastVisible = 0L
    private var begun = SystemClock.elapsedRealtime()
    private var actual = Point(requested)
    private var summary = ""
    // Count renderer callbacks and JPEG view updates, not received packets.
    private var frames = 0
    private var sampleFrames = 0
    private var sampleTime = begun
    private var sampleBytes = 0L
    private var stats = ""
    private var held: JSONObject? = null
    private var mousePressed = false
    private var lastMove = 0L
    private var lastPing = 0L
    private val typeBox = hbox(act,5)
    private val keyboard = ScreenKeyboard(act, ::canInput, { value ->
        canInput() && link.sendText(value)
    }, { sendKey(it) })
    private val tools = hbox(act,4)
    private val compact = hbox(act)
    private val preview = TabletCameraTile(act,prefs) {
        camera.hiddenPreviewId = PhoneCameraService.previewId
        syncPreview()
        showTools()
    }
    private val restorePreview = iconBtn(act,R.drawable.ic_preview_show,46,T.accent,T.accentSoft) {
        camera.hiddenPreviewId = null
        syncPreview()
        showTools()
    }.apply {
        contentDescription = "Показать своё видео"
        tooltipText = contentDescription
    }
    private val cameraButton = iconBtn(act,R.drawable.ic_tablet_camera,46) { toggleCamera() }
    private val quickStop = iconBtn(act,R.drawable.ic_tablet_camera_live,46) {
        if (camera.waiting || PhoneCameraService.active) toggleCamera()
    }
    private val more = iconBtn(act,R.drawable.ic_more,46,Color.WHITE,0xcc272333.toInt()) { showTools() }
    private val typeButton = iconBtn(act,R.drawable.ic_keyboard,46,T.text,T.panel2) { toggleKeyboard() }
    private val pointerButton = iconBtn(act,R.drawable.ic_tablet_input,46,T.text,T.panel2) { chooseMode() }
    private var dockLeft = prefs.getBoolean("panelLeft",false)
    private var dockY = prefs.getFloat("panelY",.18f).coerceIn(0f,1f)
    private val margin = act.dp(8)
    private val hideTools = Runnable {
        if (alive && lastSeq > 0) {
            tools.visibility = GONE
            compact.visibility = if (typeBox.visibility == VISIBLE) GONE else VISIBLE
        }
    }

    init {
        isFocusableInTouchMode = true
        keepScreenOn = true
        setBackgroundColor(Color.BLACK)
        if (direct) {
            area.fill(SurfaceView(act).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        if (!started && live()) begin(holder.surface)
                    }
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: SurfaceHolder) = surfaceClosed()
                })
            })
        } else {
            area.fill(TextureView(act).apply { surfaceTextureListener = this@TabletStage })
        }
        area.fill(image)
        area.contentDescription = "Рабочий стол второго монитора"
        area.setOnTouchListener { _, e -> pointer(e) }
        area.setOnGenericMotionListener { _, e ->
            if (!canInput()) false
            else when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_MOVE -> { mouse(e,"move"); true }
                MotionEvent.ACTION_SCROLL -> { mouse(e,"wheel"); true }
                else -> false
            }
        }
        addView(area,LayoutParams(-1,-1,Gravity.CENTER))
        status.gravity = Gravity.CENTER
        status.setPadding(act.dp(16),act.dp(10),act.dp(16),act.dp(10))
        status.background = roundBg(0xdd16151d.toInt(),14,act)
        addView(status,LayoutParams(-2,-2,Gravity.CENTER))
        tools.background = roundBg(T.panel,28,act,T.line,1)
        val exit = iconBtn(act,R.drawable.ic_arrow_back,46,T.text,T.panel2) { finish() }
        exit.contentDescription = "Завершить второй экран"
        typeButton.contentDescription = "Клавиатура"
        pointerButton.contentDescription = "Режим ввода"
        tools.addView(exit)
        tools.addView(typeButton)
        tools.addView(pointerButton)
        tools.addView(cameraButton)
        tools.addView(restorePreview)
        tools.addView(iconBtn(act,R.drawable.ic_tune,46,T.accent,T.accentSoft) { details() }.apply {
            contentDescription = "Сведения о передаче"
        })
        more.contentDescription = "Панель второго экрана"
        more.tooltipText = "Перетащите кнопку к удобному краю"
        enableDockDrag()
        compact.addView(quickStop)
        compact.addView(more)
        compact.visibility = GONE
        fun floating() = LayoutParams(-2,-2)
        addView(preview,floating())
        addView(tools,floating())
        addView(compact,floating())
        typeBox.setBackgroundColor(T.panel)
        typeBox.visibility = GONE
        typeBox.addView(keyboard, lp(0,act.dp(44),weight=1f,l=10,ctx=act))
        typeBox.addView(btn(act,"Enter"){sendKey("enter")})
        typeBox.addView(iconBtn(act,R.drawable.ic_keyboard,46,T.accent,T.panel2) { hideKeyboard() }.apply {
            contentDescription="Скрыть клавиатуру"
        })
        addView(typeBox, LayoutParams(-1,-2,Gravity.BOTTOM))
        permissionsChanged()
        cameraChanged()
        postDelayed({ pulse() },400)
    }

    private fun videoHeight() = (height - if (typeBox.visibility == VISIBLE) typeBox.height else 0).coerceAtLeast(1)

    override fun onLayout(changed: Boolean, l:Int, t:Int, r:Int, b:Int) {
        super.onLayout(changed,l,t,r,b)
        // The small handle must not permanently block the window controls.
        for (v in arrayOf(tools,compact)) if (v.visibility == VISIBLE) {
            val x = if (dockLeft) margin else (width-margin-v.measuredWidth).coerceAtLeast(0)
            val usable = (videoHeight()-v.measuredHeight-2*margin).coerceAtLeast(0)
            val y = margin + (dockY*usable).roundToInt()
            v.layout(x,y,x+v.measuredWidth,y+v.measuredHeight)
        }
        if (preview.visibility == VISIBLE) {
            val panel = if (tools.visibility == VISIBLE) tools else compact.takeIf { it.visibility == VISIBLE }
            preview.place(width,videoHeight(),panel)
        }
    }

    private fun enableDockDrag() {
        var downX=0f
        var downY=0f
        var drag=false
        val origin=IntArray(2)
        val slop=android.view.ViewConfiguration.get(act).scaledTouchSlop
        more.setOnTouchListener { v,e ->
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX=e.rawX;downY=e.rawY;drag=false
                    getLocationOnScreen(origin)
                    v.isPressed=true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.abs(e.rawX-downX)>slop || kotlin.math.abs(e.rawY-downY)>slop) drag=true
                    if (drag) {
                        v.isPressed=false
                        dockLeft=e.rawX-origin[0] < width*.5f
                        val usable=(videoHeight()-v.height-2*margin).coerceAtLeast(1)
                        dockY=((e.rawY-origin[1]-v.height*.5f-margin)/usable).coerceIn(0f,1f)
                        requestLayout()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed=false
                    if (drag) prefs.edit().putBoolean("panelLeft",dockLeft).putFloat("panelY",dockY).apply()
                    else v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> v.isPressed=false
            }
            true
        }
    }

    private fun live() = alive && Hub.conn === link && link.isConnected && Hub.state == Hub.State.ONLINE
    private fun canInput() = live() && lastSeq > 0 && mode != VIEW && Hub.can("keyboard") &&
        Hub.can("screen") && SystemClock.elapsedRealtime()-lastVisible < 1600

    private fun send(action: String, data: JSONObject = JSONObject()) {
        if (live()) link.sendJson(data.put("t","tablet.$action").put("id",id))
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (!started && live()) begin(Surface(surface))
    }

    private fun begin(surface: Surface) {
        started = true
        begun = SystemClock.elapsedRealtime()
        val rendered: ((Int)->Unit)? = if (direct) ({ seq -> if (live()) confirm(seq) }) else null
        decoder = TabletDecoder(id, surface, rate, rendered, { sequence,bitmap ->
            Hub.main.post {
                if (live()) {
                    image.setImageBitmap(bitmap)
                    confirm(sequence)
                }
            }
        }, { message -> Hub.main.post { if (alive) finish(message) } })
        Hub.tabletSink = incoming
        send("start",JSONObject().put("w",requested.x).put("h",requested.y)
            .put("fps",rate).put("jpeg",jpeg).put("left",left).put("replace",previous ?: 0L))
    }

    private fun surfaceClosed() {
        if (alive) Hub.main.post { if (alive) finish("Поверхность экрана закрыта. Подключитесь снова.") }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        surfaceClosed()
        return true
    }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        if (live()) confirm(TabletFrames.presented(surface.timestamp, rate, decoder?.released ?: 0))
    }

    private fun confirm(sequence: Int) {
        if (sequence <= lastSeq) return
        lastVisible = SystemClock.elapsedRealtime()
        frames++
        val first = lastSeq == 0
        lastSeq = sequence
        if (first) {
            status.visibility = GONE
            showTools()
            sampleTime = lastVisible
            sampleFrames = frames
        }
        send("ping",JSONObject().put("seq",sequence))
        lastPing = lastVisible
    }

    private fun pulse() {
        if (!alive) return
        if (!live()) { finish("Связь с ПК потеряна."); return }
        val now = SystemClock.elapsedRealtime()
        if (now - (if (lastSeq > 0) lastVisible else begun) > 7500L) {
            finish(if (jpeg) "ПК не передаёт изображение. Проверьте драйвер в PocketLink на ПК."
                else "Не удалось показать кадры. Проверьте ПК или выберите «Совместимость JPEG».")
            return
        }
        if (started && now-lastPing > 900) {
            send("ping",JSONObject().put("seq",lastSeq))
            lastPing = now
        }
        if (lastSeq > 0 && now-sampleTime >= 1300) {
            val bytes = decoder?.bytes ?: 0
            stats = "%.1f кадр/с   ·   %.1f Мбит/с".format(
                (frames-sampleFrames)*1000.0/(now-sampleTime), (bytes-sampleBytes)*.008/(now-sampleTime))
            sampleFrames = frames
            sampleTime = now
            sampleBytes = bytes
            refreshDetails()
        }
        if (lastSeq > 0 && now-lastVisible > 1500) {
            cancelPointer()
            status.text = "Ожидаем изображение…"
            status.visibility = VISIBLE
        } else if (lastSeq > 0) status.visibility = GONE
        postDelayed({ pulse() },400)
    }

    fun state(data: JSONObject) {
        if (data.optLong("id") != id || !alive) return
        val message = data.optString("message")
        when (data.optString("code")) {
            "ready" -> {
                actual = Point(data.optInt("w").coerceIn(480,2560),data.optInt("h").coerceIn(480,2560))
                summary = message
                requestLayout()
                status.text = "Подключаем изображение…"
            }
            "input" -> { cancelPointer(); Hub.toast(message); showTools() }
            "stopped" -> finish(if (message == "Второй экран отключён.") "" else message)
            else -> finish(message.ifBlank { "Не удалось подключить второй экран." })
        }
    }

    // The IME and the local text bar both take space away from the monitor.
    // Size the actual touch target before layout, including during inset animations.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
        val available = (measuredHeight - if (typeBox.visibility == VISIBLE) typeBox.measuredHeight else 0).coerceAtLeast(1)
        val scale = min(measuredWidth.toDouble()/actual.x, available.toDouble()/actual.y)
        val w = (actual.x*scale).roundToInt().coerceAtLeast(1)
        val h = (actual.y*scale).roundToInt().coerceAtLeast(1)
        val params = area.layoutParams as LayoutParams
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.topMargin = (available-h)/2
        if (area.measuredWidth != w || area.measuredHeight != h) {
            area.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY))
        }
    }

    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        cancelPointer()
    }

    fun permissionsChanged() {
        val allowed = Hub.can("keyboard")
        typeButton.visibility = if (allowed && mode != VIEW) VISIBLE else GONE
        pointerButton.visibility = if (allowed) VISIBLE else GONE
        if (!allowed || mode == VIEW) { cancelPointer(); hideKeyboard() }
    }

    private fun syncPreview() {
        val id = PhoneCameraService.previewId
        // Ownership only decides whether leaving the display stops the stream.
        // previewId already limits the picture to the live request on this PC.
        val show = alive && camera.allowed && id != null && typeBox.visibility != VISIBLE
        val hidden = id != null && id == camera.hiddenPreviewId
        preview.showVideo(show && !hidden)
        restorePreview.visibility = if (show && hidden) VISIBLE else GONE
    }

    fun cameraChanged() {
        if (!alive) return
        val active = PhoneCameraService.active
        val waiting = camera.waiting || PhoneCameraService.starting
        val action = when {
            waiting -> "Отменить запуск камеры"
            camera.ownsCamera -> "Остановить фронтальную камеру"
            active -> "Остановить веб-камеру"
            else -> "Включить фронтальную камеру"
        }
        val icon = when {
            waiting -> R.drawable.ic_timer
            active -> R.drawable.ic_tablet_camera_live
            else -> R.drawable.ic_tablet_camera
        }
        val color = when {
            waiting -> T.primary
            active -> Color.rgb(16, 123, 87)
            else -> T.panel2
        }
        for (button in arrayOf(cameraButton, quickStop)) {
            button.contentDescription = action
            button.tooltipText = action
            button.setImageResource(icon)
            button.setColorFilter(if (active || waiting) Color.WHITE else T.text)
            button.background = ripple(roundBg(color,23,act))
        }
        cameraButton.visibility = if (camera.available || waiting || active) VISIBLE else GONE
        quickStop.visibility = if (waiting || active) VISIBLE else GONE
        syncPreview()
        refreshDetails()
    }

    private fun toggleCamera() {
        if (!live()) return
        cancelPointer()
        if (camera.waiting || PhoneCameraService.active) {
            camera.stop()
            showTools()
            return
        }
        if (lastSeq == 0 || !camera.available) return
        if (!camera.allowed) {
            cameraProblem(act.getString(R.string.camera_denied_pc))
            return
        }
        val display = resources.configuration
        val stopHint = if (display.screenHeightDp / display.fontScale >= 360f)
            "\n\nСвоё видео можно перемещать. Кнопка «−» скроет окно, а зелёная кнопка остановит передачу." else ""
        menu = AlertDialog.Builder(act)
            .setTitle("Включить фронтальную камеру?")
            .setMessage("На ПК «${Hub.pcName.ifBlank { "PocketLink" }}» выберите PocketLink Camera. Микрофон включается отдельно.$stopHint")
            .setPositiveButton("Включить") { _,_ ->
                if (live() && lastSeq > 0) {
                    camera.prepare()
                    showTools()
                }
            }
            .setNegativeButton("Отмена",null).show()
    }

    fun cameraProblem(message: String) {
        if (!live() || !isShown) return
        menu?.dismiss()
        menu = AlertDialog.Builder(act).setTitle("Камера недоступна")
            .setMessage(message).setPositiveButton("Понятно",null).show()
    }

    private fun showTools() {
        removeCallbacks(hideTools)
        if (typeBox.visibility == VISIBLE) return
        compact.visibility = GONE
        tools.visibility = VISIBLE
        if (lastSeq > 0) postDelayed(hideTools,3800)
    }

    private fun chooseMode() {
        cancelPointer()
        menu = AlertDialog.Builder(act).setTitle("Режим ввода")
            .setSingleChoiceItems(Mode.entries.map { it.label }.toTypedArray(), mode.ordinal) { d,i ->
                mode = Mode.entries[i]
                prefs.edit().putInt("mode",i).apply()
                permissionsChanged()
                d.dismiss()
                showTools()
            }.setNegativeButton("Отмена",null).show()
    }

    private fun detailsText(): String {
        val cameraInfo = when {
            camera.waiting -> "Ожидаем подтверждения камеры от ПК…"
            camera.ownsCamera -> "Фронтальная камера → ПК · " + PhoneCameraService.sendInfo
            PhoneCameraService.active -> "Отдельная веб-камера продолжит работу после закрытия монитора."
            else -> ""
        }
        val screenInfo = listOf(summary, stats, decoder?.decoderName.orEmpty())
            .filter { it.isNotBlank() }.joinToString("\n")
        return listOf(Hub.connectionLabel, screenInfo, cameraInfo,
            if (Hub.can("keyboard")) mode.label else VIEW.label,
            "Перетащите три точки к удобному краю. «Назад» отключает монитор.")
            .filter { it.isNotBlank() }.joinToString("\n\n")
    }

    private fun refreshDetails() {
        infoDialog?.takeIf { it.isShowing }?.setMessage(detailsText())
    }

    private fun details() {
        cancelPointer()
        menu = AlertDialog.Builder(act).setTitle("Второй экран").setMessage(detailsText())
            .setPositiveButton("Понятно",null)
            .setNegativeButton("Завершить") { _,_ -> finish() }.show()
        infoDialog = menu
        infoDialog?.setOnDismissListener { if (infoDialog === it) infoDialog = null }
    }

    private fun toggleKeyboard() {
        if (hideKeyboard() || !canInput()) return
        // A landscape IME can leave less than a button's height above the
        // text bar. Keep the same stop action in reach without covering video.
        compact.removeView(quickStop)
        typeBox.addView(quickStop,1)
        typeBox.visibility = VISIBLE
        syncPreview()
        act.setScreenImmersive(true,hideSystemBars=false)
        if (lastSeq > 0) hideTools.run()
        keyboard.show()
    }

    fun hideKeyboard(): Boolean {
        if (typeBox.visibility != VISIBLE) return false
        keyboard.dismiss()
        typeBox.visibility = GONE
        typeBox.removeView(quickStop)
        compact.addView(quickStop,0)
        syncPreview()
        if (alive && lastSeq > 0) hideTools.run()
        requestFocus()
        act.setScreenImmersive(true)
        return true
    }

    private fun sendKey(key: String, mods: JSONArray = JSONArray()) {
        if (canInput()) link.sendJson(JSONObject().put("t","key").put("k",key).put("m",mods))
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!canInput() || event.deviceId < 0 || typeBox.visibility == VISIBLE) return super.dispatchKeyEvent(event)
        val code = event.keyCode
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        val mods = JSONArray()
        if (event.isCtrlPressed) mods.put("ctrl")
        if (event.isAltPressed) mods.put("alt")
        if (event.isShiftPressed) mods.put("shift")
        if (event.isMetaPressed) mods.put("win")
        val key = when (code) {
            KeyEvent.KEYCODE_TAB -> "tab"
            KeyEvent.KEYCODE_DEL -> "backspace"
            KeyEvent.KEYCODE_FORWARD_DEL -> "delete"
            KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER -> "enter"
            KeyEvent.KEYCODE_ESCAPE -> "esc"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_PAGE_UP -> "pageup"
            KeyEvent.KEYCODE_PAGE_DOWN -> "pagedown"
            KeyEvent.KEYCODE_MOVE_HOME -> "home"
            KeyEvent.KEYCODE_MOVE_END -> "end"
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "f${code-KeyEvent.KEYCODE_F1+1}"
            else -> {
                if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
                    if (code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) ('a'+(code-KeyEvent.KEYCODE_A)).toString()
                    else if (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) (code-KeyEvent.KEYCODE_0).toString()
                    else return super.dispatchKeyEvent(event)
                } else {
                    if (!event.isPrintingKey && code != KeyEvent.KEYCODE_SPACE) return super.dispatchKeyEvent(event)
                    val value = event.unicodeChar
                    if (!Character.isValidCodePoint(value) || value < 32) return super.dispatchKeyEvent(event)
                    link.sendText(String(Character.toChars(value)))
                    return true
                }
            }
        }
        sendKey(key,mods)
        return true
    }

    private val hold = object : Runnable {
        override fun run() {
            if (!canInput()) { cancelPointer(); return }
            val points = held ?: return
            send("pointer",points)
            postDelayed(this,85)
        }
    }

    private fun cancelPointer() {
        removeCallbacks(hold)
        if (held != null || mousePressed) send("pointer",JSONObject().put("cancel",true))
        held = null
        mousePressed = false
    }

    private fun mouse(event: MotionEvent,action: String) {
        if (area.width < 1 || area.height < 1) return
        val data = JSONObject().put("kind","mouse").put("action",action)
            .put("x",(event.x/area.width).coerceIn(0f,1f).toDouble())
            .put("y",(event.y/area.height).coerceIn(0f,1f).toDouble())
            .put("button",if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) 1 else 0)
        if (action == "wheel") data.put("dy",(event.getAxisValue(MotionEvent.AXIS_VSCROLL)*120).roundToInt())
        if (action == "down") mousePressed = true
        if (action == "up") mousePressed = false
        send("pointer",data)
    }

    private fun pointer(event: MotionEvent): Boolean {
        if (!canInput() || event.actionMasked == MotionEvent.ACTION_CANCEL) { cancelPointer(); return true }
        val tool = event.getToolType(0)
        val pen = tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_MOVE && event.eventTime-lastMove < 8) return true
        lastMove = event.eventTime
        if (mode == MOUSE || tool == MotionEvent.TOOL_TYPE_MOUSE) {
            when (action) {
                MotionEvent.ACTION_DOWN -> mouse(event,"down")
                MotionEvent.ACTION_MOVE -> if (mousePressed) mouse(event,"move")
                MotionEvent.ACTION_UP -> if (mousePressed) mouse(event,"up")
                MotionEvent.ACTION_POINTER_DOWN -> cancelPointer()
            }
            return true
        }
        if (event.pointerCount>10 || area.width < 1 || area.height < 1) { cancelPointer(); return true }
        val points = JSONArray()
        for (i in 0 until event.pointerCount) {
            if (action==MotionEvent.ACTION_UP || (action==MotionEvent.ACTION_POINTER_UP && i==event.actionIndex)) continue
            if (pen && i > 0) continue
            points.put(JSONObject().put("id",event.getPointerId(i))
                .put("x",(event.getX(i)/area.width).coerceIn(0f,1f).toDouble())
                .put("y",(event.getY(i)/area.height).coerceIn(0f,1f).toDouble())
                .put("p",event.getPressure(i).coerceIn(0f,1f).toDouble())
                .put("eraser",tool == MotionEvent.TOOL_TYPE_ERASER))
        }
        val update = JSONObject().put("kind",if (pen) "pen" else "touch").put("points",points)
        removeCallbacks(hold)
        send("pointer",update)
        held = update.takeIf { points.length() != 0 }
        if (held != null) postDelayed(hold,85)
        return true
    }

    private fun finish(message: String = "") = finished(this,message)

    // Hand the display over to a fresh decoder, keeping the Windows monitor
    // attached. Back/connection loss during the transition still stops it.
    fun retireForResize(): Long? {
        val active = if (started) id else previous
        close(handoff = true)
        return active
    }

    fun close(handoff: Boolean = false) {
        if (!alive) return
        removeCallbacks(hideTools)
        menu?.dismiss()
        menu = null
        cancelPointer()
        hideKeyboard()
        if (!handoff) {
            if (started) send("stop")
            else if (previous != null && live()) link.sendJson(JSONObject().put("t","tablet.stop").put("id",previous))
        }
        alive = false
        preview.showVideo(false)
        keepScreenOn = false
        if (Hub.tabletSink === incoming) Hub.tabletSink = null
        decoder?.close()
        decoder = null
        image.setImageDrawable(null)
    }
}
