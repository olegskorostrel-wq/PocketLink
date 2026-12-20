package com.pocketlink.app

import android.app.AlertDialog
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject

/** Вкладка «ПК»: команды, программы, процессы, питание, включение по сети. */
class ToolsPage(act: MainActivity) : Page(act) {
    fun openSection(index: Int) { setMode(index.coerceIn(0, 3)) }
    val moduleId:String? get()=if(mode in 1..2)"apps"else null
    private fun availableSections()=(0..3).filter{it !in 1..2||Modules.available(act,"apps")}
    private var sections=availableSections()
    private fun segments()=Segmented(act, sections.map{listOf("Команды","Программы","Процессы","Питание")[it]}) { setMode(sections[it]) }
    private var seg = segments()
    private val body = android.widget.FrameLayout(act)
    private val views = List(4) { vbox(act) }
    private var mode = 0
    private var shown = false
    private val programs by lazy { ProgramPanel(act, views[1], false) { shown && mode == 1 } }
    private val processes by lazy { ProgramPanel(act, views[2], true) { shown && mode == 2 } }
    private fun panel(section: Int) = if (section == 1) programs else processes
    private var commandProfile = "Все"

    private val shortcuts = ShortcutPanel(act) { renderCommands() }
    private val commandExtras = vbox(act)

    override val root: View = vbox(act).also { r ->
        r.addView(seg.view, lp(l = 12, t = 4, r = 12, b = 6, ctx = act))
        for (v in views) body.addView(ScrollView(act).apply { isFillViewport = true; addView(v) })
        r.addView(body, lp(h = 0, weight = 1f, l = 12, r = 12, ctx = act))
        ViewCompat.setOnApplyWindowInsetsListener(r) { _, insets ->
            val ime = insets.isVisible(WindowInsetsCompat.Type.ime())
            val typing = ime && (mode == 0 && shortcuts.editing() || mode in 1..2 && panel(mode).editing())
            shortcuts.keyboardVisible(typing && mode == 0)
            commandExtras.visibility = if (typing && mode == 0) View.GONE else View.VISIBLE
            seg.view.visibility = if (typing) View.GONE else View.VISIBLE
            insets
        }
        setMode(0)
    }

    private fun setMode(i: Int) {
        if(i in 1..2&&!Modules.allow(act,"apps"))return
        if (mode != i && mode in 1..2) panel(mode).hideKeyboard()
        if (mode != i && mode == 0) { shortcuts.hideKeyboard(); commandExtras.visibility = View.VISIBLE }
        seg.view.visibility = View.VISIBLE
        mode = i
        seg.select(sections.indexOf(i).coerceAtLeast(0))
        for (c in 0 until body.childCount) body.getChildAt(c).visibility = if (c == i) View.VISIBLE else View.GONE
        if (shown) render()
    }

    private fun render() {
        when (mode) {
            0 -> renderCommands()
            1, 2 -> panel(mode).show()
            3 -> renderPower()
        }
    }

    private fun listRow(title: String, sub: String, onClick: () -> Unit): View {
        val r = vbox(act, 14).apply { background = ripple(roundBg(T.panel, 14, act, T.line, 1)); isClickable = true; setOnClickListener { onClick() } }
        r.addView(tv(act, title, 15f))
        if (sub.isNotEmpty()) r.addView(muted(act, sub, 12f), lp(t = 2, ctx = act))
        r.layoutParams = lp(t = 6, ctx = act)
        return r
    }

