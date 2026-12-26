package com.pocketlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Gravity
import android.view.View
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Показывает кадры экрана ПК; тап = клик, долгий тап = правый клик. */
@SuppressLint("ClickableViewAccessibility")
class PcScreenView(context: Context) : FrameLayout(context) {
    init { setWillNotDraw(false) }
    var onTap: ((x: Float, y: Float, button: Int) -> Unit)? = null
    private var bmp: Bitmap? = null
    private var video: TextureView? = null
    private var videoWidth = 0
    private var videoHeight = 0
    private var jpegDrawn: (() -> Unit)? = null
    private var latest: Pair<ByteArray, (() -> Unit)?>? = null
    private val dst = RectF()
    internal val picture: RectF get() = dst
    internal val navigator = ScreenViewport(this)
    internal var onZoom: (Boolean) -> Unit = {}
    internal var sourceWidth = 0
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    // At most one live display. Do not retain a decoder thread on every return to this page.
    private companion object {
        val decoder = Executors.newSingleThreadExecutor { r -> Thread(r, "pl-decode").apply { isDaemon = true } }
    }
    private val busy = AtomicBoolean(false)
    var onFrameReady: ((Long) -> Unit)? = null
    internal var onTextReady: ((Long) -> Unit)? = null
    internal val textLayer = RemoteTextLayer(this, decoder)
    internal val imageSize get() = if (video != null) "$videoWidth × $videoHeight" else bmp?.let { "${it.width} × ${it.height}" }

    private var generation = 0
    private var zoom = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var editorPoint: Pair<Float,Float>? = null
    private var savedViewport: Triple<Float,Float,Float>? = null

    private fun setZoom(value: Float) {
        val enlarged = zoom > 1f
        zoom = value.coerceIn(1f, 5f)
        if (enlarged != (zoom > 1f)) {
            navigator.visibility = if (zoom > 1f) View.VISIBLE else View.GONE
            onZoom(zoom > 1f)
        }
        invalidate()
    }

    internal fun toggleReading(point: Pair<Float,Float>?) {
        if (dst.isEmpty || savedViewport != null) return
        if (zoom > 1f) {
            setZoom(1f)
            offsetX = 0f
            offsetY = 0f
            return
        }
        val pixels = sourceWidth.takeIf { it > 0 } ?: (bmp?.width ?: videoWidth)
        setZoom(maxOf(2f,pixels * 1.25f / dst.width()))
        offsetX = (0.5f - (point?.first ?: 0.5f)) * dst.width() * zoom
        offsetY = (0.5f - (point?.second ?: 0.5f)) * dst.height() * zoom
    }

    internal fun moveTo(x: Float, y: Float) {
        if (zoom <= 1f || savedViewport != null) return
        offsetX = (0.5f - x) * dst.width()
        offsetY = (0.5f - y) * dst.height()
        invalidate()
    }

    fun focusEditor(point: Pair<Float,Float>?) {
        if (savedViewport == null) savedViewport = Triple(zoom, offsetX, offsetY)
        editorPoint = point ?: (0.5f to 0.5f)
        invalidate()
    }

    fun restoreViewport() {
        savedViewport?.let { (scale,x,y) -> setZoom(scale); offsetX = x; offsetY = y }
        savedViewport = null
        editorPoint = null
        invalidate()
    }

    private var multipleTouch = false
    private var previousX = 0f
    private var previousY = 0f

    fun clear() {
        textLayer.clear()
        generation++
        latest = null
        jpegDrawn = null
        video?.let {
            it.surfaceTextureListener = null
            removeView(it)
        }
        video = null
        videoWidth = 0
        videoHeight = 0
        cancelTouches()
        bmp = null
        dst.setEmpty()
        setZoom(1f)
        sourceWidth = 0
        offsetX = 0f
        offsetY = 0f
        invalidate()
    }

