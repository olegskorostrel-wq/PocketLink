package com.pocketlink.app

import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.ImageView
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** Вкладка «Пульт»: тачпад, клавиатура, медиа и громкость, показ презентаций. */
class RemotePage(act: MainActivity) : Page(act) {
    fun openSection(index: Int) { setMode(index.coerceIn(0, 2)) }
    override val hasSettings = true
    override fun openSettings() = FunctionSettings.remote(act, ::refreshTouchpad)
    private val pad = TouchpadView(act)
    private var gesturePc: PcConnection? = null
    private var buttonPc: PcConnection? = null
    private var keyboardAllowed = false
    private var audioAllowed = false
    private val mouseKeys = mutableMapOf<Int,TextView>()
    private val panel = FrameLayout(act)
    private lateinit var scroller: ScrollView
    private val seg = Segmented(act, listOf("Клавиши", "Медиа", "Показ")) { setMode(it) }
    private var mode = 0
    internal val section: Int get() = mode
    private lateinit var editor: android.widget.EditText
    private lateinit var muteBtn: ImageView
    private var seekTracking = false
    private var recipientDialog: android.app.AlertDialog? = null
    private var recipientPermission: String? = null

    private lateinit var titleView: TextView
    private lateinit var subView: TextView
    private lateinit var playBtn: ImageView
    private lateinit var seek: VolumeSlider
    private lateinit var volText: TextView

