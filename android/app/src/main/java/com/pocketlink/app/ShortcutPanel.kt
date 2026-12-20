package com.pocketlink.app

import android.app.AlertDialog
import android.content.Context
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject

/** Phone-owned keyboard buttons; sending still uses the paired PC's keyboard permission. */
class ShortcutPanel(private val act: MainActivity, private val refresh: () -> Unit) {
    private val store = act.getSharedPreferences("shortcuts", Context.MODE_PRIVATE)
    private data class Item(val name: String, val key: String, val mods: List<String>) {
        val combo get() = (mods + key).joinToString(" + ") { it.uppercase() }
        fun json() = JSONObject().put("name", name).put("key", key).put("mods", JSONArray(mods))
    }
    private val presets = listOf(
        Item("Копировать", "c", listOf("ctrl")), Item("Вставить", "v", listOf("ctrl")),
        Item("Отменить", "z", listOf("ctrl")), Item("Выделить всё", "a", listOf("ctrl")),
        Item("Сменить окно", "tab", listOf("alt")), Item("Рабочий стол", "d", listOf("win")),
        Item("Снимок области", "s", listOf("win", "shift")), Item("Проводник", "e", listOf("win")),
        Item("Диспетчер задач", "esc", listOf("ctrl", "shift")), Item("Поиск", "f", listOf("ctrl")),
        Item("Новая вкладка", "t", listOf("ctrl")), Item("Вернуть вкладку", "t", listOf("ctrl", "shift"))
    )
    private fun items(): MutableList<Item> {
        val data = runCatching { JSONArray(store.getString("items", null) ?: return presets.toMutableList()) }.getOrDefault(JSONArray())
        return (0 until data.length()).mapNotNull { i ->
            val o = data.optJSONObject(i) ?: return@mapNotNull null
            val mods = o.optJSONArray("mods") ?: JSONArray()
            Item(o.optString("name"), o.optString("key"), (0 until mods.length()).map { mods.optString(it) })
        }.toMutableList()
    }
    private var filter = 0
    private fun signature(item: Item) = (item.mods.sorted() + item.key).joinToString("+")
    private fun favorites() = store.getStringSet("favorites", setOf("ctrl+c", "ctrl+v", "win+d"))?.toSet() ?: emptySet()

    // The search field lives as long as this page. Only the result tiles are replaced.
    private val tiles = vbox(act)
    private val search = ShortcutSearch(act,"Найти свою команду") { drawTiles() }
    private val categories = Segmented(act, listOf("Все", "Избранное", "Свои")) {
        filter = it
        drawTiles()
    }
    private val actions = hbox(act).apply {
        addView(btn(act, "+  Своя кнопка", 1) { edit(null, null) }, lp(0, weight = 1f, r = 8, ctx = act))
        addView(btn(act, "Справочник", 3) {
            act.openUtility(ShortcutCatalogPage(act, { items().map { it.json() } }) { o ->
                val mods = o.optJSONArray("mods") ?: JSONArray()
                val item = Item(o.optString("name"), o.optString("key"), (0 until mods.length()).map { mods.optString(it) })
                val all = items()
                if (all.any { signature(it) == signature(item) }) Hub.toast("Такая кнопка уже есть на панели")
                else { all.add(item); save(all); Hub.toast("Кнопка добавлена") }
            })
        }, lp(0, weight = 1f, ctx = act))
    }
    private val status = vbox(act)
    private val filters = vbox(act).apply {
        addView(search.view, lp(b = 8, ctx = act))
        addView(categories.view, lp(b = 8, ctx = act))
        addView(actions, lp(b = 12, ctx = act))
        addView(status)
    }
    private val wide = act.resources.configuration.let {
        it.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && it.screenWidthDp >= 570
    }
    private val small = act.resources.configuration.let { it.screenWidthDp < 360 && it.fontScale >= 1.2f }
    val root = vbox(act).apply {
        orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        addView(filters, if (wide) lp(w=0,weight=1f,r=10,ctx=act) else lp())
        addView(tiles, if (wide) lp(w=0,weight=1.35f) else lp())
    }
    private var typing = false