    internal fun cancelTouches() {
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now,now,MotionEvent.ACTION_CANCEL,0f,0f,0)
        try { gd.onTouchEvent(cancel); scaler.onTouchEvent(cancel) } finally { cancel.recycle() }
        multipleTouch = true
    }

    internal fun videoSize(w: Int, h: Int) {
        if (w == videoWidth && h == videoHeight) return
        videoWidth = w
        videoHeight = h
        invalidate()
    }

    internal fun attachVideo(w: Int, h: Int, listener: TextureView.SurfaceTextureListener) {
        videoSize(w,h)
        val surface = TextureView(context).apply {
            pivotX = 0f
            pivotY = 0f
            surfaceTextureListener = listener
        }
        video = surface
        addView(surface, LayoutParams(-1,-1))
        invalidate()
    }

    /** Keep just the newest JPEG while a decode is in progress, including the final still. */
    fun push(jpeg: ByteArray, drawn: (() -> Unit)? = null) {
        if (!busy.compareAndSet(false, true)) {
            latest = jpeg to drawn
            return
        }
        val frameGeneration = generation
        val receivedAt = android.os.SystemClock.elapsedRealtime()
        decoder.execute {
            val b = runCatching {
                val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, info)
                require(info.outMimeType == "image/jpeg" && info.outWidth in 1..8192 && info.outHeight in 1..8192 &&
                    info.outWidth * info.outHeight <= 16_777_216)
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            }.getOrNull()
            // Hold the single-frame limit until the UI takes ownership. A queued or
            // invalid frame must never re-enable input on an old desktop image.
            if (!Hub.main.post {
                busy.set(false)
                if (b == null || generation != frameGeneration || !isAttachedToWindow || video != null) b?.recycle()
                else {
                    bmp = b
                    jpegDrawn = {
                        onFrameReady?.invoke(receivedAt)
                        drawn?.invoke()
                    }
                    invalidate()
                }
                latest?.let { latest = null; push(it.first,it.second) }
            }) {
                b?.recycle()
                busy.set(false)
            }
        }
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(if (bmp == null && video == null) T.panel else Color.BLACK)
        val imageWidth = videoWidth.takeIf { it > 0 } ?: bmp?.width ?: return
        val imageHeight = videoHeight.takeIf { it > 0 } ?: bmp?.height ?: return
        if (width == 0 || height == 0) return
        // Keep the tapped line legible even when the IME leaves a very short viewport.
        val fit = if (savedViewport != null) width.toFloat() / imageWidth
            else minOf(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
        val s = fit * zoom
        val w = imageWidth * s; val h = imageHeight * s
        editorPoint?.let { (x,y) ->
            offsetX = (0.5f - x) * w
            offsetY = (0.5f - y) * h
        }
        offsetX = offsetX.coerceIn(-maxOf(0f, (w - width) / 2), maxOf(0f, (w - width) / 2))
        offsetY = offsetY.coerceIn(-maxOf(0f, (h - height) / 2), maxOf(0f, (h - height) / 2))
        dst.set((width - w) / 2 + offsetX, (height - h) / 2 + offsetY, (width + w) / 2 + offsetX, (height + h) / 2 + offsetY)
        if (zoom > 1f) navigator.invalidate()
        video?.let {
            it.scaleX = w / width
            it.scaleY = h / height
            it.translationX = dst.left
            it.translationY = dst.top
        } ?: bmp?.let {
            c.drawBitmap(it, null, dst, paint)
            val callback = jpegDrawn
            jpegDrawn = null
            // Acknowledging a new frame can remove a stale-input notice from the
            // same ViewGroup. Never change its children during display-list traversal.
            if (callback != null) {
                val frameGeneration = generation
                Hub.main.post {
                    if (generation == frameGeneration && isAttachedToWindow) callback()
                }
            }
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        textLayer.draw(canvas,dst)
    }

    private fun norm(e: MotionEvent): Pair<Float, Float>? {
        if ((bmp == null && video == null) || dst.width() <= 0 || dst.height() <= 0) return null
        val x = (e.x - dst.left) / dst.width()
        val y = (e.y - dst.top) / dst.height()
        if (x < 0 || x > 1 || y < 0 || y > 1) return null
        return x to y
    }

    private val gd = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        // У каждого касания своя точка. Не ждём тайм-аут двойного нажатия и
        // не повторяем первый клик, если второй жест был отменён.
        override fun onSingleTapUp(e: MotionEvent): Boolean { norm(e)?.let { onTap?.invoke(it.first, it.second, 0) }; return true }
        override fun onLongPress(e: MotionEvent) { norm(e)?.let { onTap?.invoke(it.first, it.second, 1) } }
    }).apply { setOnDoubleTapListener(null) }

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val before = zoom
            setZoom(zoom * detector.scaleFactor)
            // Keep the content under the fingers in place while changing scale.
            val ratio = zoom / before
            offsetX = offsetX * ratio + (previousX - width/2f) * (1f - ratio)
            offsetY = offsetY * ratio + (previousY - height/2f) * (1f - ratio)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) multipleTouch = false
        if (e.pointerCount > 1) {
            editorPoint = null
            if (!multipleTouch) {
                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                gd.onTouchEvent(cancel)
                cancel.recycle()
            }
            multipleTouch = true
            val x = (e.getX(0) + e.getX(1)) / 2
            val y = (e.getY(0) + e.getY(1)) / 2
            if (e.actionMasked == MotionEvent.ACTION_MOVE) {
                offsetX += x - previousX
                offsetY += y - previousY
                invalidate()
            }
            previousX = x
            previousY = y
        } else if (!multipleTouch) gd.onTouchEvent(e)
        return true
    }
}

