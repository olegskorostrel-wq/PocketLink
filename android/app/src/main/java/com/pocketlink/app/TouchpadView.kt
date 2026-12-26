package com.pocketlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * Тачпад. Плавность держится на трёх вещах:
 *  1) обрабатываем все исторические точки MotionEvent, а не только последнюю (touch-события приходят пачками);
 *  2) ускорение зависит от сглаженной скорости пальца, а не от одного кадра;
 *  3) дробные остатки движения копятся и не теряются (нет «ступенек» на медленном ведении).
 *
 * Жесты: тап = ЛКМ, тап двумя пальцами = ПКМ, два пальца = прокрутка,
 * тап и сразу прижать палец или удержать два пальца = перетаскивание.
 * Удержание одного пальца у края продолжает движение, в том числе при перетаскивании.
 */
class TouchpadView(context: Context, private val overScreen: Boolean = false) : View(context) {

    interface Callbacks {
        fun beginGesture(): Boolean = true
        fun canContinueMotion(): Boolean = true
        fun onMove(dx: Int, dy: Int)
        fun onScroll(dx: Int, dy: Int)
        fun onButton(button: Int, down: Boolean)
    }

    var callbacks: Callbacks? = null

    /** Общая чувствительность, 1.0 = по умолчанию. */
    var sensitivity = 1.0f

    private val density = resources.displayMetrics.density
    private val slop = 6f * density
    private val dragWindowMs = 260L

    private var tracking = false
    private var lastX = 0f
    private var lastY = 0f
    private var lastT = 0L
    private var speed = 0f // сглаженная скорость, dp/мс

    private var accX = 0f
    private var accY = 0f
    private var accScrollX = 0f
    private var accScrollY = 0f

    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var maxPointers = 0
    private var scrolled = false
    private var scrollDist = 0f
    private var cursorLocked = false // после подъёма одного из двух пальцев курсор не дёргаем

    private var lastTapUpT = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var dragCandidate = false
    private var dragging = false
    private var twoFingerDrag = false
    private val oneFingerHold = Runnable {
        if (tracking && maxPointers == 1 && !moved && !dragging && !atEdge) {
            dragging = true
            moved = true
            callbacks?.onButton(0, true)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
    }
    private val holdToDrag = Runnable {
        if (tracking && !moved && !scrolled && !dragging && maxPointers == 2) {
            dragging = true
            twoFingerDrag = true
            moved = true
            callbacks?.onButton(0, true)
            invalidate()
        }
    }

    // У границы ждём без опроса. Кадры нужны только пока палец продолжает жест.
    private var edgeX = 0
    private var edgeY = 0
    private var edgeStart = 0L
    private var edgeLast = 0L
    private var edgeEnabled = false
    private val atEdge get() = edgeX != 0 || edgeY != 0

    private val edgeFrame = object : Runnable {
        override fun run() {
            if (!tracking || !atEdge || maxPointers != 1 || cursorLocked) return
            if (!isShown || !hasWindowFocus() || callbacks?.canContinueMotion() != true) {
                cancelGesture()
                return
            }
            val now = SystemClock.uptimeMillis()
            if (edgeStart == 0L) {
                edgeStart = now
                edgeLast = now
                moved = true // после автодвижения отпускание не создаёт ЛКМ
                removeCallbacks(oneFingerHold)
                invalidate()
            } else if (now - edgeLast >= 12L) {
                // На 60 и 120 Гц скорость одинакова. После задержки кадра не догоняем рывком.
                val dt = (now - edgeLast).coerceAtMost(40L)
                edgeLast = now
                val ramp = ((now - edgeStart) / 900f).coerceAtMost(1f)
                val velocity = 180f + 720f * ramp * ramp * (3f - 2f * ramp)
                val distance = velocity * sensitivity * dt / 1000f
                val step = if (edgeX != 0 && edgeY != 0) distance * 0.70710677f else distance
                sendMotion(edgeX * step, edgeY * step)
            }
            if (tracking && atEdge) postOnAnimation(this)
        }
    }

    private fun edgeSide(position: Float, size: Int, previous: Int): Int {
        // Небольшой запас на дрожание у внутренней границы полосы.
        val band = min(22f * density, size * 0.12f)
        val exit = band + min(3f * density, band * 0.25f)
        return when {
            position < (if (previous < 0) exit else band) -> -1
            position > size - (if (previous > 0) exit else band) -> 1
            else -> 0
        }
    }

    private fun updateEdge(x: Float, y: Float) {
        if (!edgeEnabled || maxPointers != 1 || cursorLocked) return
        val inside = x in 0f..width.toFloat() && y in 0f..height.toFloat()
        val dx = if (inside) edgeSide(x, width, edgeX) else 0
        val dy = if (inside) edgeSide(y, height, edgeY) else 0
        if (dx == edgeX && dy == edgeY) return
        // Поворот вдоль той же стороны через угол не требует нового удержания.
        val continuous = (dx != 0 && dx == edgeX) || (dy != 0 && dy == edgeY)
        if (!continuous) stopEdge()
        edgeX = dx
        edgeY = dy
        if (!continuous && atEdge) postDelayed(edgeFrame, EDGE_DELAY_MS)
        invalidate()
    }

    private fun stopEdge() {
        if (!atEdge) return
        removeCallbacks(edgeFrame)
        edgeX = 0
        edgeY = 0
        edgeStart = 0L
        invalidate()
    }

    private val edgeMark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f * density
    }

