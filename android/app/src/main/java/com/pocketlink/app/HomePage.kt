package com.pocketlink.app

import android.view.View
import android.view.Gravity
import android.widget.ScrollView

class HomePage(act: MainActivity, showClipboard: Boolean = false) : Page(act) {
    private val body = vbox(act, 16)
    private var clipboardPending = showClipboard
    private var visible = false
    override val root: View = ScrollView(act).apply { isFillViewport = true; addView(body) }
    override val hasSettings = true
    override fun openSettings() = act.openUtility(DashboardEditorPage(act))

    override fun onShow() {
        visible = true
        render()
        if (clipboardPending) {
            clipboardPending = false
            root.post { act.openUtility(FilesPage(act).apply { openClipboard() }) }
        }
    }

    override fun onHide() { visible = false }
    override fun onHub(ev: String, data: Any?) {
        if (visible && (ev == "state" || ev == "config")) render()
    }

    private fun deviceCard(short: Boolean): View {
        val online = Hub.state == Hub.State.ONLINE
        val title = when (Hub.state) {
            Hub.State.ONLINE -> Hub.pcName.filterNot { it.isISOControl() }.trim().take(96).ifBlank { "Компьютер" }
            Hub.State.CONNECTING -> "Подключение к ПК"
            Hub.State.OFF -> "Подключить устройство"
        }
        val subtitle = when (Hub.state) {
            Hub.State.ONLINE -> if (short) Hub.connectionLabel else Hub.connectionLabel + " · Сменить ПК"
            Hub.State.CONNECTING -> "Выбрать другой компьютер"
            Hub.State.OFF -> Hub.lastError.ifBlank { "Пульт, файлы и буфер обмена" }
        }
        return hbox(act, if (short) 10 else 14).apply {
            background = ripple(roundBg(T.panel, 20, act, T.line, 1))
            if (!short) {
                val icon = dashboardIcon(act, R.drawable.ic_computer, if (online) T.accent else T.muted)
                icon.background = roundBg(if (online) T.accentSoft else T.panel2, 14, act)
                val pad = act.dp(9)
                icon.setPadding(pad, pad, pad, pad)
                addView(icon, lp(act.dp(42), act.dp(42), r = 12, ctx = act))
            }
            val col = vbox(act)
            col.addView(tv(act, title, if (short) 16f else 17f, T.text, true))
            col.addView(muted(act, subtitle), lp(t = 3, ctx = act))
            addView(col, lp(0, weight = 1f, r = 6, ctx = act))
            addView(dashboardIcon(act, R.drawable.ic_chevron, T.muted), lp(act.dp(18), act.dp(18)))
            isFocusable = true
            contentDescription = "Устройства и подключение. $title. $subtitle"
            setOnClickListener { act.showDevices() }
        }
    }

    private fun render() {
        body.removeAllViews()
        val cfg = act.resources.configuration
        val short = cfg.screenHeightDp < 440
        val span = cfg.screenWidthDp - 32
        val split = cfg.screenWidthDp >= 720 || (short && cfg.screenWidthDp >= 540)
        val sidebar = if (split) (span * .36f).toInt().coerceIn(224, 400) else 0
        val summary = if (split) vbox(act) else body
        val actions = if (split) vbox(act) else body
        if (split) {
            val columns = hbox(act)
            columns.gravity = Gravity.TOP
            columns.addView(summary, lp(act.dp(sidebar), r = 16, ctx = act))
            columns.addView(actions, lp(0, weight = 1f))
            body.addView(columns)
        }
        val pad = act.dp(if (short) 4 else 16)
        body.setPadding(act.dp(16), pad, act.dp(16), act.dp(16))
        if (!short) summary.addView(pageHeading(act, "Главная"))
        summary.addView(deviceCard(short && split), lp(b = if (short) 6 else 10, ctx = act))
        val search = hbox(act, 12).apply {
            minimumHeight = act.dp(50)
            background = ripple(roundBg(T.panel2, 16, act))
            addView(dashboardIcon(act, R.drawable.ic_search, T.muted), lp(act.dp(22), act.dp(22), r = 12, ctx = act))
            addView(tv(act, "Найти функцию", 15f, T.text))
            isFocusable = true
            setOnClickListener { act.openUtility(FunctionDirectoryPage(act)) }
        }
        summary.addView(search, lp(b = if (split) 0 else 12, ctx = act))
        val heading = hbox(act)
        heading.addView(tv(act, "Избранное", 19f, T.text, true), lp(0, weight = 1f))
        heading.addView(iconBtn(act, R.drawable.ic_tune, 48, T.accent, T.accentSoft) { openSettings() }.apply {
            contentDescription = "Настроить главную"
        })
        actions.addView(heading, lp(b = if (short) 4 else 10, ctx = act))
        val available = Destinations.available(act).associateBy { it.id }
        val ids = DashboardPrefs.favorites(act)
        val favorites = ids.mapNotNull(available::get)
        destinationGrid(act, actions, favorites, home = true, onChange = ::render,
            span = if (split) span - sidebar - 16 else span)
        if (favorites.isEmpty()) {
            actions.addView(actionRow(act, "Добавить", "Выберите любимые действия") { openSettings() })
        }
        val recent = DashboardPrefs.recent(act).filterNot { it in ids }.mapNotNull(available::get).take(3)
        if (recent.isNotEmpty()) {
            val history = if (split && !short) summary else actions
            history.addView(sectionTitle(act, "Недавно открывали"))
            recent.forEach { item ->
                history.addView(destinationTile(act, item, horizontal = true, compact = true, starred = false,
                    onChange = ::render), lp(b = 6, ctx = act))
            }
        }
    }
}