/** Вкладка «Экран»: трансляция экрана ПК с касаниями. */
class ScreenPage(act: MainActivity) : Page(act) {
    private val view = PcScreenView(act)
    private var target: PcConnection? = null
    private var receiver: RemoteScreenReceiver? = null
    private var videoRequested = false
    private var negotiated = false
    private var needsTextUpdate = false
    private val presented = java.util.ArrayDeque<Long>()
    private var tapId = 0L
    private var lastTap: Pair<Float,Float>? = null
    private var expires = 0L
    private var lastFrame = 0L
    private var startedAt = 0L
    private val watch = object : Runnable {
        override fun run() {
            if (!running) return
            val elapsed = android.os.SystemClock.elapsedRealtime() - maxOf(lastFrame, startedAt)
            if (elapsed >= 5500 && videoRequested && (negotiated || receiver?.usingVideo == true)) {
                retryJpeg()
                return
            }
            if (elapsed >= 12000) {
                stop()
                idleMessage("Нет изображения", "Проверьте монитор на ПК и нажмите «Старт», чтобы попробовать снова.")
            } else {
                if (elapsed >= 4500) {
                    hideKeyboard()
                    updateInput()
                }
                view.postDelayed(this,1000)
            }
        }
    }
    private fun fresh() = lastFrame != 0L && android.os.SystemClock.elapsedRealtime() - lastFrame < 4500
    private lateinit var typing: android.widget.LinearLayout
    private lateinit var manual: View
    private lateinit var dock: View
    private lateinit var dockKeyboard: View
    private lateinit var magnify: android.widget.ImageView
    private lateinit var dockMode: android.widget.ImageView
    private lateinit var idle: View
    private lateinit var introIcon: View
    private lateinit var idleTitle: TextView
    private lateinit var idleHint: TextView
    private lateinit var canvas: FrameLayout
    internal val noticeContainer: FrameLayout get() = canvas
    private val keyboard = ScreenKeyboard(act, ::canType, ::sendText, ::sendKey)
    private val modeNames = listOf("Просмотр","Касания","Тачпад")
    private val modeBar = Segmented(act,modeNames,::selectInput)
    private var modeDialog: android.app.AlertDialog? = null
    internal val padActive get() = Prefs.screenControl && Prefs.screenTouchpad
    private val pad = ScreenTouchpad(act) {
        target?.takeIf { it.isConnected && padActive && canType() && act.hasWindowFocus() &&
            typing.visibility != View.VISIBLE }
    }
    private val modeIndex get() = if (!Prefs.screenControl) 0 else if (padActive) 2 else 1

    internal fun cancelPointer() {
        pad.cancel()
        view.cancelTouches()
    }

    private fun selectInput(mode: Int) {
        if (!shown || mode !in modeNames.indices || Hub.state != Hub.State.ONLINE ||
            !Hub.can("screen") || !Hub.can("keyboard") || (running && target !== Hub.conn)) return
        if (mode == modeIndex) return
        cancelPointer()
        hideKeyboard()
        lastTap = null
        Prefs.screenControl = mode != 0
        if (mode != 0) Prefs.screenTouchpad = mode == 2
        updateInput()
        if (!running) showInstructions()
        else if (mode == 2) Hub.toast("Ведите пальцем для движения курсора. Удерживайте для перетаскивания.")
    }