    private fun drawEdge(canvas: Canvas) {
        edgeMark.color = T.accent
        edgeMark.alpha = if (edgeStart == 0L) 105 else 255
        val inset = 6f * density
        if (edgeX != 0) {
            val x = if (edgeX < 0) inset else width - inset
            val h = min(28f * density, height * .21f)
            canvas.drawLine(x, height / 2f - h, x, height / 2f + h, edgeMark)
        }
        if (edgeY != 0) {
            val y = if (edgeY < 0) inset else height - inset
            val w = min(28f * density, width * .21f)
            canvas.drawLine(width / 2f - w, y, width / 2f + w, y, edgeMark)
        }
    }

    private val surface = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * density }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * density
        textAlign = Paint.Align.CENTER
    }
    private val rect = android.graphics.RectF()

    private val grid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pointer = context.getDrawable(R.drawable.ic_touchpad)?.mutate()
    private val arrow = context.getDrawable(R.drawable.ic_arrow_back)?.mutate()

    private fun drawPadIcon(canvas: Canvas, cy: Float, size: Float) {
        val gliding = edgeStart != 0L
        val icon = (if (gliding) arrow else pointer) ?: return
        val cx = width / 2f
        icon.setTint(T.accent)
        icon.setBounds((cx-size).toInt(), (cy-size).toInt(), (cx+size).toInt(), (cy+size).toInt())
        if (!gliding) {
            icon.draw(canvas)
            return
        }
        // Исходная стрелка смотрит влево. Палец может закрывать отметки на краях.
        val angle = Math.toDegrees(kotlin.math.atan2(edgeY.toDouble(), edgeX.toDouble())).toFloat()
        val saved = canvas.save()
        canvas.rotate(angle + 180f, cx, cy)
        icon.draw(canvas)
        canvas.restoreToCount(saved)
    }

    override fun onDraw(canvas: Canvas) {
        if (overScreen) {
            if (atEdge) drawEdge(canvas)
            if (dragging) {
                border.color = T.accent
                val d = border.strokeWidth / 2f
                canvas.drawRect(d, d, width - d, height - d, border)
            }
            return
        }
        surface.color = T.panel
        border.color = if (tracking) T.accent else T.line
        val radius = 22f * density
        val inset = border.strokeWidth / 2f
        rect.set(inset, inset, width - inset, height - inset)
        canvas.drawRoundRect(rect, radius, radius, surface)
        canvas.drawRoundRect(rect, radius, radius, border)

        grid.color = T.line
        grid.alpha = 130
        val step = 22f * density
        var x = step
        while (x < width) { var y = step; while (y < height) { canvas.drawCircle(x, y, density, grid); y += step }; x += step }
        if (atEdge) drawEdge(canvas)
        if (height < 96 * density || width < 150 * density) {
            drawPadIcon(canvas, height / 2f, minOf(16f * density, height / 2f, width / 2f))
            return
        }
        val gliding = edgeStart != 0L
        val explainEdge = !dragging && !gliding && height >= 172*density && Prefs.edgeMotion
        val cy = height / 2f - if (explainEdge) 12f * density else 0f
        drawPadIcon(canvas, cy - 30f * density, 16f * density)
        hint.color = if (dragging || gliding) T.accent else T.text
        hint.typeface = UI_MEDIUM
        val title = when {
            dragging -> "Перетаскивание"
            gliding -> "Курсор движется"
            else -> "Сенсорная панель"
        }
        canvas.drawText(title, width / 2f, cy + 16 * density, hint)
        hint.color = T.muted
        hint.typeface = android.graphics.Typeface.DEFAULT
        val tap = when {
            gliding -> "Для остановки отведите палец от края"
            dragging -> "Отпустите палец для завершения"
            else -> "Касание — ЛКМ · два пальца — ПКМ"
        }
        val hold = if (explainEdge) "Удержание в центре — перетаскивание" else "Удержание — перетаскивание"
        if (hint.measureText(tap) <= width - 16*density) canvas.drawText(tap,width/2f,cy+36*density,hint)
        if (!dragging && !gliding && height >= 130*density && hint.measureText(hold) <= width-16*density)
            canvas.drawText(hold,width/2f,cy+54*density,hint)
        if (explainEdge) {
            val edgeHint = "Удержание у края — движение курсора"
            if (hint.measureText(edgeHint) <= width-16*density)
                canvas.drawText(edgeHint, width/2f, cy+72*density, hint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!tracking && e.actionMasked != MotionEvent.ACTION_DOWN) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (tracking) cancelGesture()
                if (callbacks?.beginGesture() == false) { lastTapUpT = 0; return true }
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x; downY = e.y
                moved = false; scrolled = false; cursorLocked = false; scrollDist = 0f
                removeCallbacks(oneFingerHold)
                postDelayed(oneFingerHold, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                maxPointers = 1
                resetTracking(e.x, e.y, e.eventTime)
                // A second DOWN can still become a two-finger scroll, a right click or CANCEL.
                // Press only after the finger moves far enough to actually start dragging.
                dragCandidate = lastTapUpT > 0 && e.eventTime - lastTapUpT in 0 until dragWindowMs &&
                    hypot(e.x - lastTapX, e.y - lastTapY) < slop * 4
                lastTapUpT = 0
                edgeEnabled = Prefs.edgeMotion
                // Повторное касание после тапа оставляет приоритет захвату.
                if (!dragCandidate) updateEdge(e.x, e.y)
                invalidate()
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                stopEdge()
                dragCandidate = false
                removeCallbacks(oneFingerHold)
                maxPointers = maxOf(maxPointers, e.pointerCount)
                if (e.pointerCount == 2) {
                    // перешли в режим прокрутки: точка отсчёта — центр двух пальцев
                    resetTracking(centerX(e), centerY(e), e.eventTime)
                    accScrollX = 0f; accScrollY = 0f
                    if (!dragging && !moved) postDelayed(holdToDrag, 380L)
                } else {
                    cancelGesture()
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount == 1 && !cursorLocked) {
                    for (i in 0 until e.historySize) {
                        moveSample(e.getHistoricalX(i), e.getHistoricalY(i), e.getHistoricalEventTime(i))
                    }
                    moveSample(e.x, e.y, e.eventTime)
                } else if (e.pointerCount == 2) {
                    if (twoFingerDrag) moveSample(centerX(e), centerY(e), e.eventTime)
                    else if (!cursorLocked) scrollSample(centerX(e), centerY(e), e.eventTime)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                removeCallbacks(holdToDrag)
                if (twoFingerDrag) stopDrag()
                if (e.pointerCount == 2) cursorLocked = true // остался один палец, пока не отпустит, курсор стоит
            }

            MotionEvent.ACTION_UP -> {
                stopEdge()
                removeCallbacks(oneFingerHold)
                removeCallbacks(holdToDrag)
                if (dragging) {
                    stopDrag()
                } else if (!moved && !scrolled) {
                    // Долгое нажатие само переводит жест в dragging. Второй, более
                    // короткий таймер оставлял «мёртвый» интервал перед удержанием.
                    if (maxPointers == 1 && hypot(e.x - downX, e.y - downY) < slop) {
                        callbacks?.onButton(0, true)
                        callbacks?.onButton(0, false)
                        lastTapUpT = e.eventTime
                        lastTapX = e.x; lastTapY = e.y
                    } else if (maxPointers == 2) {
                        callbacks?.onButton(1, true)
                        callbacks?.onButton(1, false)
                    }
                }
                tracking = false
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> cancelGesture()
        }
        return true
    }

    internal fun cancelGesture() {
        stopEdge()
        removeCallbacks(oneFingerHold)
        removeCallbacks(holdToDrag)
        stopDrag()
        tracking = false
        dragCandidate = false
        lastTapUpT = 0
        accX = 0f; accY = 0f
        invalidate()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (tracking && !hasWindowFocus) cancelGesture()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (tracking && !isVisible) cancelGesture()
    }

    override fun onDetachedFromWindow() {
        cancelGesture()
        super.onDetachedFromWindow()
    }

    private fun stopDrag() {
        if (dragging) callbacks?.onButton(0, false)
        dragging = false
        twoFingerDrag = false
        invalidate()
    }

    private fun centerX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2f
    private fun centerY(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2f

    private fun resetTracking(x: Float, y: Float, t: Long) {
        tracking = true
        lastX = x; lastY = y; lastT = t
        speed = 0f
    }

    private fun moveSample(x: Float, y: Float, t: Long) {
        if (!tracking) return
        if (!moved) {
            // небольшая «мёртвая зона», чтобы дрожание пальца при тапе не сдвигало курсор
            if (hypot(x - downX, y - downY) < slop && !dragging) {
                if (atEdge) updateEdge(x, y)
                return
            }
            moved = true
            removeCallbacks(oneFingerHold)
            if (dragCandidate && !dragging) {
                dragging = true
                callbacks?.onButton(0, true)
                invalidate()
            } else {
                lastX = x; lastY = y; lastT = t
                updateEdge(x, y)
                return
            }
        }
        updateEdge(x, y)
        val dtMs = (t - lastT).coerceAtLeast(1L)
        val dxDp = (x - lastX) / density
        val dyDp = (y - lastY) / density
        lastX = x; lastY = y; lastT = t

        val inst = hypot(dxDp, dyDp) / dtMs
        // сглаживание привязано ко времени, а не к числу точек: на 60 и 120 Гц ощущается одинаково
        val k = (dtMs / 40f).coerceIn(0.05f, 1f)
        speed += (inst - speed) * k
        val gain = gain(speed) * sensitivity * BASE_SCALE

        sendMotion(dxDp * gain, dyDp * gain)
    }

    private fun sendMotion(dx: Float, dy: Float) {
        accX += dx
        accY += dy
        val sx = accX.toInt()
        val sy = accY.toInt()
        if (sx != 0 || sy != 0) {
            accX -= sx; accY -= sy
            callbacks?.onMove(sx, sy)
        }
    }

    private fun scrollSample(x: Float, y: Float, t: Long) {
        if (!tracking) return
        val dxDp = (x - lastX) / density
        val dyDp = (y - lastY) / density
        lastX = x; lastY = y; lastT = t
        scrollDist += hypot(dxDp, dyDp)
        if (scrollDist > 4f) {
            scrolled = true
            removeCallbacks(holdToDrag)
        }
        if (!scrolled) return
        // как на телефоне: палец вниз = содержимое едет вниз (колесо «от себя»)
        accScrollY += dyDp * SCROLL_PER_DP
        accScrollX -= dxDp * SCROLL_PER_DP
        val sy = accScrollY.toInt()
        val sx = accScrollX.toInt()
        if (sx != 0 || sy != 0) {
            accScrollX -= sx; accScrollY -= sy
            callbacks?.onScroll(sx, sy)
        }
    }

    /** Кривая ускорения: на медленном ведении почти 1:1 (точность), на быстром до ~3.5x. */
    private fun gain(v: Float): Float {
        val x = min(v / 2.2f, 1f)
        val smooth = x * x * (3f - 2f * x)
        return 0.9f + 2.6f * smooth
    }

    private companion object {
        const val EDGE_DELAY_MS = 400L
        const val BASE_SCALE = 1.7f      // пикселей ПК на dp пальца при gain = 1
        const val SCROLL_PER_DP = 6.0f   // единиц колеса (120 = щелчок) на dp, 20 dp пальца = один щелчок
    }
}
