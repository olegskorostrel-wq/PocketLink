package com.pocketlink.app

import android.content.*
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat

/** Local GitHub-release notice. No download or installer runs until the user presses Install. */
class UpdateBanner(private val act: MainActivity, private val onInstall: (AppUpdates.Release) -> Unit = { act.openUtility(UpdatesPage(act,it)) }) : LinearLayout(act) {
    private val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) { refresh() } }
    init { orientation = VERTICAL; visibility = GONE }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ContextCompat.registerReceiver(act, receiver, IntentFilter(AppUpdates.CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }
    override fun onDetachedFromWindow() { act.unregisterReceiver(receiver); super.onDetachedFromWindow() }
    private var layoutWidth = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && w != layoutWidth) post {
            if (isAttachedToWindow && isShown && width != layoutWidth) refresh()
        }
    }

    fun refresh() {
        removeAllViews()
        val release = AppUpdates.cachedRelease(act)
        if (release == null || !AppUpdates.shouldPrompt(act, release) || !act.updateNoticeAllowed()) {
            visibility = GONE
            return
        }
        visibility = VISIBLE
        val panel = card(act, 10)
        val heading = tv(act, "Доступна версия ${release.version}", 15f, T.text, true)
        val details = muted(act, "PocketLink · GitHub · ${fmtSize(release.size)}", 12f)
        val summary = vbox(act).apply { addView(heading); addView(details) }
        val install = btn(act, "Установить", 1) { onInstall(release) }
        val later = btn(act, "Не сейчас", 3) { AppUpdates.postpone(act, release.tag); refresh() }
        val hide = btn(act, "Больше не показывать", 3) {
            AppUpdates.promptsEnabled(act, false)
            refresh()
            Hub.toast("Уведомления можно вернуть в разделе «Обновления»")
        }.apply { textSize = 13f }
        // Keep 48 dp targets and account for the actual font, scale and window insets.
        val buttons = listOf(install, later, hide)
        buttons.forEach { it.setPadding(act.dp(8), act.dp(6), act.dp(8), act.dp(6)) }
        fun needed(label: android.widget.TextView) =
            kotlin.math.ceil(label.paint.measureText(label.text.toString())).toInt() +
                label.paddingLeft + label.paddingRight + act.dp(4)
        layoutWidth = width.takeIf { it > 0 } ?: act.dp(resources.configuration.screenWidthDp)
        val space = layoutWidth - act.dp(24) - panel.paddingLeft - panel.paddingRight
        val pairWidth = needed(install) + needed(later) + act.dp(6)
        val allWidth = pairWidth + needed(hide) + act.dp(6)
        val inline = space >= allWidth + maxOf(needed(heading), needed(details)) + act.dp(16)
        if (inline) {
            panel.orientation = HORIZONTAL
            panel.gravity = android.view.Gravity.CENTER_VERTICAL
            panel.addView(summary, lp(0, weight = 1f, r = 12, ctx = act))
            buttons.forEachIndexed { index, button ->
                panel.addView(button, lp(needed(button), l = if (index == 0) 0 else 6, ctx = act))
            }
        } else {
            panel.addView(summary)
            val count = when {
                space >= allWidth -> 3
                space >= pairWidth -> 2
                else -> 1
            }
            val row = hbox(act)
            buttons.take(count).forEachIndexed { index, button ->
                row.addView(button, lp(if (count == 1) 0 else needed(button),
                    weight = 1f, l = if (index == 0) 0 else 6, ctx = act))
            }
            panel.addView(row, lp(t = 6, ctx = act))
            buttons.drop(count).forEach { panel.addView(it, lp(t = 4, ctx = act)) }
        }
        addView(panel, lp(l = 12, r = 12, b = 6, ctx = act))
    }
}
