package com.pocketlink.app

import android.app.AlertDialog
import android.content.*
import android.view.*
import android.widget.*
import org.json.JSONArray

internal fun chooseWakePc(act:MainActivity) {
    val pcs=Prefs.pcs()
    if(pcs.isEmpty()){Hub.toast("Сначала подключите компьютер в разделе «Устройства»");return}
    val last=Prefs.lastPc()
    if(pcs.size==1 && last!=null){Hub.wake(last);return}
    AlertDialog.Builder(act).setTitle("Какой компьютер включить?")
        .setItems(pcs.map{it.displayLabel()}.toTypedArray()){_,index->
            val chosen=Prefs.pcById(pcs[index].fingerprint)
            if(chosen==null)Hub.toast("Компьютер изменился. Откройте раздел «Устройства»") else Hub.wake(chosen)
        }.setNegativeButton("Отмена",null).show()
}

/** Stable destination IDs keep personalization independent from translated labels and page classes. */
object Destinations {
    data class Item(val id:String,val title:String,val detail:String,val icon:Int,val group:String,val module:String?=null)
    val all=listOf(
        Item("remote","Тачпад","Мышь и перетаскивание",R.drawable.ic_touchpad,"control","remote"),
        Item("keyboard","Клавиатура","Текст и сочетания клавиш",R.drawable.ic_keyboard,"control","remote"),
        Item("media","Мультимедиа","Воспроизведение и громкость",R.drawable.ic_play,"control","remote"),
        Item("audio","Микшер","Приложения и устройства звука",R.drawable.ic_volume,"control","audio"),
        Item("screen","Экран ПК","Просмотр и управление",R.drawable.ic_display,"control","screen"),
        Item("youtube","YouTube","Поиск и управление видео",R.drawable.ic_play,"control","youtube"),
        Item("presenter","Презентации","Переключение слайдов",R.drawable.ic_presenter,"control","remote"),
        Item("bluetooth","Геймпад и Bluetooth","Беспроводной пульт",R.drawable.ic_remote,"control","bluetooth"),
        Item("shortcuts","Горячие клавиши","Свои кнопки и справочник",R.drawable.ic_tools,"control","tools"),
        Item("files","Файлы ПК","Папки и документы",R.drawable.ic_folder,"files"),
        Item("nearby","Телефон ↔ телефон","Передача рядом без интернета",R.drawable.ic_send,"files","nearby"),
        Item("transfers","Очередь передач","Прогресс и история",R.drawable.ic_download,"files"),
        Item("clipboard","Буфер обмена","Текст между устройствами",R.drawable.ic_copy,"files"),
        Item("draft","Черновик","Отдельный текст для каждого ПК",R.drawable.ic_keyboard,"files"),
        Item("clip.send","Отправить буфер","Телефон → ПК",R.drawable.ic_upload,"quick"),
        Item("clip.get","Получить буфер","ПК → телефон",R.drawable.ic_download,"quick"),
        Item("wake","Включить ПК","Wake-on-LAN",R.drawable.ic_wake,"quick"),
        Item("shutdown","Выключить ПК","С подтверждением",R.drawable.ic_power,"quick"),
        Item("shutdown.timer","Таймер выключения","Интервал или время ПК",R.drawable.ic_timer,"quick"),
        Item("lock","Заблокировать ПК","Экран блокировки Windows",R.drawable.ic_device,"quick"),
        Item("automation","Автоматизации","События, условия и действия",R.drawable.ic_automation,"scenario","automation"),
        Item("profiles","Профили ПК","Игровой, ночной и свои наборы",R.drawable.ic_tune,"module","profiles"),
        Item("macros","Макросы","Последовательности клавиш",R.drawable.ic_tools,"scenario","automation"),
        Item("notifications","Уведомления","Зеркалирование на ПК",R.drawable.ic_bell,"module","notifications"),
        Item("communications","SMS и звонки","Сообщения и контакты",R.drawable.ic_chat,"module","communications"),
        Item("gallery","Галерея телефона","Фото и видео на ПК",R.drawable.ic_folder,"module","gallery"),
        Item("apps","Программы","Запуск установленных приложений",R.drawable.ic_tools,"module","apps"),
        Item("processes","Процессы","Список и завершение",R.drawable.ic_process,"module","apps"),
        Item("desktop","Состояние ПК","Окна, мониторы и датчики",R.drawable.ic_display,"module","desktop"),
        Item("power","Питание","Выключение и таймер",R.drawable.ic_power,"control"),
        Item("tablet","Второй экран","Рабочий стол Windows на планшете",R.drawable.ic_second_display,"module","tablet"),
        Item("camera","Веб-камера","Телефон как камера ПК",R.drawable.ic_camera,"module","camera"),
        Item("microphone","Микрофон","Голос и Push-to-Talk",R.drawable.ic_mic,"module","microphone"),
        Item("mirror","Экран телефона","scrcpy: USB и Wi-Fi",R.drawable.ic_screen,"module","mirror"))
    fun available(act:MainActivity)=all.filter{it.module==null||Modules.available(act,it.module)}
    fun open(act:MainActivity,id:String){
        val item=all.find{it.id==id}?:return
        if(item.module!=null&&!Modules.allow(act,item.module))return
        act.window.decorView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        fun online(permission:String,run:()->Unit){if(Hub.state!=Hub.State.ONLINE)Hub.toast("Подключите компьютер")else if(!Hub.can(permission))Hub.toast("Разрешите действие в настройках ПК")else run()}
        when(id){
            "shutdown.timer"->act.openUtility(PowerTimerPage(act))
            "keyboard"->act.openUtility(RemotePage(act).apply{openSection(0)})
            "media"->act.openUtility(RemotePage(act).apply{openSection(1)})
            "presenter"->act.openUtility(RemotePage(act).apply{openSection(2)})
            "shortcuts"->act.openUtility(ToolsPage(act))
            "apps"->act.openUtility(ToolsPage(act).apply{openSection(1)})
            "processes"->act.openUtility(ToolsPage(act).apply{openSection(2)})
            "power"->act.openUtility(ToolsPage(act).apply{openSection(3)})
            "macros"->act.openUtility(MacroPage(act))
            "files"->act.openUtility(FilesPage(act))
            "transfers"->act.openUtility(FilesPage(act).apply{openTransfers()})
            "clipboard"->act.openUtility(FilesPage(act).apply{openClipboard()})
            "draft"->{
                val pc=Prefs.clipboardTarget(Hub.connectedId)
                if (pc != null) act.openUtility(ClipboardEditorPage(act,pc.first,pc.second))
                else {
                    act.openUtility(FilesPage(act).apply{openClipboard()})
                    Hub.toast("Для первого черновика подключите компьютер")
                }
            }
            "wake"->chooseWakePc(act)
            "shutdown"->online("power"){
                PowerTarget.current()?.let { act.powerConfirmation.ask(it,"shutdown","Выключить ПК?") }
            }
            "lock"->online("power"){PowerTarget.current()?.send("lock")}
            "clip.get"->online("clipboard"){Hub.requestCurrentClipboard()}
            "clip.send"->online("clipboard"){Hub.sendCurrentClipboard()}
            else->Modules.open(act,id)
        }
        DashboardPrefs.recent(act,id)
    }
}