    private fun renderCommands() {
        if (shortcuts.root.parent == null) {
            views[0].addView(shortcuts.root, lp(t=6,ctx=act))
            views[0].addView(commandExtras)
        }
        shortcuts.render()
        val v = commandExtras
        v.removeAllViews()
        if(Modules.enabled(act,"automation"))v.addView(btn(act,"Мои макросы · последовательности",3){act.openUtility(MacroPage(act))},lp(t=8,ctx=act))
        v.addView(sectionTitle(act, "Инструменты"))
        val tools = card(act, 4)
        if (Modules.available(act,"youtube")) tools.addView(actionRow(act, "YouTube", "Поиск и управление видео") { act.openUtility(YouTubePage(act)) })
        tools.addView(actionRow(act, "Микшер", "Звук приложений и аудиовыход") { act.openUtility(MixerPage(act)) }, lp(t = 4, ctx = act))
        if (Modules.available(act,"desktop")) tools.addView(actionRow(act, "Окна ПК", "Программы и состояние компьютера") { act.openUtility(DesktopPage(act)) }, lp(t = 4, ctx = act))
        v.addView(tools)
        v.addView(sectionTitle(act, "Команды с компьютера"))
        if (Hub.state != Hub.State.ONLINE) {
            v.addView(muted(act, "Сохранённые на ПК команды появятся после подключения.", 12.5f), lp(l = 4, b = 16, ctx = act))
            return
        }
        if (!Hub.can("commands")) { v.addView(muted(act, "Запуск команд запрещён в настройках ПК")); return }
        val source = Hub.conn
        val cmds = Hub.commands
        val profiles = linkedSetOf("Все")
        for (i in 0 until cmds.length()) profiles += cmds.optJSONObject(i)?.optString("profile", "Основные") ?: "Основные"
        if (commandProfile !in profiles) commandProfile = "Все"
        v.addView(btn(act, "Профиль: $commandProfile", 3) {
            AlertDialog.Builder(act).setTitle("Профиль кнопок").setItems(profiles.toTypedArray()) { _, index ->
                if (source !== Hub.conn || !shown || mode != 0) return@setItems
                commandProfile = profiles.elementAt(index)
                renderCommands()
            }.show()
        })
        if (cmds.length() == 0) v.addView(muted(act, "Команд нет. Добавь их в окне PocketLink на ПК (вкладка «Команды»).", 12.5f).apply { setPadding(act.dp(4), act.dp(16), 0, 0) })
        for (i in 0 until cmds.length()) {
            val c = cmds.optJSONObject(i) ?: continue
            if (commandProfile != "Все" && c.optString("profile", "Основные") != commandProfile) continue
            v.addView(listRow(c.optString("name"), if (c.optString("type") == "keys") "сочетание клавиш" else "запуск") {
                val run = {
                    if (!shown || mode != 0 || source !== Hub.conn || !Hub.can("commands")) Hub.toast("Подключение изменилось. Повторите выбор команды.")
                    else Hub.send("cmd.run", "id" to c.optString("id"))
                }
                if (c.optBoolean("confirm")) {
                    AlertDialog.Builder(act).setTitle(c.optString("name")).setMessage("Выполнить на ПК?")
                        .setPositiveButton("Да") { _, _ -> run() }.setNegativeButton("Отмена", null).show()
                } else run()
            })
        }
    }