    private fun chooseInput() {
        cancelPointer()
        modeDialog?.dismiss()
        val pc = target ?: return
        modeDialog = android.app.AlertDialog.Builder(act).setTitle("Управление экраном")
            .setSingleChoiceItems(arrayOf("Просмотр без кликов","Касания по изображению","Тачпад поверх экрана"),modeIndex) { dialog,index ->
                dialog.dismiss()
                if (running && target === pc) selectInput(index)
            }.setNegativeButton("Отмена",null).show()
    }

    private fun canType() = shown && running && fresh() && Hub.state == Hub.State.ONLINE &&
        target != null && Hub.conn === target && Prefs.screenControl && Hub.can("screen") && Hub.can("keyboard")

    private fun sendText(value: String) = canType() && target?.sendText(value) == true

    private fun sendKey(key: String) {
        if (canType()) Hub.send("key","k" to key,"m" to org.json.JSONArray())
    }

    private fun showKeyboard() {
        if (!canType()) {
            if (!Prefs.screenControl) openSettings() else Hub.toast("Проверьте разрешения экрана и клавиатуры на ПК")
            return
        }
        view.focusEditor(lastTap)
        typing.visibility = View.VISIBLE
        layoutMode()
        keyboard.show()
    }

    fun hideKeyboard(): Boolean {
        tapId = 0
        if (typing.visibility != View.VISIBLE) return false
        keyboard.dismiss()
        view.restoreViewport()
        typing.visibility = View.GONE
        layoutMode()
        return true
    }

    private fun tapped(x:Float, y:Float, button:Int) {
        hideKeyboard()
        if (padActive) return
        if (!shown || !running || Hub.conn !== target || Hub.state != Hub.State.ONLINE || !Hub.can("screen")) return
        if (!Prefs.screenControl) return act.pointerProblem("view")
        if (!Hub.can("keyboard")) return act.pointerProblem("permission")
        if (!fresh()) return act.pointerProblem("stale")
        if (button == 0) lastTap = x to y
        val request = JSONObject().put("t","screen.tap").put("x",x.toDouble()).put("y",y.toDouble()).put("btn",button)
        if (button == 0 && Prefs.screenAutoKeyboard && canType()) {
            tapId = android.os.SystemClock.elapsedRealtimeNanos()
            expires = android.os.SystemClock.elapsedRealtime() + 2500
            request.put("focusId",tapId)
        }
        target?.sendJson(request)
    }
    private val status = muted(act, "")
    private var running = false
    private var shown = false
    private var monitorRequested = false
    private var monitorDialog: android.app.AlertDialog? = null
    private lateinit var heading: View
    private lateinit var controls: View
    override val hasSettings = true
    private fun streamInfo(): String? {
        if (!running || target?.viaRelay != true) return null
        view.textLayer.size?.let { return "Вне дома · чёткий текст\n$it · передаются только изменения" }
        val size = view.imageSize ?: return "Вне дома · жду изображение"
        val codec = if (receiver?.usingVideo == true) "H.264" else "JPEG"
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsed = minOf(now-startedAt,3000L)
        val count = presented.count { now - it < elapsed }
        val fps = if (elapsed < 1000) 0 else Math.round(count*1000.0/elapsed).toInt()
        val unit = when {
            fps in 11..14 -> "кадров"
            fps % 10 == 1 -> "кадр"
            fps % 10 in 2..4 -> "кадра"
            else -> "кадров"
        }
        val rate = if (elapsed < 1000) "" else " · $fps $unit/с"
        val hint = when {
            view.textLayer.refining -> "\nПовышаю чёткость текста…"
            !negotiated && videoRequested -> "\nДля H.264 обновите PocketLink на ПК."
            needsTextUpdate && receiver?.usingVideo == true -> "\nДля чёткого текста обновите PocketLink на ПК до 1.14.28 или новее."
            else -> ""
        }
        return "Вне дома · $codec\n$size$rate$hint"
    }