object DashboardPrefs {
    const val MAX_FAVORITES = 12
    private fun store(ctx:Context)=ctx.getSharedPreferences("dashboard-v2",Context.MODE_PRIVATE)
    private fun read(ctx:Context,key:String,defaults:List<String>):List<String>{
        val raw=store(ctx).getString(key,null)?:return defaults
        return runCatching{val a=JSONArray(raw);(0 until a.length()).map{a.getString(it)}.distinct()}.getOrDefault(defaults)
    }
    fun favorites(ctx:Context)=read(ctx,"favorites",listOf("wake","shutdown","clip.send","clip.get")).filter{id->Destinations.all.any{it.id==id}}
    fun favorites(ctx:Context,ids:List<String>){store(ctx).edit().putString("favorites",JSONArray(ids.distinct().take(MAX_FAVORITES)).toString()).apply()}
    fun setFavorite(ctx: Context, id: String, add: Boolean): Boolean {
        val ids = favorites(ctx)
        if (add && id !in ids && ids.size >= MAX_FAVORITES) {
            Hub.toast("В избранном уже $MAX_FAVORITES действий. Сначала уберите одно.")
            return false
        }
        favorites(ctx, if (add) ids + id else ids - id)
        return true
    }

    fun moveFavorite(ctx: Context, id: String, target: String): Boolean {
        val list = favorites(ctx).toMutableList()
        val from = list.indexOf(id)
        val to = list.indexOf(target)
        if (from < 0 || to < 0 || from == to) return false
        // The destination is the original slot, also when dragging one place down.
        list.add(to, list.removeAt(from))
        favorites(ctx, list)
        return true
    }
    fun recent(ctx:Context,id:String){store(ctx).edit().putString("recent",JSONArray((listOf(id)+recent(ctx)).distinct().take(5)).toString()).apply()}
    fun recent(ctx:Context)=read(ctx,"recent",emptyList())
    fun compact(ctx:Context)=store(ctx).getBoolean("compact",false)
    fun compact(ctx:Context,value:Boolean){store(ctx).edit().putBoolean("compact",value).apply()}
    fun reset(ctx:Context){store(ctx).edit().clear().apply()}
    fun nav(ctx:Context):List<Int>{val ids=read(ctx,"navigation",listOf("0","1","2","3","4")).mapNotNull{it.toIntOrNull()}.filter{it in 0..4};return (ids+(0..4)).distinct()}
    fun nav(ctx:Context,ids:List<Int>){store(ctx).edit().putString("navigation",JSONArray(ids).toString()).apply()}
}