    private fun renderPower() {
        val v = views[3]
        v.removeAllViews()
        v.setPadding(act.dp(12),0,act.dp(12),act.dp(16))
        // включение по сети работает, даже когда ПК выключен
        val pc = Prefs.lastPc()
        v.addView(sectionTitle(act, "Включить ПК"))
        v.addView(btn(act, "Включить по сети (Wake-on-LAN)", 1) {
            chooseWakePc(act)
        })
        v.addView(muted(act, if(Prefs.pcs().size>1) "Выберите компьютер при нажатии. Пробуждение по сети должно быть включено на выбранном ПК." else if (pc != null) "ПК: ${pc.name}. В BIOS/сетевой карте должно быть включено пробуждение по сети." else "ПК ещё не запомнен.", 12f).apply { setPadding(act.dp(4), act.dp(6), 0, 0) })
        v.addView(btn(act,"Настроить сервер включения ПК",3){act.openUtility(WakeHelperPage(act))},lp(t=8,ctx=act))
        v.addView(btn(act,"Таймер выключения ПК",3){act.openUtility(PowerTimerPage(act))},lp(t=8,ctx=act))
        if (Hub.state != Hub.State.ONLINE) return
        if (!Hub.can("power")) { v.addView(muted(act, "Управление питанием запрещено на ПК").apply { setPadding(0, act.dp(16), 0, 0) }); return }
        val owner = PowerTarget.current() ?: return
        fun stillHere() = shown && mode == 3 && owner.valid()
        fun power(action: String, title: String, delay: Int = 0) {
            if (!stillHere()) return
            if (delay > 0 && Hub.supportsPowerTimer)
                act.openUtility(PowerTimerPage(act, initialMinutes = delay / 60))
            else act.powerConfirmation.ask(owner, action, title, delay)
        }
        v.addView(sectionTitle(act, "Управление"))
        val items = listOf(
            Triple("lock", "Заблокировать", 0), Triple("sleep", "Спящий режим", 0), Triple("hibernate", "Гибернация", 0),
            Triple("logoff", "Выйти из системы", 0), Triple("restart", "Перезагрузить", 0), Triple("shutdown", "Выключить", 0)
        )
        items.chunked(2).forEach { pair ->
            val row = hbox(act)
            pair.forEachIndexed { n, (a, t, _) ->
                row.addView(btn(act, t, if (a == "shutdown" || a == "restart") 2 else 0) { power(a, t) }, lp(0, weight = 1f, r = if (n == 0) 8 else 0, ctx = act))
            }
            v.addView(row, lp(b = 8, ctx = act))
        }
        v.addView(sectionTitle(act, "Выключить по таймеру"))
        val presets = listOf(15, 30, 60, 120)
        val cfg = act.resources.configuration
        val columns = if (cfg.screenWidthDp < 450 || cfg.fontScale > 1.15f) 2 else 4
        for (pair in presets.chunked(columns)) {
            val row = hbox(act)
            pair.forEachIndexed { index, min ->
                row.addView(btn(act, "$min мин") { power("shutdown", "Выключить ПК", min * 60) },
                    lp(0, weight = 1f, r = if (index == pair.lastIndex) 0 else 6, ctx = act))
            }
            v.addView(row, lp(b = 6, ctx = act))
        }
        if (Hub.supportsPowerTimer) {
            v.addView(muted(act, "Изменить или отменить таймер можно в разделе «Таймер выключения ПК»."))
            v.addView(sectionTitle(act, "Системное выключение Windows"))
            v.addView(muted(act, "Эта кнопка прерывает только уже начатое выключение Windows."))
        }
        v.addView(btn(act, "Отменить выключение", 3) {
            if (stillHere()) owner.send("abort")
        }, lp(t = 8, ctx = act))
    }

    private fun refreshSections(){
        val next=availableSections();if(next==sections)return
        val container=root as android.widget.LinearLayout;container.removeView(seg.view);sections=next;seg=segments()
        container.addView(seg.view,0,lp(l=12,t=4,r=12,b=6,ctx=act));if(mode !in sections)mode=0
        seg.select(sections.indexOf(mode));for(c in 0 until body.childCount)body.getChildAt(c).visibility=if(c==mode)View.VISIBLE else View.GONE
    }
    override fun onShow() {
        shown = true
        refreshSections()
        render()
    }
    override fun onHide() {
        shown = false
        if (mode == 0) { shortcuts.hideKeyboard(); commandExtras.visibility = View.VISIBLE }
        if (mode in 1..2) panel(mode).hideKeyboard()
        for (i in 1..2) if (views[i].childCount > 0) panel(i).reset(forgetSearch = false)
    }

    override fun onHub(ev:String,data:Any?) {
        if (!shown) return
        when(ev) {
            "json" -> {
                val m = data as? JSONObject ?: return
                for (i in 1..2) if (views[i].childCount > 0) panel(i).onMessage(m)
            }
            "config","state","modules" -> {
                for (i in 1..2) if (views[i].childCount > 0) panel(i).reconcile()
                refreshSections()
                render()
            }
        }
    }
}