    override fun openSettings() = FunctionSettings.screen(act, streamInfo()) { quality ->
        if (quality && running) { stop(); start() }
        else {
            if (!canType()) hideKeyboard()
            updateInput()
            if (!running) showInstructions()
        }
    }
    fun orientationChanged() {
        cancelPointer()
        layoutMode()
    }
    private fun layoutMode() {
        val full = shown && running && act.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val compact = full || typing.visibility == View.VISIBLE
        act.setScreenImmersive(compact, hideSystemBars = full)
        if (::heading.isInitialized) heading.visibility = if (compact || act.resources.configuration.screenHeightDp < 420) View.GONE else View.VISIBLE
        introIcon.visibility = if (act.resources.configuration.screenHeightDp < 460) View.GONE else View.VISIBLE
        if (::controls.isInitialized) controls.visibility = if (compact) View.GONE else View.VISIBLE
        (canvas.layoutParams as? android.widget.LinearLayout.LayoutParams)?.apply { val pad = if (compact) 0 else act.dp(12); setMargins(pad, 0, pad, pad); canvas.layoutParams = this }
        view.clipToOutline = !compact
        updateInput()
    }
    private lateinit var toggle: TextView

    private fun idleMessage(title: String, hint: String) {
        idleTitle.text = title
        idleHint.text = hint
        idle.visibility = View.VISIBLE
    }

    private fun showInstructions() {
        if (running) return
        when {
            Hub.state != Hub.State.ONLINE -> idleMessage("Нет связи с ПК", "Выберите компьютер в верхней панели.")
            !Hub.can("screen") -> idleMessage("Просмотр отключён", "Разрешите просмотр экрана для этого телефона в PocketLink на ПК.")
            !Prefs.screenControl -> idleMessage("Только просмотр", "Нажмите «Старт». Двумя пальцами можно увеличить и переместить изображение.")
            !Hub.can("keyboard") -> idleMessage("Только просмотр", "Нажмите «Старт» для просмотра. Для управления разрешите мышь и клавиатуру на ПК.")
            padActive -> idleMessage("Тачпад поверх экрана", "Ведите пальцем, чтобы двигать курсор. Коснитесь для клика или удерживайте для перетаскивания. Два пальца — прокрутка или правый клик.")
            else -> idleMessage("Нажмите «Старт»", "Касание — левый клик, удержание — правый. Двумя пальцами можно менять масштаб.")
        }
    }