    fun editing() = search.editing()
    fun hideKeyboard() {
        search.hideKeyboard()
        keyboardVisible(false)
    }
    fun keyboardVisible(active: Boolean) {
        if (typing == active) return
        typing = active
        actions.visibility = if (active) View.GONE else View.VISIBLE
        status.visibility = actions.visibility
        categories.view.visibility = if (wide && active) View.GONE else View.VISIBLE
        drawTiles()
    }

    private fun save(items: List<Item>, old: Item? = null, replacement: Item? = null) {
        val changes = store.edit().putString("items", JSONArray().also { a -> items.forEach { a.put(it.json()) } }.toString())
        if (old != null) {
            val previous = signature(old)
            val stars = favorites().toMutableSet()
            if (previous in stars) {
                if (items.none { signature(it) == previous }) stars.remove(previous)
                if (replacement != null) stars.add(signature(replacement))
                changes.putStringSet("favorites", stars)
            }
        }
        changes.apply()
        refresh()
    }

    fun render() {
        categories.select(filter)
        status.removeAllViews()
        if (Hub.state != Hub.State.ONLINE) status.addView(infoBanner(act, "Нет подключения к ПК", "Подключить") { act.showSettings() }, lp(b = 12, ctx = act))
        else if (!Hub.can("keyboard")) status.addView(infoBanner(act,"Для запуска кнопок разрешите ввод на ПК"), lp(b=12,ctx=act))
        drawTiles()
    }

    private fun drawTiles() {
        tiles.removeAllViews()
        val query = ShortcutQuery(search.text)
        val selected = items().mapIndexed { index, item -> index to item }.filter { (_, item) ->
            val category = when (filter) {
                1 -> signature(item) in favorites()
                2 -> presets.none { it.name == item.name && signature(it) == signature(item) }
                else -> true
            }
            category && query.matches(item.name,item.key,item.mods)
        }
        val columns = when {
            typing -> 1
            wide -> if (act.resources.configuration.screenWidthDp >= 930) 3 else 2
            act.resources.configuration.screenWidthDp >= 600 -> 3
            else -> 2
        }
        selected.chunked(columns).forEach { group ->
            val row = hbox(act)
            group.forEachIndexed { col, (index, item) ->
                row.addView(tile(item, index), lp(0, weight = 1f, r = if (col < columns - 1) 8 else 0, ctx = act))
            }
            if (group.size < columns) row.addView(View(act), lp(0, weight = (columns - group.size).toFloat()))
            tiles.addView(row, lp(b = 8, ctx = act))
        }
        if (selected.isEmpty()) tiles.addView(infoBanner(act, if (search.text.isNotBlank()) "Команда не найдена" else if (filter == 1) "Удерживайте команду, чтобы добавить её в избранное" else "Создайте свою кнопку или добавьте её из справочника"))
    }

