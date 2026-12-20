package com.pocketlink.app

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import org.json.JSONObject

/** A list belongs to one live session. Results replace the rows, never the active editor. */
internal class ProgramPanel(
    private val act: MainActivity,
    private val container: LinearLayout,
    private val processes: Boolean,
    private val active: () -> Boolean
) {
    private val kind = if (processes) "proc" else "apps"
    private val permission = if (processes) "processes" else "commands"
    private var owner: PcConnection? = null
    private var request: String? = null
    private var rows: List<JSONObject>? = null
    private var pendingRows = mutableListOf<JSONObject>()
    private var expected = -1
    private var error = ""
    private var dialog: AlertDialog? = null
    private val timeout = Runnable {
        if (request != null) failure("ПК не ответил. Проверьте подключение и обновите список.")
    }
    private val status = muted(act,"")
    private val result = vbox(act)
    private val refresh = iconBtn(act,R.drawable.ic_refresh,48) { reload() }.apply {
        contentDescription = if (processes) "Обновить список" else "Обновить программы"
    }
    private val clear = btn(act, "×") { clearQuery() }.apply {
        contentDescription = "Очистить поиск"
        textSize = 22f
        setPadding(0,0,0,0)
        visibility = View.GONE
    }
    private val query: android.widget.EditText = input(act,if (processes) "Название или PID" else "Найти программу").apply {
        setSingleLine()
        filters = arrayOf(android.text.InputFilter.LengthFilter(128))
        isSaveEnabled = false
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) { hideKeyboard(); true } else false
        }
        doAfterTextChanged { text ->
            clear.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
            if (active() && parent != null && !resetting) showRows()
        }
    }
    private val toolbar = hbox(act).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(query,lp(w=0,weight=1f,ctx=act))
        addView(clear,lp(w=act.dp(48),h=act.dp(48),l=6,ctx=act))
        addView(refresh,lp(w=act.dp(48),h=act.dp(48),l=6,ctx=act))
    }
    private var resetting = false
    private val words = Regex("\\s+")

    private fun allowed() = Hub.state == Hub.State.ONLINE && Hub.conn != null &&
        Modules.available(act,"apps") && Hub.can(permission)

    private fun clearQuery() { query.setText("") }
    fun editing() = query.hasFocus()

    fun hideKeyboard() {
        if (query.hasFocus()) {
            act.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(query.windowToken,0)
            query.clearFocus()
        }
    }

    private fun finishRequest() {
        Hub.main.removeCallbacks(timeout)
        request = null
        pendingRows = mutableListOf()
        expected = -1
    }

    fun reset(forgetSearch: Boolean) {
        finishRequest()
        dialog?.dismiss()
        rows = null
        error = ""
        result.removeAllViews()
        hideKeyboard()
        if (forgetSearch) {
            resetting = true
            clearQuery()
            resetting = false
            owner = null
        }
        container.removeAllViews()
    }

    fun reconcile() {
        if (owner !== Hub.conn || !allowed()) reset(true)
    }

    fun show() {
        reconcile()
        if (!allowed()) {
            container.addView(if (Hub.state != Hub.State.ONLINE || Hub.conn == null)
                emptyState(act, "Нет связи с ПК", "Подключитесь, чтобы загрузить список.", "Подключить ПК") { act.showDevices() }
            else emptyState(act, "Запрещено на ПК", "Проверьте разрешения этого телефона в разделе «Устройства» на ПК."))
            return
        }
        owner = Hub.conn
        if (toolbar.parent !== container) {
            container.removeAllViews()
            container.addView(toolbar,lp(t=4,ctx=act))
            container.addView(status,lp(l=4,r=4,t=8,b=2,ctx=act))
            container.addView(result)
        }
        if (rows == null && request == null && error.isEmpty()) reload()
    }

    private fun reload() {
        if (!active() || owner !== Hub.conn || !allowed() || request != null) return
        dialog?.dismiss()
        rows = null
        error = ""
        val id = java.util.UUID.randomUUID().toString()
        request = id
        showRows()
        Hub.main.postDelayed(timeout,15000)
        Hub.send("$kind.get","requestId" to id,"chunks" to true)
    }

    private fun failure(reason: String) {
        finishRequest()
        error = reason
        showRows()
    }

    fun onMessage(m: JSONObject) {
        if (owner == null || owner !== Hub.conn) return
        val type = m.optString("t")
        val tag = m.optString("requestId")
        if (tag.isNotEmpty() && tag != request) return
        if (type == "denied" && m.optString("what") in setOf(permission,"apps")) {
            dialog?.dismiss()
            rows = null
            failure("Проверьте разрешение на ПК в разделе «Устройства».")
            return
        }
        if (type == "$kind.error") {
            val message = m.optString("message").ifBlank { "Обновите список на телефоне." }
            if (request != null && m.optString("for") !in setOf("apps.run","proc.kill")) failure(message)
            else if (active()) Hub.toast(message)
            return
        }
        if (request == null || !allowed()) return
        if (type == "busy" && m.optString("for") == "$kind.get") {
            failure(m.optString("message").ifBlank { "ПК занят. Повторите через несколько секунд." })
            return
        }
        if (type != "$kind.list") return
        val data = m.optJSONArray(if (processes) "procs" else "apps")
        val chunked = m.has("offset") || m.has("total") || m.has("more")
        val total = if (chunked) m.optInt("total",-1) else data?.length() ?: -1
        val offset = if (chunked) m.optInt("offset",-1) else 0
        val more = m.optBoolean("more")
        val end = offset + (data?.length() ?: 0)
        if (data == null || total !in 0..8192 || offset != pendingRows.size || end > total ||
            expected != -1 && total != expected || more != (end < total) || more && data.length() == 0 ||
            chunked && tag != request) {
            failure("Список получен не полностью. Обновите его.")
            return
        }
        val items = ScenarioRules.objects(data)
        if (items.size != data.length()) { failure("Не удалось прочитать список. Обновите его."); return }
        pendingRows.addAll(items)
        expected = total
        if (more) {
            Hub.main.removeCallbacks(timeout)
            Hub.main.postDelayed(timeout,15000)
            status.text = act.getString(R.string.program_list_progress, pendingRows.size, total)
            return
        }
        rows = pendingRows
        finishRequest()
        showRows()
    }

    private fun normalize(s: String) = s.lowercase().replace('ё','е')
    private fun showRows() {
        result.removeAllViews()
        refresh.isEnabled = request == null
        refresh.alpha = if (refresh.isEnabled) 1f else .45f
        status.setTextColor(if (error.isNotEmpty()) T.danger else T.muted)
        val current = rows
        if (current == null) {
            status.text = error.ifEmpty { if (processes) "Получаю список процессов…" else "Загружаю список программ…" }
            if (error.isNotEmpty()) result.addView(btn(act,"Повторить",3) { reload() },lp(t=8,ctx=act))
            return
        }
        val tokens = normalize(query.text.toString()).trim().split(words).filter { it.isNotEmpty() }
        val filtered = if (tokens.isEmpty()) current else current.filter { row ->
            val text = normalize(if (processes) "${row.optString("n")} ${row.optString("title")} ${row.optInt("pid")}" else row.optString("n"))
            tokens.all { it in text }
        }
        status.text = when {
            current.isEmpty() -> if (processes) "Нет доступных процессов" else "На ПК не найдено программ"
            filtered.isEmpty() -> "Ничего не найдено. Измените запрос."
            tokens.isNotEmpty() -> "Найдено ${filtered.size} из ${current.size}"
            processes -> "Процессов · ${current.size}"
            else -> "Программ · ${current.size}"
        }
        val source = owner
        fun valid() = active() && current === rows && source === Hub.conn && allowed()
        var offset = 0
        fun nextBatch() {
            val end = minOf(filtered.size,offset+40)
            while (offset < end) {
                val row = filtered[offset++]
                val name = row.optString("n")
                val title = if (processes) row.optString("title").ifBlank { name } else name
                val item = vbox(act,14).apply {
                    background = ripple(roundBg(T.panel,14,act,T.line,1))
                    addView(tv(act,title,15f))
                    if (processes) addView(muted(act,"$name · PID ${row.optInt("pid")} · ${fmtSize(row.optLong("mem"))}",12f),lp(t=3,ctx=act))
                    setOnClickListener {
                        if (!valid()) return@setOnClickListener
                        if (!processes) {
                            Hub.send("apps.run","id" to row.optInt("id"),"name" to name)
                            Hub.toast("Запускаю «$name»")
                        } else confirmEnd(row,::valid)
                    }
                }
                result.addView(item,lp(t=6,ctx=act))
            }
            if (offset >= filtered.size) return
            lateinit var more: TextView
            more = btn(act, "Показать ещё · ${filtered.size-offset}", 3) {
                if (more.parent === result && valid()) { result.removeView(more); nextBatch() }
            }
            result.addView(more,lp(t=8,ctx=act))
        }
        nextBatch()
    }

    private fun confirmEnd(row: JSONObject, valid: () -> Boolean) {
        if (dialog != null) return
        val name = row.optString("n")
        val pid = row.optInt("pid")
        val start = row.optString("started")
        if (pid <= 4 || !row.optBoolean("canEnd",true) || row.has("started") && start.isEmpty()) {
            Hub.toast("Нельзя безопасно завершить этот процесс. Проверьте его на ПК.")
            return
        }
        dialog = AlertDialog.Builder(act).setTitle("$name · PID $pid")
            .setMessage("Завершить процесс и его дочерние процессы? Несохранённые данные могут пропасть.")
            .setPositiveButton("Завершить") { _, _ ->
                if (!valid()) { Hub.toast("Подключение изменилось. Обновите список процессов."); return@setPositiveButton }
                Hub.send("proc.kill", "pid" to pid, "name" to name, "started" to start)
                Hub.main.postDelayed({ if (valid()) reload() },800)
            }.setNegativeButton("Отмена",null).setOnDismissListener { dialog = null }.show()
    }
}