    private fun updateInput() {
        val full = act.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val allowed = shown && Hub.state == Hub.State.ONLINE && Hub.can("screen") && Hub.can("keyboard")
        val input = canType() && typing.visibility != View.VISIBLE
        modeBar.select(modeIndex)
        modeBar.view.visibility = if (allowed && !(full && running) && typing.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        pad.display(input && padActive,!full)
        manual.visibility = if (input && !full) View.VISIBLE else View.GONE
        dockKeyboard.visibility = if (input && full) View.VISIBLE else View.GONE
        dockMode.setImageResource(when (modeIndex) { 2 -> R.drawable.ic_touchpad; 1 -> R.drawable.ic_pointer; else -> R.drawable.ic_display })
        dockMode.contentDescription = "Режим управления · ${modeNames[modeIndex]}"
        dockMode.visibility = if (allowed && full) View.VISIBLE else View.GONE
        dock.visibility = if (running && fresh() && typing.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        val label = when {
            !running || lastFrame == 0L -> ""
            !fresh() -> "Нет кадров"
            !Prefs.screenControl || !Hub.can("keyboard") -> "Просмотр"
            else -> ""
        }
        if (status.text != label) status.text = label
        status.visibility = if (label.isBlank()) View.GONE else View.VISIBLE
    }

    /** In landscape the picture fills the display. Let users uncover any corner. */
    @SuppressLint("ClickableViewAccessibility")
    private fun floatingControls(): View {
        val group = hbox(act)
        dockKeyboard = iconBtn(act, R.drawable.ic_keyboard, 48, T.text, T.panel2) { showKeyboard() }.apply {
            contentDescription = "Показать клавиатуру ПК"
        }
        dockMode = iconBtn(act,R.drawable.ic_touchpad,48,T.accent,T.panel2) { chooseInput() }
        group.addView(dockKeyboard,lp(act.dp(48),act.dp(48),r=5,ctx=act))
        group.addView(dockMode,lp(act.dp(48),act.dp(48),r=5,ctx=act))
        group.addView(view.navigator,lp(act.dp(88),act.dp(48),r=5,ctx=act))
        magnify = iconBtn(act,R.drawable.ic_screen_zoom_in,48,T.accent,T.panel2) {
            cancelPointer()
            view.toggleReading(lastTap)
        }
        view.onZoom = { enlarged ->
            magnify.setImageResource(if (enlarged) R.drawable.ic_screen_zoom_fit else R.drawable.ic_screen_zoom_in)
            magnify.contentDescription = if (enlarged) "Весь экран" else "Увеличить текст"
        }
        view.onZoom(false)
        group.addView(magnify)
        group.visibility = View.GONE
        val slop = android.view.ViewConfiguration.get(act).scaledTouchSlop
        var startX = 0f
        var startY = 0f
        var originX = 0f
        var originY = 0f
        var moved = false
        val handler = View.OnTouchListener { key, e ->
            val v = group
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    moved = false
                    startX = e.rawX; startY = e.rawY
                    originX = v.x; originY = v.y
                    key.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - startX; val dy = e.rawY - startY
                    if (kotlin.math.hypot(dx, dy) > slop) moved = true
                    if (moved) {
                        key.isPressed = false
                        v.x = (originX + dx).coerceIn(0f, (canvas.width - v.width).coerceAtLeast(0).toFloat())
                        v.y = (originY + dy).coerceIn(0f, (canvas.height - v.height).coerceAtLeast(0).toFloat())
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    key.isPressed = false
                    if (e.actionMasked == MotionEvent.ACTION_UP && !moved) key.performClick()
                    else {
                        val x = if (v.x + v.width/2 < canvas.width/2) Gravity.START else Gravity.END
                        val y = if (v.y + v.height/2 < canvas.height/2) Gravity.TOP else Gravity.BOTTOM
                        v.translationX = 0f; v.translationY = 0f
                        val lp = v.layoutParams as FrameLayout.LayoutParams
                        lp.gravity = x or y
                        v.layoutParams = lp
                    }
                }
            }
            true
        }
        dockKeyboard.setOnTouchListener(handler)
        dockMode.setOnTouchListener(handler)
        magnify.setOnTouchListener(handler)
        return group
    }

    override val root: View = android.widget.LinearLayout(act).also { r ->
        r.orientation = android.widget.LinearLayout.VERTICAL
        heading = pageHeading(act, "Экран ПК")
        r.addView(heading, lp(l = 12, r = 12, ctx = act))
        val bar = hbox(act).apply { setPadding(act.dp(12),0,act.dp(12),act.dp(10)) }
        toggle = btn(act, "Старт", 1) { if (running) stop() else start() }
        val monitor = btn(act, "Монитор") {
            when {
                Hub.state != Hub.State.ONLINE -> act.pointerProblem("offline")
                !Hub.can("screen") -> Hub.toast("Разрешите просмотр экрана на ПК")
                else -> { monitorRequested = true; Hub.send("screen.monitors") }
            }
        }
        for (button in listOf(toggle, monitor)) button.setPadding(act.dp(10),act.dp(6),act.dp(10),act.dp(6))
        bar.addView(toggle, lp(0, weight = 1f, r = 8, ctx = act))
        bar.addView(monitor, lp(0, weight = 1.25f, ctx = act))
        manual = iconBtn(act, R.drawable.ic_keyboard, 48, T.accent, T.accentSoft) { showKeyboard() }.apply {
            contentDescription = "Показать клавиатуру ПК"
            visibility = View.GONE
        }
        bar.addView(manual, lp(act.dp(48), act.dp(48), l = 8, ctx = act))
        controls = bar
        r.addView(bar)
        r.addView(modeBar.view,lp(l=12,r=12,b=10,ctx=act))
        view.background = roundBg(T.panel, 20, act, T.line, 1)
        view.clipToOutline = true
        canvas = FrameLayout(act)
        canvas.addView(view)
        canvas.addView(pad.surface,FrameLayout.LayoutParams(-1,-1))
        val intro = vbox(act, 18).apply {
            gravity = Gravity.CENTER
            val icon = dashboardIcon(act, R.drawable.ic_display)
            introIcon = icon
            icon.background = roundBg(T.accentSoft, 18, act)
            val inset = act.dp(13)
            icon.setPadding(inset, inset, inset, inset)
            addView(icon, lp(act.dp(58), act.dp(58), b = 14, ctx = act))
            idleTitle = tv(act, "", 18f, T.text, true).apply { gravity = Gravity.CENTER }
            idleHint = muted(act, "", 14f).apply { gravity = Gravity.CENTER; maxWidth = act.dp(325) }
            addView(idleTitle)
            addView(idleHint, lp(-2, t = 6, ctx = act))
        }
        idle = ScrollView(act).apply { isFillViewport = true; addView(intro) }
        canvas.addView(idle,FrameLayout.LayoutParams(-1,-1))
        status.apply {
            visibility = View.GONE
            setTextColor(T.text)
            background = roundBg(T.panel2, 14, act)
            setPadding(act.dp(12),act.dp(5),act.dp(12),act.dp(5))
        }
        canvas.addView(status, FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = act.dp(8)
        })
        dock = floatingControls()
        canvas.addView(dock,FrameLayout.LayoutParams(-2,act.dp(48),Gravity.END or Gravity.BOTTOM).apply {
            val margin = act.dp(8)
            setMargins(margin,margin,margin,margin)
        })
        r.addView(canvas,lp(h=0,weight=1f))
        r.addView(pad.buttons,lp(l=12,r=12,b=10,ctx=act))
        typing = hbox(act,4).apply {
            visibility = View.GONE
            addView(keyboard, lp(0,weight=1f,l=6,ctx=act))
            for ((label,key) in listOf("Esc" to "esc","Tab" to "tab","←" to "left","→" to "right","↵" to "enter")) {
                addView(btn(act,label) { sendKey(key) }.apply {
                    minWidth=0; minHeight=act.dp(44); setPadding(0,0,0,0); textSize=13f
                    contentDescription=key
                },lp(act.dp(40),act.dp(44),r=3,ctx=act))
            }
            addView(iconBtn(act,R.drawable.ic_keyboard,44,T.accent,T.panel2) { hideKeyboard() }.apply { contentDescription="Скрыть клавиатуру" })
        }
        r.addView(typing)
        view.onTap = ::tapped
        view.onTextReady = { receivedAt ->
            val restore = !fresh()
            lastFrame = receivedAt
            if (restore) {
                idle.visibility = View.GONE
                updateInput()
                act.pointerRecovered("stale")
            }
        }
        view.onFrameReady = { receivedAt ->
            val restore = lastFrame == 0L || !fresh()
            lastFrame = receivedAt
            if (target?.viaRelay == true) {
                val now = android.os.SystemClock.elapsedRealtime()
                while (presented.isNotEmpty() && (now-presented.first >= 3000 || presented.size >= 120)) presented.removeFirst()
                presented.addLast(now)
            }
            if (restore) {
                idle.visibility = View.GONE
                updateInput()
                if (fresh()) act.pointerRecovered("stale")
            }
        }
    }

