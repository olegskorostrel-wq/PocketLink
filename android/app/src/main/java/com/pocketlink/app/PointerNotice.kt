package com.pocketlink.app

import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout

/** Вне раскладки пульта: отказ не должен сдвигать тачпад или менять масштаб экрана. */
internal class PointerNotice(private val act: MainActivity) {
    private var banner: View? = null
    private var current = ""
    private val dismiss = Runnable { clear() }

    fun clear(only: String? = null) {
        if (only != null && current != only) return
        banner?.let {
            it.removeCallbacks(dismiss)
            (it.parent as? FrameLayout)?.removeView(it)
        }
        banner = null
        current = ""
    }

    fun show(parent: FrameLayout, reason: String) {
        if (reason == current && banner != null) return
        clear()
        val (title, hint) = when (reason) {
            "elevated" -> "Окно с повышенными правами" to "Windows блокирует клик. Нажмите мышью на ПК."
            "position" -> "Курсор не в нужной точке" to "Клик отменён. Проверьте монитор и повторите."
            "permission" -> "Мышь отключена на ПК" to "Разрешите мышь и клавиатуру для этого телефона в PocketLink на ПК."
            "offline" -> "Нет связи с ПК" to "Выберите компьютер в верхней панели."
            "stale" -> "Изображение устарело" to "Клик отменён. Дождитесь нового кадра."
            "view" -> "Только просмотр" to "Для управления выберите «Тачпад» или «Касания» на экране ПК."
            else -> "Windows не приняла клик" to "Проверьте активное окно и блокировку ПК."
        }
        val notice = hbox(act).apply {
            background = ripple(roundBg(T.panel2, 18, act, T.accent, 1))
            elevation = act.dp(4).toFloat()
            setPadding(act.dp(14),act.dp(10),act.dp(10),act.dp(10))
            addView(vbox(act).apply {
                addView(tv(act,title,15f,T.text,true))
                addView(tv(act,hint,13f,T.text),lp(t=3,ctx=act))
            },lp(0,weight=1f))
            addView(android.widget.ImageView(act).apply {
                setImageResource(R.drawable.ic_x)
                imageTintList = android.content.res.ColorStateList.valueOf(T.accent)
                scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },lp(act.dp(32),act.dp(36)))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            contentDescription = "$title. $hint Закрыть"
            isFocusable = true
            setOnClickListener { clear() }
        }
        current = reason
        banner = notice
        val w = if (parent.width > act.dp(464)) act.dp(440) else -1
        parent.addView(notice,FrameLayout.LayoutParams(w,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(act.dp(12),act.dp(6),act.dp(12),act.dp(6))
        })
        val duration = act.getSystemService(AccessibilityManager::class.java)
            .getRecommendedTimeoutMillis(5500,AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
        notice.postDelayed(dismiss,duration.toLong())
    }
}