/** Avoid spending most of a short landscape viewport on headings. */
private fun groupHeading(act: MainActivity, title: String, subtitle: String): View =
    if (act.resources.configuration.screenHeightDp < 440)
        tv(act, title, 19f, T.text, true).apply { setPadding(0,0,0,act.dp(10)) }
    else pageHeading(act, title, subtitle)

/** Grouped landing pages keep working utilities reachable in one more tap. */
class ControlPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    override fun onShow(){body.removeAllViews();body.addView(groupHeading(act,"Управление","Пульт, звук и изображение"));destinationGrid(act,body,Destinations.available(act).filter{it.group=="control"})}
}
class ModuleHubPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    override fun onShow(){body.removeAllViews();body.addView(groupHeading(act,"Модули","Инструменты компьютера и телефона"))
        body.addView(actionRow(act,"Менеджер модулей","Включение и разрешения"){act.openUtility(ModulesPage(act))},lp(b=16,ctx=act))
        destinationGrid(act,body,Destinations.available(act).filter{it.group=="module"})}
}
class ScenarioHubPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    override fun onShow(){body.removeAllViews();body.addView(groupHeading(act,"Сценарии","Действия одной кнопкой"));destinationGrid(act,body,Destinations.available(act).filter{it.group=="scenario"})}
}

