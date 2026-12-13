package com.pocketlink.app

import android.content.*
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat

/** Local GitHub-release notice. No download or installer runs until the user presses Install. */
class UpdateBanner(private val act: MainActivity, private val onInstall: (AppUpdates.Release) -> Unit = { act.openUtility(UpdatesPage(act,it.tag)) }) : LinearLayout(act) {
    private val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) { refresh() } }
    init { orientation = VERTICAL; visibility = GONE }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ContextCompat.registerReceiver(act, receiver, IntentFilter(AppUpdates.CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }
    override fun onDetachedFromWindow() { act.unregisterReceiver(receiver); super.onDetachedFromWindow() }
    fun refresh() {
        removeAllViews()
        val release = AppUpdates.cachedRelease(act)
        if (release == null || !AppUpdates.shouldPrompt(act, release) || !act.updateNoticeAllowed()) { visibility = GONE; return }
        visibility = VISIBLE
        val panel = card(act, 10)
        panel.addView(tv(act, "Вышла PocketLink ${release.version}", 15f, T.text, true))
        panel.addView(muted(act, "Обновление с GitHub · ${fmtSize(release.size)}", 12f))
        val actions = hbox(act)
        val config=act.resources.configuration
        val stack=config.fontScale>=1.5f || config.screenWidthDp<360 && config.fontScale>1.1f
        if(stack)actions.orientation=VERTICAL
        actions.addView(btn(act, "Установить", 1) { onInstall(release) }.apply { textSize=14f },
            if(stack)lp(-1,b=6,ctx=act)else lp(0,weight=1f,r=8,ctx=act))
        actions.addView(btn(act, "Не сейчас", 3) { AppUpdates.postpone(act, release.tag); refresh() }.apply { textSize=14f },
            if(stack)lp(-1)else lp(0,weight=1f))
        panel.addView(actions, lp(t=6, ctx=act))
        panel.addView(btn(act, "Больше не показывать", 3) { AppUpdates.promptsEnabled(act, false); refresh(); Hub.toast("Сообщения об обновлениях можно вернуть в настройках обновлений") }.apply { textSize=12f }, lp(t=4, ctx=act))
        addView(panel, lp(l=12, r=12, b=6, ctx=act))
    }
}