    private fun tile(item: Item, index: Int): View = vbox(act, if (typing || small) 9 else 14).apply {
        val target = Hub.conn
        minimumHeight = act.dp(if (typing || small) 56 else 106)
        background = ripple(roundBg(T.panel, 18, act, T.line, 1))
        isClickable = true
        if (!typing && !small) {
            val top = hbox(act)
            val icon = when (item.key) { "c", "v" -> R.drawable.ic_copy; "e" -> R.drawable.ic_folder; "d", "s" -> R.drawable.ic_display; else -> R.drawable.ic_tools }
            top.addView(android.widget.ImageView(act).apply {
                setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(T.accent)
            }, lp(act.dp(22), act.dp(22)))
            top.addView(View(act), lp(0, 1, 1f))
            if (signature(item) in favorites()) top.addView(tv(act, "★", 13f, T.accent))
            addView(top, lp(b = 8, ctx = act))
        }
        val prefix = if ((small || typing) && signature(item) in favorites()) "★ " else ""
        addView(tv(act, item.name, 14f, T.text, true).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        addView(tv(act, prefix + item.combo, 11f, T.accent).apply {
            typeface = android.graphics.Typeface.MONOSPACE; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
        }, lp(t = 4, ctx = act))
        setOnClickListener {
            when {
                Hub.state != Hub.State.ONLINE || target?.isConnected != true -> Hub.toast("Нет связи с ПК")
                !isAttachedToWindow || !isShown || target !== Hub.conn -> Hub.toast("Подключение изменилось. Нажмите кнопку ещё раз.")
                !Hub.can("keyboard") -> Hub.toast("Разрешите ввод на ПК")
                else -> target.sendJson(JSONObject().put("t", "key").put("k", item.key).put("m", JSONArray(item.mods)))
            }
        }
        setOnLongClickListener {
            val starred = signature(item) in favorites()
            AlertDialog.Builder(act).setTitle(item.name).setItems(arrayOf("Изменить", if (starred) "Убрать из избранного" else "В избранное", "Удалить")) { _, choice ->
                when (choice) {
                    0 -> edit(index, item)
                    1 -> { val next = favorites().toMutableSet(); if (starred) next.remove(signature(item)) else next.add(signature(item)); store.edit().putStringSet("favorites", next).apply(); refresh() }
                    2 -> { val next = items(); if (next.getOrNull(index) == item) { next.removeAt(index); save(next,item) } }
                }
            }.show()
            true
        }
        contentDescription = item.name + ", " + item.combo + if (signature(item) in favorites()) ", в избранном" else ""
    }

    private fun edit(index: Int?, old: Item?) {
        val box = vbox(act, 20)
        val ime = android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        val name = input(act, "Название, например Сохранить").apply {
            setSingleLine()
            imeOptions = ime or android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
            filters = arrayOf(android.text.InputFilter.LengthFilter(40))
            setText(old?.name ?: "")
        }
        val key = input(act, "Клавиша, например S, Enter или F5").apply {
            setSingleLine()
            imeOptions = ime or android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setText(old?.key ?: "")
        }
        box.addView(name, lp(b = 12, ctx = act))
        box.addView(muted(act, "Зажать вместе с клавишей:"))
        val mods = listOf("ctrl", "alt", "shift", "win").map { modifier ->
            CheckBox(act).apply { text = modifier.uppercase(); setTextColor(T.text); isChecked = old?.mods?.contains(modifier) == true }
        }
        mods.chunked(2).forEach { pair ->
            val row = hbox(act)
            pair.forEach { row.addView(it, lp(0, weight = 1f)) }
            box.addView(row)
        }
        box.addView(key, lp(t = 8, b = 8, ctx = act))
        box.addView(muted(act, "Введите одну клавишу и отметьте модификаторы выше. Подойдут A–Z, 0–9, F1–F24, Enter, Tab, Esc, Space, Delete и стрелки Left, Right, Up, Down."))
        val builder = AlertDialog.Builder(act).setTitle(if (old == null) "Новая кнопка" else "Изменить кнопку")
            .setView(android.widget.ScrollView(act).apply { addView(box) }).setPositiveButton("Сохранить", null).setNegativeButton("Отмена", null)
        if (index != null) builder.setNeutralButton("Удалить") { _, _ ->
            val list = items()
            if (list.getOrNull(index) == old) { list.removeAt(index); save(list,old) }
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val k = key.text.toString().trim().lowercase(java.util.Locale.ROOT)
                val special = setOf("enter", "esc", "escape", "tab", "space", "backspace", "delete", "del", "insert", "home", "end", "pageup", "pagedown", "left", "up", "right", "down", "printscreen", "capslock", "numlock", "scrolllock", "pause", "menu", "win", "ctrl", "alt", "shift", "playpause", "next", "prev", "stop", "volup", "voldown", "mute", ",", ".", "-", "=", "/", ";", "'", "[", "]", "\\", "`")
                if (name.text.isBlank()) { name.error = "Укажи название"; return@setOnClickListener }
                if (!(k.matches(Regex("[a-z0-9]|f([1-9]|1[0-9]|2[0-4])|num[0-9]")) || k in special)) {
                    key.error = "Неизвестная клавиша. Например: s, enter или f5"; return@setOnClickListener
                }
                val item = Item(name.text.toString().trim().take(40), k, mods.filter { it.isChecked }.map { it.text.toString().lowercase(java.util.Locale.ROOT) })
                val list = items()
                if ((old == null || signature(old) != signature(item)) && list.any { signature(it) == signature(item) }) {
                    key.error = "Это сочетание уже есть на панели"
                    return@setOnClickListener
                }
                if (index == null) list.add(item)
                else if (list.getOrNull(index) == old) list[index] = item
                else { dialog.dismiss(); refresh(); return@setOnClickListener }
                save(list,old,item)
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
