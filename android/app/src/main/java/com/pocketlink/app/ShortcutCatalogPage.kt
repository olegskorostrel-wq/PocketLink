package com.pocketlink.app

import android.app.AlertDialog
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class ShortcutCatalogPage(act: MainActivity, private val custom: () -> List<JSONObject>, private val pin: (JSONObject) -> Unit) : Page(act) {
    private val results = vbox(act)
    private val count = muted(act, "")
    private val search = ShortcutSearch(act,"Найти сочетание или команду") { render() }
    private var category = "Все"
    private val categories = hbox(act)
    private val scrolling = ScrollView(act).apply { addView(results) }
    private val navigation = btn(act, "‹  К моим кнопкам") { act.showCommands() }
    private val title = tv(act, "Справочник сочетаний", 22f, T.text, true)
    private val filters = HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(categories) }
    private var compact = false
    private var target: PcConnection? = null
    private var detailsDialog: AlertDialog? = null
    private val entries: List<JSONObject> = runCatching {
        val array = JSONArray(act.assets.open("shortcuts.json").bufferedReader().use { it.readText() })
        (0 until array.length()).map { array.getJSONObject(it) }
    }.getOrDefault(emptyList())
    private val tools = vbox(act).apply {
        addView(navigation,lp(b=8,ctx=act))
        addView(title,lp(b=10,ctx=act))
        addView(search.view,lp(b=6,ctx=act))
        listOf("Все","Windows","Текст","Браузер","YouTube","Медиа","Мои").forEach { name ->
            categories.addView(btn(act,name) { category = name; render() }, lp(-2,r=6,ctx=act))
        }
        addView(filters)
        addView(count,lp(t=8,b=8,ctx=act))
    }
    override val root: View = vbox(act, 12).also { page ->
        page.addView(tools,lp())
        page.addView(scrolling,lp(h=0,weight=1f))
        ViewCompat.setOnApplyWindowInsetsListener(page) { _, insets ->
            val typing = insets.isVisible(WindowInsetsCompat.Type.ime()) && search.editing()
            if (compact != typing) {
                compact = typing
                val wide = typing && act.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                page.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                tools.layoutParams = if (wide) lp(w=0,h=-1,weight=1f,r=10,ctx=act) else lp()
                scrolling.layoutParams = if (wide) lp(w=0,h=-1,weight=1.35f) else lp(h=0,weight=1f)
                navigation.visibility = if (typing) View.GONE else View.VISIBLE
                title.visibility = navigation.visibility
                filters.visibility = navigation.visibility
                count.visibility = if (wide) View.GONE else View.VISIBLE
                render()
            }
            insets
        }
    }
    private fun render() {
        scrolling.scrollTo(0,0)
        results.removeAllViews()
        for (i in 0 until categories.childCount) {
            val item = categories.getChildAt(i) as android.widget.TextView
            item.isSelected = category == item.text.toString()
            item.background = ripple(roundBg(if (item.isSelected) T.primary else T.panel2, 15, act))
            item.setTextColor(if (item.isSelected) android.graphics.Color.WHITE else T.text)
        }
        val filter = ShortcutQuery(search.text)
        val mine = custom().map { JSONObject(it.toString()).put("category","Мои").put("note","Своя кнопка. Выполняется в активном окне ПК.") }
        val list = (if (category == "Мои") mine else entries + mine).filter { o ->
            if (category != "Все" && o.optString("category") != category) return@filter false
            val mods = o.optJSONArray("mods") ?: JSONArray()
            filter.matches(o.optString("name"),o.optString("key"),(0 until mods.length()).map { mods.optString(it) },
                o.optString("keywords") + " " + o.optString("category"))
        }.distinctBy { it.optString("name") + "|" + combo(it) }
        count.text = count.context.getString(R.string.shortcut_matches, category, list.size)
        if (list.isEmpty()) results.addView(card(act).apply {
            addView(tv(act, "Не нашлось сочетания", 17f, T.text, true))
            addView(muted(act, "Попробуй короче: «звук», «вкладка», «снимок». Свою комбинацию можно создать на панели команд."))
        })
        list.forEach { o ->
            val row = card(act, if (compact) 9 else 14).apply {
                background = ripple(roundBg(T.panel, 14, act))
                addView(tv(act, o.optString("name"), 16f, T.text, true))
                addView(tv(act, combo(o), 14f, T.accent, true), lp(t = 4, ctx = act))
                if (!compact) addView(muted(act, o.optString("category"), 12f), lp(t = 3, ctx = act))
                setOnClickListener { details(o) }
            }
            results.addView(row, lp(b = 8, ctx = act))
        }
    }
    private fun combo(o: JSONObject): String {
        val a = o.optJSONArray("mods") ?: JSONArray()
        return ((0 until a.length()).map { a.optString(it) } + o.optString("key")).joinToString(" + ") { it.uppercase(Locale.ROOT) }
    }
    private fun details(o: JSONObject) {
        if (detailsDialog != null) return
        val source = Hub.conn
        target = source
        detailsDialog = AlertDialog.Builder(act).setTitle(o.optString("name"))
            .setMessage(combo(o) + "\n\n" + o.optString("note").ifBlank { "Действие зависит от активного окна и настроек ПК." })
            .setPositiveButton("Выполнить") { _, _ ->
                when {
                    source !== Hub.conn || !root.isAttachedToWindow -> Hub.toast("Подключение изменилось. Выберите команду заново.")
                    Hub.state != Hub.State.ONLINE || source?.isConnected != true -> Hub.toast("Нет связи с ПК")
                    !Hub.can("keyboard") -> Hub.toast("Разрешите ввод на ПК")
                    else -> source.sendJson(JSONObject().put("t","key").put("k",o.optString("key")).put("m",o.optJSONArray("mods") ?: JSONArray()))
                }
            }.setNeutralButton("На панель") { _, _ -> pin(o) }.setNegativeButton("Закрыть",null)
            .setOnDismissListener { detailsDialog = null; target = null }.show()
    }

    override fun onHub(ev: String, data: Any?) {
        if ((ev == "state" || ev == "config") && detailsDialog != null &&
            (target !== Hub.conn || Hub.state != Hub.State.ONLINE || !Hub.can("keyboard"))) {
            detailsDialog?.dismiss()
        }
    }
    override fun onHide() { detailsDialog?.dismiss(); search.hideKeyboard() }
    override fun onShow() { render() }
}