internal fun dashboardIcon(act: MainActivity, resource: Int, tint: Int = T.accent) = ImageView(act).apply {
    setImageResource(resource)
    imageTintList = android.content.res.ColorStateList.valueOf(tint)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun destinationTile(
    act: MainActivity, item: Destinations.Item, horizontal: Boolean,
    compact: Boolean, starred: Boolean, onChange: () -> Unit
): View {
    val tile = if (horizontal) hbox(act, 12) else vbox(act, if (compact) 12 else 14)
    val symbol = dashboardIcon(act, item.icon)
    val star = if (starred) dashboardIcon(act, R.drawable.ic_favorite) else null
    val caption = vbox(act)
    caption.addView(tv(act, item.title, 16f, T.text, true))
    if (!compact) caption.addView(muted(act, item.detail, 12f), lp(t = 3, ctx = act))
    if (horizontal) {
        tile.minimumHeight = act.dp(if (compact) 54 else 72)
        tile.addView(symbol, lp(act.dp(24), act.dp(24), r = 12, ctx = act))
        tile.addView(caption, lp(0, weight = 1f))
        val end = star ?: dashboardIcon(act, R.drawable.ic_chevron, T.muted)
        tile.addView(end, lp(act.dp(18), act.dp(18), l = 6, ctx = act))
    } else {
        tile.minimumHeight = act.dp(if (compact) 86 else 110)
        val top = hbox(act)
        top.addView(symbol, lp(act.dp(24), act.dp(24)))
        if (star != null) {
            top.addView(View(act), lp(0, 0, 1f))
            top.addView(star, lp(act.dp(16), act.dp(16)))
        }
        tile.addView(top, lp(b = if (compact) 6 else 9, ctx = act))
        tile.addView(caption)
    }
    tile.background = ripple(roundBg(T.panel, if (horizontal) 16 else 20, act, T.line, 1))
    tile.isFocusable = true
    tile.contentDescription = item.title + ", " + item.detail + if (starred) ", в избранном" else ""
    val recipient = Hub.conn
    val pc = Hub.connectedId
    tile.setOnClickListener {
        // A queued tap on an old home card must not follow a change of recipient.
        if (item.group=="quick" && item.id != "wake" && (Hub.conn !== recipient || Hub.connectedId != pc)) return@setOnClickListener
        if (tile.isShown) Destinations.open(act, item.id)
    }
    tile.setOnLongClickListener {
        val selected = item.id in DashboardPrefs.favorites(act)
        val action = if (selected) "Убрать из избранного" else "В избранное"
        AlertDialog.Builder(act).setTitle(item.title).setItems(arrayOf(action, "Настроить главную")) { _, choice ->
            if (choice == 1) act.openUtility(DashboardEditorPage(act))
            else if (DashboardPrefs.setFavorite(act, item.id, !selected)) {
                onChange()
                Hub.toast(if (selected) "Убрано из избранного" else "Добавлено в избранное")
            }
        }.show()
        true
    }
    return tile
}

fun destinationGrid(
    act: MainActivity, body: LinearLayout, items: List<Destinations.Item>,
    home: Boolean = false, onChange: (() -> Unit)? = null,
    span: Int = act.resources.configuration.screenWidthDp - 32
) {
    if (items.isEmpty()) return
    val config = act.resources.configuration
    val compact = DashboardPrefs.compact(act)
    val columns = ((span + 10) / (148f * config.fontScale.coerceAtLeast(1f))).toInt()
        .coerceIn(1, if (span >= 660 && (!home || items.size > 4)) 3 else 2)
    val horizontal = columns == 1 || span / columns >= 250 * config.fontScale
    val grid = vbox(act)
    fun populate() {
        grid.removeAllViews()
        val selected = if (home) emptyList() else DashboardPrefs.favorites(act)
        items.chunked(columns).forEach { group ->
            val row = hbox(act)
            row.isBaselineAligned = false
            // Reserve missing columns without a zero-height sibling. LinearLayout
            // otherwise uses that sibling's height for the last, incomplete row.
            row.weightSum = columns.toFloat()
            row.setPadding(0, 0, (columns - group.size) * act.dp(10), 0)
            group.forEachIndexed { index, item ->
                val right = if (index < group.lastIndex) 10 else 0
                val tile = destinationTile(act, item, horizontal, compact, item.id in selected) {
                    if (onChange != null) onChange() else populate()
                }
                row.addView(tile, lp(0, -1, 1f, r = right, ctx = act))
            }
            grid.addView(row, lp(b = if (horizontal || compact) 8 else 10, ctx = act))
        }
    }
    populate()
    body.addView(grid)
}

class DashboardEditorPage(act: MainActivity) : Page(act) {
    private val body = vbox(act, 16)
    override val root: View = ScrollView(act).apply {
        val width = if (resources.configuration.screenWidthDp > 700) act.dp(664) else -1
        addView(body, FrameLayout.LayoutParams(width, -2, Gravity.CENTER_HORIZONTAL))
    }
    override fun onShow() = render()

    private fun edit(item: Destinations.Item) {
        val ids = DashboardPrefs.favorites(act)
        val index = ids.indexOf(item.id)
        if (index < 0) return
        val options = mutableListOf<Pair<String, String?>>()
        ids.getOrNull(index - 1)?.let { options.add("Выше" to it) }
        ids.getOrNull(index + 1)?.let { options.add("Ниже" to it) }
        options.add("Убрать из избранного" to null)
        AlertDialog.Builder(act).setTitle(item.title)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                val target = options[which].second
                if (target == null) DashboardPrefs.setFavorite(act, item.id, false)
                else DashboardPrefs.moveFavorite(act, item.id, target)
                render()
            }.show()
    }

    private fun favoriteRow(item: Destinations.Item, index: Int, available: Boolean): View {
        val row = hbox(act, 12)
        row.minimumHeight = act.dp(56)
        val normal = ripple(roundBg(T.panel, 16, act, T.line, 1))
        row.background = normal
        row.isFocusable = true
        row.addView(dashboardIcon(act, item.icon, if (available) T.accent else T.muted),
            lp(act.dp(24), act.dp(24), r = 12, ctx = act))
        val caption = vbox(act)
        caption.addView(tv(act, item.title, 15f, T.text, true))
        if (!available) caption.addView(muted(act, "Скрыто до включения модуля", 12f))
        row.addView(caption, lp(0, weight = 1f))
        row.addView(dashboardIcon(act, R.drawable.ic_grip, T.muted), lp(act.dp(22), act.dp(22), l = 8, ctx = act))
        row.contentDescription = "${index + 1}. ${item.title}" + if (available) "" else ", скрыто"
        row.setOnClickListener { edit(item) }
        row.setOnLongClickListener {
            row.startDragAndDrop(ClipData.newPlainText("PocketLink favorite", item.id),
                View.DragShadowBuilder(row), item.id, 0)
        }
        row.setOnDragListener { _, event ->
            val from = event.localState as? String ?: return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> return@setOnDragListener from in DashboardPrefs.favorites(act)
                DragEvent.ACTION_DRAG_ENTERED -> if (from != item.id)
                    row.background = roundBg(T.accentSoft, 16, act, T.accent, 1)
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> row.background = normal
                DragEvent.ACTION_DROP -> {
                    row.background = normal
                    if (DashboardPrefs.moveFavorite(act, from, item.id)) {
                        row.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        row.post { render() }
                    }
                }
            }
            true
        }
        return row
    }

    private fun editNavigation() {
        val names = listOf("Главная", "Управление", "Файлы", "Сценарии", "Модули")
        val saved = DashboardPrefs.nav(act)
        val order = saved.filter { it != 3 || Modules.enabled(act, "automation") }.toMutableList()
        val list = vbox(act, 12)
        fun refresh() {
            list.removeAllViews()
            order.forEachIndexed { index, id ->
                val row = hbox(act)
                row.addView(tv(act, names[id], 15f, T.text, true), lp(0, weight = 1f))
                for (offset in listOf(-1, 1)) {
                    val target = index + offset
                    val button = iconBtn(act, R.drawable.ic_chevron, 48, T.accent, T.accentSoft) {
                        java.util.Collections.swap(order, index, target)
                        refresh()
                    }
                    button.rotation = if (offset < 0) -90f else 90f
                    button.contentDescription = names[id] + if (offset < 0) ", выше" else ", ниже"
                    if (target !in order.indices) button.visibility = View.INVISIBLE
                    row.addView(button, lp(act.dp(48), act.dp(48), l = 6, ctx = act))
                }
                list.addView(row, lp(b = 6, ctx = act))
            }
        }
        refresh()
        AlertDialog.Builder(act).setTitle("Порядок разделов")
            .setView(ScrollView(act).apply { addView(list) })
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Готово") { _, _ ->
                // Keep the slot of a hidden module if it is enabled again later.
                val visible = order.iterator()
                DashboardPrefs.nav(act, saved.map { if (it in order) visible.next() else it })
                act.refreshNavigation()
            }.show()
    }

    private fun render() {
        body.removeAllViews()
        body.addView(pageHeading(act, "Моя главная"))
        body.addView(switchRow(act, "Компактные карточки", "Без описаний под названиями",
            DashboardPrefs.compact(act), toggleOnRow = true) {
            DashboardPrefs.compact(act, it)
        })
        val favorites = DashboardPrefs.favorites(act)
        val header = hbox(act)
        header.addView(tv(act, "Избранное", 18f, T.text, true), lp(0, weight = 1f))
        header.addView(muted(act, "${favorites.size} из ${DashboardPrefs.MAX_FAVORITES}"), lp(-2))
        body.addView(header, lp(t = 18, b = 6, ctx = act))
        val available = Destinations.available(act).associateBy { it.id }
        if (favorites.isNotEmpty()) {
            body.addView(muted(act, "Перетащите строку или нажмите на неё, чтобы изменить порядок или убрать действие."),
                lp(b = 12, ctx = act))
        }
        favorites.forEachIndexed { index, id ->
            val item = Destinations.all.first { it.id == id }
            body.addView(favoriteRow(item, index, id in available), lp(b = 8, ctx = act))
        }
        val choices = available.values.filter { it.id !in favorites }
        if (favorites.size < DashboardPrefs.MAX_FAVORITES && choices.isNotEmpty()) {
            body.addView(btn(act, "Добавить действие", 1) {
                AlertDialog.Builder(act).setTitle("В избранное")
                    .setItems(choices.map { it.title }.toTypedArray()) { _, index ->
                        if (DashboardPrefs.setFavorite(act, choices[index].id, true)) render()
                    }.show()
            }, lp(t = 4, ctx = act))
        } else {
            body.addView(muted(act, if (favorites.size >= DashboardPrefs.MAX_FAVORITES)
                "Чтобы добавить другое действие, уберите одно из избранного." else "Все доступные действия добавлены."))
        }
        body.addView(actionRow(act, "Порядок разделов", "Расположение вкладок внизу экрана", ::editNavigation),
            lp(t = 16, ctx = act))
        body.addView(btn(act, "Стандартное расположение", 3) {
            AlertDialog.Builder(act).setTitle("Сбросить главную?")
                .setMessage("Вернём исходное избранное, размер карточек и порядок разделов. Список недавних действий очистится.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Сбросить") { _, _ ->
                    DashboardPrefs.reset(act)
                    act.refreshNavigation()
                    render()
                }.show()
        }, lp(t = 12, ctx = act))
    }
}