    override val root: View = vbox(act).also { r ->
        pad.contentDescription = "Сенсорная панель мыши"
        pad.callbacks = object : TouchpadView.Callbacks {
            override fun beginGesture(): Boolean {
                gesturePc = pointerConnection()
                return gesturePc != null
            }
            override fun canContinueMotion() = gesturePc?.isConnected == true && gesturePc === Hub.conn &&
                Hub.state == Hub.State.ONLINE && Hub.can("keyboard")
            override fun onMove(dx: Int, dy: Int) { gesturePc?.move(dx, dy) }
            override fun onScroll(dx: Int, dy: Int) {
                val direction = if (Prefs.naturalScroll) 1 else -1
                gesturePc?.scroll(dx * direction, dy * direction)
            }
            override fun onButton(button: Int, down: Boolean) {
                gesturePc?.button(button, down)
                mouseKeys[button]?.isPressed = down
            }
        }
        val landscape = act.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        r.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        r.setPadding(act.dp(12), act.dp(4), act.dp(12), act.dp(8))
        val header = hbox(act)
        header.addView(tv(act, "Пульт", 22f, T.text, true), lp(0, weight = 1f))
        header.addView(btn(act, "Микшер", 3) { act.openUtility(MixerPage(act)) }.apply {
            contentDescription = "Микшер и устройства звука"
        }, lp(-2, -2))
        val mouse = hbox(act)
        fun mouseButton(name: String, button: Int) = btn(act, name) { click(button) }.apply {
            mouseKeys[button] = this
            contentDescription = "$name кнопка мыши"
            setPadding(act.dp(4), act.dp(8), act.dp(4), act.dp(8))
        }
        mouse.addView(mouseButton("Левая", 0), lp(0, weight=1f, r=6, ctx=act))
        val wheel = mouseButton(if (act.resources.configuration.fontScale > 1.2f) "СКМ" else "Колесо", 2)
        wheel.contentDescription = "Средняя кнопка мыши, колесо"
        mouse.addView(wheel, lp(0, weight=1f, r=6, ctx=act))
        mouse.addView(mouseButton("Правая", 1), lp(0, weight=1f))
        val controls = vbox(act)
        val scroll = object : ScrollView(act) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // In portrait, controls may scroll but must never consume the touchpad.
                if (!landscape && pad.visibility == VISIBLE && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                    val room = MeasureSpec.getSize(heightMeasureSpec)
                    // Keep the mouse keys and tabs at the same height when changing tools.
                    val reserve = (room - context.dp(280)).coerceIn(minOf(context.dp(110), room / 4), context.dp(220))
                    val height = minOf(context.dp(384), room - reserve)
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                } else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
            isFillViewport = !landscape
            addView(controls, FrameLayout.LayoutParams(-1, -2))
        }
        scroller = scroll
        val pointerColumn = vbox(act)
        if (landscape) {
            pointerColumn.addView(header, lp(b=8,ctx=act))
            pointerColumn.addView(pad, lp(h=0,weight=1f,b=8,ctx=act))
            pointerColumn.addView(mouse)
            r.addView(pointerColumn, lp(0, -1, 1f, r=12, ctx=act))
            r.addView(scroll, lp(0, -1, 1.25f))
        } else {
            r.addView(header, lp(b=8,ctx=act))
            r.addView(pointerColumn, lp(h=0, weight=1f))
            pointerColumn.addView(pad, lp(h=0, weight=1f, b=8, ctx=act))
            pointerColumn.addView(scroll)
            controls.addView(mouse, lp(b=8,ctx=act))
        }
        for (i in 0 until seg.view.childCount) seg.view.getChildAt(i).minimumHeight = act.dp(48)
        controls.addView(seg.view, lp(b=6,ctx=act))
        controls.addView(panel, lp(weight=if (landscape) 0f else 1f))
        buildPanels()
        setMode(1)
        var typing = false
        ViewCompat.setOnApplyWindowInsetsListener(r) { _, insets ->
            val active = insets.isVisible(WindowInsetsCompat.Type.ime()) && editor.hasFocus() && mode == 0
            if (active != typing) {
                typing = active
                val show = if (active) View.GONE else View.VISIBLE
                if (landscape) pointerColumn.visibility = show
                header.visibility = show
                mouse.visibility = show
                seg.view.visibility = show
                pad.visibility = show
                scroll.post { scroll.scrollTo(0, 0) }
            }
            insets
        }
    }

    private fun pointerConnection(): PcConnection? {
        val pc = Hub.conn
        return when {
            Hub.state != Hub.State.ONLINE || pc?.isConnected != true -> { act.pointerProblem("offline"); null }
            !Hub.can("keyboard") -> { act.pointerProblem("permission"); null }
            else -> pc
        }
    }

    private class VolumeSlider(context: android.content.Context) : SeekBar(context) {
        // In a ScrollView Android can delay startTrackingTouch until ACTION_UP.
        // A cancelled gesture must never turn into a fresh drag on a new PC.
        private var touchPc: PcConnection? = null

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touchPc = Hub.conn
            if (touchPc == null || touchPc !== Hub.conn || Hub.state != Hub.State.ONLINE ||
                touchPc?.isConnected != true || !Hub.can("audio")) {
                cancelTouch()
                return true
            }
            val handled = super.dispatchTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)
                touchPc = null
            return handled
        }

        fun cancelTouch() {
            if (touchPc == null) return
            touchPc = null
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            isPressed = false
        }
    }

    private fun cancelPanel() {
        seek.cancelTouch()
        seekTracking = false
        panel.cancelPendingInputEvents()
        panel.isPressed = false
    }

    private fun controlPc(permission: String): PcConnection? {
        val pc = Hub.conn
        return when {
            Hub.state != Hub.State.ONLINE || pc?.isConnected != true -> { Hub.toast("Нет связи с ПК"); null }
            !Hub.can(permission) -> {
                Hub.toast(if (permission == "audio") "Разрешите управление звуком на ПК" else "Разрешите ввод на ПК")
                null
            }
            else -> pc
        }
    }

    internal fun cancelPointer() {
        cancelPanel()
        // Если компьютер сменился во время удержания, отпускание адресовано прежнему.
        pad.cancelGesture()
        gesturePc = null
        mouseKeys.values.forEach {
            it.cancelPendingInputEvents()
            it.isPressed = false
        }
    }

    private fun click(b: Int) {
        val c = pointerConnection() ?: return
        mouseKeys[b]?.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        c.button(b, true); c.button(b, false)
    }

    private fun key(k: String, vararg mods: String) {
        val m = JSONArray(); mods.forEach { m.put(it) }
        controlPc("keyboard")?.sendJson(JSONObject().put("t", "key").put("k", k).put("m", m))
    }

    private fun media(cmd: String, v: Int = 0) {
        controlPc("audio")?.sendJson(JSONObject().put("t", "media").put("cmd", cmd).put("v", v))
    }

    private fun setMode(i: Int) {
        if (mode != i) { cancelPanel(); scroller.scrollTo(0, 0) }
        mode = i
        seg.select(i)
        for (c in 0 until seg.view.childCount) seg.view.getChildAt(c).isSelected = c == i
        for (c in 0 until panel.childCount) panel.getChildAt(c).visibility = if (c == i) View.VISIBLE else View.GONE
    }

    private fun chips(items: List<Triple<String, String, Array<String>>>): View {
        val grid = KeyRows(act)
        for ((label, k, mods) in items) {
            grid.addView(btn(act, label) { key(k, *mods) }.apply {
                minWidth = act.dp(48)
                textSize = 14f
                setPadding(act.dp(6), act.dp(6), act.dp(6), act.dp(6))
                if (k == "backspace") contentDescription = "Удалить предыдущий символ"
            })
        }
        return grid
    }

    /** Wrap whole keys using actual font metrics instead of partially hidden horizontal rows. */
    private class KeyRows(context: android.content.Context) : ViewGroup(context) {
        private val gap = context.dp(5)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val limit = MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST)
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var first = 0
            var y = 0
            while (first < childCount) {
                var end = first
                var used = 0
                var h = 0
                while (end < childCount) {
                    val key = getChildAt(end)
                    key.measure(limit, free)
                    val next = used + (if (end == first) 0 else gap) + key.measuredWidth
                    if (end > first && next > width) break
                    used = next
                    h = maxOf(h, key.measuredHeight)
                    end++
                }
                var remaining = width - used
                for (i in first until end) {
                    val key = getChildAt(i)
                    val extra = remaining / (end - i)
                    remaining -= extra
                    val w = key.measuredWidth + extra
                    key.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                }
                first = end
                y += h + if (end < childCount) gap else 0
            }
            setMeasuredDimension(width, resolveSize(y, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            // Every measured row, including its last key, fills the available width exactly.
            var x = 0
            var y = 0
            for (i in 0 until childCount) {
                val key = getChildAt(i)
                val end = x + key.measuredWidth
                key.layout(x, y, end, y + key.measuredHeight)
                if (end == measuredWidth) {
                    x = 0
                    y += key.measuredHeight + gap
                } else x = end + gap
            }
        }
    }

    private fun buildPanels() {
        // --- клавиши ---
        val keys = vbox(act)
        val line = hbox(act)
        val et = input(act, "Текст на ПК").apply {
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            isSaveEnabled = false
        }
        editor = et
        var recipient: String? = null
        et.doAfterTextChanged { text ->
            if (text.isNullOrEmpty()) recipient = null
            else if (recipient == null) recipient = Hub.connectedId
        }
        fun sendText() {
            val s = et.text.toString()
            if (s.isEmpty() || recipientDialog?.isShowing == true) return
            val pc = Hub.conn
            val id = Hub.connectedId
            fun queue(target: PcConnection) {
                if (target.sendText(s)) et.setText("")
                else Hub.toast("Текст не отправлен. Проверьте подключение и повторите.")
            }
            if (pc == null || id == null || Hub.state != Hub.State.ONLINE) {
                Hub.toast("Нет связи с ПК")
                return
            }
            val large = s.length > Proto.MAX_TYPED_UNITS
            if (!large && !Hub.can("keyboard")) { Hub.toast("Разрешите ввод на ПК"); return }
            if (!large && recipient == id) { queue(pc); return }

            val name = Hub.pcName.ifBlank { "подключённый компьютер" }
            val action = if (large) "clipboard" else "keyboard"
            val blocked = when {
                !large -> null
                s.length > Proto.MAX_FRAME - 16 || s.toByteArray().size > Proto.MAX_FRAME - 16 ->
                    "Этот текст не поместится и в буфер. Передайте его файлом."
                !Hub.can(action) -> "На ПК разрешите доступ к буферу обмена для этого устройства."
                else -> null
            }
            val message = if (large) buildString {
                append("Клавиатура вводит до 4096 символов за раз. ")
                if (blocked != null) append(blocked) else {
                    if (recipient != id) append("Компьютер сменился. ")
                    append("Заменить содержимое буфера на ПК «$name»?\n\nТекст останется здесь. Для вставки на ПК нажмите Ctrl+V.")
                }
            } else "Отправить набранный текст на «$name»?"
            val prompt=android.app.AlertDialog.Builder(act)
                .setTitle(if (large) "Длинный текст" else "Проверьте получателя")
                .setMessage(message)
                .setNegativeButton(if (blocked == null) "Отмена" else "Закрыть", null)
            recipientPermission = if (blocked == null) action else null
            if (blocked == null) prompt.setPositiveButton(if (large) "В буфер ПК" else "Отправить") { dialog, _ ->
                if (dialog !== recipientDialog || recipientDialog?.isShowing != true || Hub.connectedId != id || Hub.conn !== pc ||
                    Hub.state != Hub.State.ONLINE || !Hub.can(action) || s != et.text.toString()) {
                    Hub.toast("Текст не отправлен")
                } else if (large) Hub.sendClipboardManually(s) else queue(pc)
            }
            act.clearFeedback()
            recipientDialog=prompt.setOnDismissListener { closed ->
                if (recipientDialog === closed) { recipientDialog = null; recipientPermission = null }
            }.show()
        }
        et.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { sendText(); true } else false }
        line.addView(et, lp(0, weight = 1f, r = 6, ctx = act))
        line.addView(iconBtn(act, R.drawable.ic_send, 48, android.graphics.Color.WHITE, T.primary) { sendText() }.apply {
            contentDescription = "Отправить текст на ПК"
        })
        keys.addView(line, lp(t = 4, ctx = act))
        val none = arrayOf<String>()
        keys.addView(chips(listOf(
            Triple("Esc", "esc", none), Triple("Tab", "tab", none), Triple("Enter", "enter", none), Triple("⌫", "backspace", none),
            Triple("Del", "delete", none), Triple("Пробел", "space", none), Triple("Win", "win", none),
            Triple("←", "left", none), Triple("↑", "up", none), Triple("↓", "down", none), Triple("→", "right", none),
            Triple("Home", "home", none), Triple("End", "end", none), Triple("PgUp", "pageup", none), Triple("PgDn", "pagedown", none),
            Triple("Ctrl+C", "c", arrayOf("ctrl")), Triple("Ctrl+V", "v", arrayOf("ctrl")), Triple("Ctrl+X", "x", arrayOf("ctrl")),
            Triple("Ctrl+Z", "z", arrayOf("ctrl")), Triple("Ctrl+A", "a", arrayOf("ctrl")), Triple("Alt+Tab", "tab", arrayOf("alt")),
            Triple("Alt+F4", "f4", arrayOf("alt")), Triple("Win+D", "d", arrayOf("win")), Triple("F5", "f5", none), Triple("F11", "f11", none))), lp(t = 6, ctx = act))
        panel.addView(keys, FrameLayout.LayoutParams(-1, -2))

        // --- медиа ---
        val m = vbox(act)
        titleView = tv(act, "Ничего не играет", 16f, T.text, true).apply { gravity = Gravity.CENTER }
        subView = muted(act, "").apply { gravity = Gravity.CENTER }
        m.addView(titleView, lp(t = 6, ctx = act))
        m.addView(subView)
        val ctl = hbox(act).apply { gravity = Gravity.CENTER }
        ctl.addView(iconBtn(act, R.drawable.ic_prev, 48) { media("prev") }.apply { contentDescription = "Предыдущий трек" }, lp(-2, -2, r = 14, ctx = act))
        playBtn = iconBtn(act, R.drawable.ic_play, 56, android.graphics.Color.WHITE, T.primary) { media("play") }
        ctl.addView(playBtn, lp(-2, -2, r = 14, ctx = act))
        ctl.addView(iconBtn(act, R.drawable.ic_next, 48) { media("next") }.apply { contentDescription = "Следующий трек" })
        m.addView(ctl, lp(t = 8, ctx = act))
        val vol = hbox(act)
        muteBtn = iconBtn(act, R.drawable.ic_volume, 48) { media("mute") }.apply { contentDescription = "Переключить звук ПК" }
        vol.addView(muteBtn, lp(-2, -2, r = 6, ctx = act))
        seek = VolumeSlider(act).apply {
            max = 100
            contentDescription = "Громкость ПК"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    volText.text = volText.context.getString(R.string.volume_percent, p)
                    if (fromUser) media("vol", p)
                }
                override fun onStartTrackingTouch(s: SeekBar) { seekTracking = true }
                override fun onStopTrackingTouch(s: SeekBar) { seekTracking = false }
            })
        }
        vol.addView(seek, lp(0, h = act.dp(48), weight = 1f))
        volText = muted(act, "—").apply {
            minWidth = kotlin.math.ceil(paint.measureText(act.getString(R.string.volume_percent, 100))).toInt()
            gravity = Gravity.END
        }
        vol.addView(volText)
        m.addView(vol, lp(t = 8, ctx = act))
        panel.addView(m, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))

        // --- презентация ---
        val p = vbox(act)
        val row = hbox(act)
        val slideHeight = act.dp(if (act.resources.configuration.screenHeightDp < 480) 60 else 76)
        row.addView(btn(act, "Назад") { key("left") }, lp(0, h = slideHeight, weight = 1f, r = 8, ctx = act))
        row.addView(btn(act, "Вперёд", 1) { key("right") }, lp(0, h = slideHeight, weight = 1f, ctx = act))
        p.addView(row, lp(t = 6, ctx = act))
        val row2 = KeyRows(act)
        row2.addView(btn(act, "Показ (F5)") { key("f5") })
        row2.addView(btn(act, "С текущего") { key("f5", "shift") })
        row2.addView(btn(act, "Выход") { key("esc") })
        p.addView(row2, lp(t = 8, ctx = act))
        panel.addView(p, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
    }

    private fun applyStatus() {
        val st = Hub.status.takeIf { Hub.state == Hub.State.ONLINE }
        val volume = st?.takeIf { it.has("volume") && !it.isNull("volume") && Hub.can("audio") }?.optInt("volume",0)?.coerceIn(0,100)
        val available = volume != null
        if (!available) { seek.cancelTouch(); seekTracking = false }
        seek.isEnabled = available
        muteBtn.isEnabled = available
        muteBtn.alpha = if (available) 1f else 0.45f
        val muted = st?.optBoolean("muted") == true
        muteBtn.setImageResource(if (muted) R.drawable.ic_mute else R.drawable.ic_volume)
        muteBtn.contentDescription = if (muted) "Включить звук ПК" else "Выключить звук ПК"
        if (!seekTracking) {
            seek.progress = volume ?: 0
            volText.text = if (available) act.getString(R.string.volume_percent, seek.progress) else "—"
        }
        val md = st?.optJSONObject("media")
        val playing = md?.optBoolean("playing") == true
        titleView.text = when {
            md != null -> md.optString("title").ifEmpty { "Мультимедиа" }
            st != null -> "Ничего не играет"
            else -> if (Hub.state == Hub.State.ONLINE) "Получаю данные ПК…" else "Нет связи с ПК"
        }
        subView.text = md?.optString("artist").orEmpty().ifEmpty { md?.optString("app").orEmpty() }
        subView.visibility = if (subView.text.isEmpty()) View.GONE else View.VISIBLE
        playBtn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        playBtn.contentDescription = if (playing) "Пауза" else "Воспроизвести"
    }

    override fun onHide() { cancelPointer(); recipientDialog?.dismiss(); recipientDialog = null }
    private fun refreshTouchpad() {
        pad.sensitivity = Prefs.pointerSensitivity
        pad.invalidate() // Обновить подсказку сразу после закрытия настроек.
    }
    private fun syncRecipient() {
        val online = Hub.state == Hub.State.ONLINE
        val keyboard = online && Hub.can("keyboard")
        val audio = online && Hub.can("audio")
        if (!online || buttonPc !== Hub.conn || (gesturePc != null && gesturePc !== Hub.conn) ||
            keyboard != keyboardAllowed) cancelPointer()
        else if (audio != audioAllowed) cancelPanel()
        if (!online || buttonPc !== Hub.conn || recipientPermission?.let { !Hub.can(it) } == true)
            recipientDialog?.dismiss()
        buttonPc = Hub.conn
        keyboardAllowed = keyboard
        audioAllowed = audio
    }
    override fun onShow() { syncRecipient(); refreshTouchpad(); applyStatus() }
    override fun onHub(ev: String, data: Any?) {
        if (ev == "state" || ev == "config") syncRecipient()
        if (ev == "status" || ev == "state" || ev == "config") applyStatus()
        if (ev == "state") pad.invalidate()
    }
}