    private fun retryJpeg() {
        if (!running || !shown || !videoRequested || target !== Hub.conn) return
        stop()
        start(allowVideo = false)
    }

    private fun start(allowVideo: Boolean = true) {
        if (Hub.state != Hub.State.ONLINE) { Hub.toast("Нет связи с ПК"); return }
        if (!Hub.can("screen")) { Hub.toast("Просмотр экрана запрещён на ПК"); return }
        lastTap = null
        target = Hub.conn ?: return
        running = true
        toggle.text = "Стоп"
        lastFrame = 0
        startedAt = android.os.SystemClock.elapsedRealtime()
        idleMessage("Подключаюсь к экрану…", "Жду первый кадр с компьютера.")
        view.clear()
        val remote = target?.viaRelay == true
        val net = InternetPolicy.current
        val request = JSONObject().put("t","screen.start").put("mon",Prefs.screenMonitor)
            .put("w",if (remote) minOf(net.width,Prefs.screenWidth) else Prefs.screenWidth)
            .put("q",if (remote) minOf(net.quality,Prefs.screenQuality) else Prefs.screenQuality)
            .put("fps",if (remote) minOf(net.fps,Prefs.screenFps) else Prefs.screenFps)
        if (remote) {
            val id = android.os.SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L)
            val connection = target ?: return
            videoRequested = allowVideo && view.isHardwareAccelerated
            val videoFps = minOf(net.videoFps, Prefs.screenFps)
            // The traffic limit still applies while refining a stationary frame.
            val textWidth = when {
                !videoRequested || Prefs.screenWidth < 1920 || Prefs.screenFps > 15 -> 0
                net.screenKiB < 640 -> 1920
                else -> 2560
            }
            needsTextUpdate = textWidth > 0
            if (textWidth > 0) request.put("textWidth",textWidth)
            receiver = RemoteScreenReceiver(id, videoFps, textWidth, view, { message ->
                if (running && target === connection && Hub.conn === connection) connection.sendJson(message)
            }, ::retryJpeg)
            request.put("budgetKiB",net.screenKiB).put("streamId",id).put("avc",videoRequested)
            if (videoRequested) request.put("avcFps",videoFps).put("avcWidth",request.getInt("w"))
            // Older Windows builds only read w/q/fps. Respect the smoothness preset there too.
            if (Prefs.screenFps >= 24) {
                request.put("w",minOf(request.getInt("w"),960)).put("q",minOf(request.getInt("q"),55))
            }
            if (!allowVideo) idleMessage("Переключаю формат…", "Пробую совместимый режим JPEG.")
        }
        target?.sendJson(request)
        view.postDelayed(watch,1000)
        view.invalidate()
        layoutMode()
    }

    private fun stop() {
        view.removeCallbacks(watch)
        cancelPointer()
        modeDialog?.dismiss()
        modeDialog = null
        receiver?.close()
        receiver = null
        videoRequested = false
        negotiated = false
        needsTextUpdate = false
        presented.clear()
        act.pointerRecovered("stale")
        hideKeyboard()
        if (running && target === Hub.conn) Hub.send("screen.stop")
        target = null
        running = false
        toggle.text = "Старт"
        lastFrame = 0
        view.clear()
        showInstructions()
        layoutMode()
    }

    override fun onShow() {
        shown = true
        layoutMode()
        showInstructions()
    }
    override fun onHide() { shown = false; monitorRequested = false; monitorDialog?.dismiss(); monitorDialog = null; if (running) stop(); act.setScreenImmersive(false) }

    override fun onHub(ev: String, data: Any?) {
        when (ev) {
            "json" -> {
                val message = data as? JSONObject ?: return
                if (message.optString("t") == "screen.info" && running && target === Hub.conn &&
                    (!message.has("streamId") || message.optLong("streamId") == (receiver?.id ?: 0L))) {
                    view.sourceWidth = message.optInt("w").coerceIn(0,8192)
                }
                if (message.optString("t") == "screen.info" && running && receiver != null) {
                    if (message.optLong("streamId") == receiver?.id) {
                        negotiated = true
                        if (message.optInt("textWidth") > 0) needsTextUpdate = false
                        receiver?.receivedInfo(legacy = false)
                    } else if (!negotiated && !message.has("streamId")) receiver?.receivedInfo(legacy = true)
                }
                if (message.optString("t") == "screen.editor" && tapId > 0 && message.optLong("focusId") == tapId) {
                    tapId = 0
                    if (Prefs.screenAutoKeyboard && canType() && act.hasWindowFocus() &&
                        android.os.SystemClock.elapsedRealtime() <= expires) showKeyboard()
                }
                if (message.optString("t") == "screen.monitors" && shown && monitorRequested) {
                    monitorRequested = false
                    val list = message.optJSONArray("list") ?: return
                    val labels = Array(list.length()) { i -> list.getJSONObject(i).optString("name") }
                    monitorDialog?.dismiss()
                    monitorDialog = android.app.AlertDialog.Builder(act).setTitle("Экран ПК").setItems(labels) { _, i ->
                        Prefs.screenMonitor = list.getJSONObject(i).optInt("id")
                        if (running) { stop(); start() }
                    }.show()
                }
            }
            "screen.video" -> if (running && target === Hub.conn && data is ByteArray) receiver?.accept(data)
            "screen" -> if (running && !negotiated && target === Hub.conn && data is ByteArray) {
                receiver?.legacyFrame(data.size)
                view.push(data)
            }
            "state" -> {
                if (running && (Hub.state != Hub.State.ONLINE || target !== Hub.conn)) stop()
                if (!running) { showInstructions(); updateInput() }
            }
            "config" -> {
                if (!running) { showInstructions(); updateInput() }
                else if (!Hub.can("screen")) stop()
                else {
                    if (!canType()) { cancelPointer(); modeDialog?.dismiss(); hideKeyboard() }
                    updateInput()
                }
            }
            "status" -> if (running && !canType()) { pad.cancel(); hideKeyboard() }
        }
    }
}
