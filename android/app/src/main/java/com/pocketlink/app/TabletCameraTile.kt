package com.pocketlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** A child of the stage, never a system overlay. All tile gestures stay on Android. */
@SuppressLint("ClickableViewAccessibility")
internal class TabletCameraTile(
    context: Context, private val prefs: SharedPreferences, hide: () -> Unit
) : FrameLayout(context) {
    private val video = CameraPreview(context, shareWithDisplay = true)
    private var large = false
    private var xFraction = prefs.getFloat("previewX", 1f).coerceIn(0f,1f)
    private var yFraction = prefs.getFloat("previewY", 1f).coerceIn(0f,1f)
    private val margin = context.dp(12)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var originX = 0
    private var originY = 0
    private var moving = false

    init {
        visibility = GONE
        background = roundBg(0xff171822.toInt(),16,context)
        clipToOutline = true
        foreground = roundBg(Color.TRANSPARENT,16,context,0x66ffffff,1)
        addView(video, LayoutParams(-1,-1))
        val minimize = iconBtn(context,R.drawable.ic_preview_hide,40,Color.WHITE,0xbd20212a.toInt(),hide)
        minimize.contentDescription = "Скрыть своё видео"
        minimize.tooltipText = "Скрыть окно и продолжить передачу"
        val dim = context.dp(40)
        addView(minimize, LayoutParams(dim,dim,Gravity.TOP or Gravity.END).apply {
            topMargin=context.dp(4)
            marginEnd=context.dp(4)
        })
        contentDescription = "Увеличить своё видео"
        tooltipText = "Перетащите окно или нажмите, чтобы изменить размер"
        setOnClickListener {
            large = !large
            contentDescription = if (large) "Уменьшить своё видео" else "Увеличить своё видео"
            requestLayout()
        }
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    originX = left
                    originY = top
                    moving = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx)>slop || abs(dy)>slop) moving = true
                    if (moving) {
                        val stage = parent as View
                        xFraction = ((originX+dx-margin) / (stage.width-width-2*margin).coerceAtLeast(1)).coerceIn(0f,1f)
                        yFraction = ((originY+dy-margin) / (stage.height-height-2*margin).coerceAtLeast(1)).coerceIn(0f,1f)
                        requestLayout()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moving) {
                        moving = false
                        prefs.edit().putFloat("previewX",xFraction).putFloat("previewY",yFraction).apply()
                        requestLayout()
                    } else performClick()
                }
                MotionEvent.ACTION_CANCEL -> moving = false
            }
            true
        }
        setOnGenericMotionListener { _, _ -> true }
    }

    fun showVideo(show: Boolean) {
        visibility = if (show) VISIBLE else GONE
        if (show) video.refresh() else video.release()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val maxSide = context.dp(if (large) 392 else 224)
        val minSide = context.dp(if (large) 226 else 144)
        val longSide = ((if (large) .53f else .30f) * maxOf(w,h)).roundToInt().coerceIn(minSide,maxSide)
        val ratio = video.aspect
        val maxW = min(longSide,(w-2*margin).coerceAtLeast(1))
        val maxH = min(longSide,(h-2*margin).coerceAtLeast(1))
        val tileW = min(maxW, (maxH*ratio).roundToInt()).coerceAtLeast(1)
        val tileH = min(maxH, (tileW/ratio).roundToInt()).coerceAtLeast(1)
        super.onMeasure(MeasureSpec.makeMeasureSpec(tileW,MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(tileH,MeasureSpec.EXACTLY))
    }

    fun place(w: Int, h: Int, panel: View?) {
        val freeX = (w-measuredWidth-2*margin).coerceAtLeast(0)
        val freeY = (h-measuredHeight-2*margin).coerceAtLeast(0)
        var x = margin + (xFraction*freeX).roundToInt()
        var y = margin + (yFraction*freeY).roundToInt()
        // Reserve room for the real stop control, even on rotation or keyboard dismissal.
        if (panel != null && !moving) {
            val rect = Rect(panel.left-margin,panel.top-margin,panel.right+margin,panel.bottom+margin)
            if (rect.intersects(x,y,x+measuredWidth,y+measuredHeight)) {
                val fitsAbove = rect.top-measuredHeight >= margin
                val fitsBelow = rect.bottom <= freeY+margin
                when {
                    fitsAbove && (!fitsBelow || y+measuredHeight/2 < rect.centerY()) -> y=rect.top-measuredHeight
                    fitsBelow -> y=rect.bottom
                    rect.left-measuredWidth >= margin -> x=rect.left-measuredWidth
                    rect.right <= freeX+margin -> x=rect.right
                }
            }
        }
        layout(x,y,x+measuredWidth,y+measuredHeight)
    }
}
