package com.pocketlink.app

import android.app.AlertDialog
import android.view.View
import android.widget.ScrollView
import android.widget.SeekBar
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID

class DesktopPage(act: MainActivity) : Page(act) {
    private val body = vbox(act, 12)
    override val root: View = ScrollView(act).apply { addView(body) }

    private data class Access(val pc: PcConnection?, val keyboard: Boolean, val capture: Boolean)
    private data class Window(val id: String, val title: String)
    private var access: Access? = null
    private var shown = false
    private var controls: AlertDialog? = null
    private var brightnessDialog: AlertDialog? = null
    private var selected: Window? = null
    private var requestId: String? = null
    private var brightnessId: String? = null
    private var recording = false
    private var recordPending = false
    private var dataShown: JSONObject? = null
    private var latestSensors = emptyList<JSONObject>()
    private fun captureAllowed() = Hub.can("screen") && Hub.can("files")
    private fun accessNow() = Access(
        Hub.conn.takeIf { Hub.state == Hub.State.ONLINE && Hub.can("processes") && Modules.available(act, "desktop") },
        Hub.can("keyboard"), captureAllowed())
    private fun active(pc: PcConnection) = shown && access?.pc === pc && access == accessNow()
    private fun canAct(pc: PcConnection) = active(pc) && Hub.can("keyboard") && dataShown != null
    private fun pcName() = Hub.pcName.ifBlank { "Подключённый компьютер" }

    private val refresh = Runnable { request() }
    private val timeout = Runnable {
        if (shown && requestId != null) fail("ПК не ответил за 5 секунд. Проверьте соединение и повторите запрос.")
    }
    private val timeoutRecord = Runnable {
        if (shown && recordPending) {
            recordPending = false
            Hub.toast("ПК не подтвердил состояние записи. Проверьте подключение.")
            request()
        }
    }
    private val timeoutBrightness = Runnable {
        if (shown && brightnessId != null) {
            clearBrightness()
            Hub.toast("Мониторы не ответили. Проверьте настройку DDC/CI и повторите запрос.")
        }
    }
    private var brightnessButton: android.widget.TextView? = null
    private fun clearBrightness() {
        Hub.main.removeCallbacks(timeoutBrightness)
        brightnessId = null
        brightnessButton?.apply { isEnabled = true; text = "Яркость мониторов" }
    }
    private fun clearDialog() {
        clearBrightness()
        selected = null
        controls?.dismiss()
        controls = null
        brightnessDialog = null
    }
    private fun reset() {
        Hub.main.removeCallbacks(refresh)
        Hub.main.removeCallbacks(timeout)
        Hub.main.removeCallbacks(timeoutRecord)
        clearDialog()
        brightnessButton = null
        requestId = null
        recordPending = false
        recording = false
        dataShown = null
        latestSensors = emptyList()
    }
    private fun fail(text: String) {
        reset()
        body.removeAllViews()
        body.addView(pageHeading(act, "Окна и состояние ПК"))
        body.addView(muted(act, text))
        body.addView(btn(act, "Повторить") { if (shown && requestId == null) load() }, lp(t = 12, ctx = act))
        body.addView(btn(act, "Подключение и разрешения") { act.showSettings() }, lp(t = 8, ctx = act))
    }
    private fun load() {
        reset()
        access = accessNow()
        if (Hub.state != Hub.State.ONLINE || Hub.conn == null) {
            fail("Нет связи с ПК. Подключите компьютер, затем повторите.")
            return
        }
        if (access?.pc == null) {
            fail("На ПК запрещён доступ к окнам и процессам. Включите модуль и доступ для этого устройства в PocketLink на ПК.")
            return
        }
        body.removeAllViews()
        body.addView(pageHeading(act, "Окна и состояние ПК"))
        body.addView(muted(act, "Получаю данные · " + pcName()))
        request()
    }
    private fun request() {
        val pc = access?.pc ?: return
        if (!active(pc) || requestId != null) return
        Hub.main.removeCallbacks(refresh)
        requestId = UUID.randomUUID().toString()
        Hub.send("desktop.get", "requestId" to requestId)
        Hub.main.postDelayed(timeout, 5000)
    }
    override fun onShow() {
        if (shown) return
        shown = true
        load()
    }
    override fun onHide() { shown = false; reset(); access = null }

    override fun onHub(ev: String, data: Any?) {
        if (!shown) return
        if (ev == "state" || ev == "config" || ev == "modules") {
            if (access != accessNow()) load()
            return
        }
        val pc = access?.pc ?: return
        if (ev != "json" || data !is JSONObject || !active(pc)) return
        val type = data.optString("t")
        val tag = data.optString("requestId")
        when (type) {
            "desktop.state", "desktop.error" -> {
                if (requestId == null || tag.isNotEmpty() && tag != requestId) return
                Hub.main.removeCallbacks(timeout)
                requestId = null
                if (type == "desktop.error") {
                    fail(data.optString("message").ifBlank { "Не удалось получить список окон. Повторите запрос." })
                    return
                }
                dataShown = data
                if (data.has("recording") && !recordPending) recording = data.optBoolean("recording") && captureAllowed()
                if (selected?.let { !present(it) } == true) {
                    clearDialog()
                    Hub.toast("Окно изменилось или закрыто. Выберите его заново.")
                }
                display(data, pc)
                // Never re-arm polling until a matching snapshot actually arrives.
                Hub.main.postDelayed(refresh, 3000)
            }
            "denied" -> when (data.optString("what")) {
                "desktop", "processes" -> fail(data.optString("message").ifBlank { "Просмотр окон и процессов запрещён на ПК." })
                "keyboard" -> if (data.optString("reason").isBlank()) clearDialog()
                "screen", "files" -> if (recordPending) {
                    recordPending = false
                    Hub.main.removeCallbacks(timeoutRecord)
                    dataShown?.let { display(it, pc) }
                }
            }
            "desktop.notice" -> {
                if (data.optString("for") == "monitor.brightness.set" && brightnessDialog?.isShowing == true) clearDialog()
                Hub.toast(data.optString("message"))
            }
            "screen.record.started", "screen.record.stopped" -> {
                recording = type == "screen.record.started" && captureAllowed()
                recordPending = false
                Hub.main.removeCallbacks(timeoutRecord)
                if (!recording && data.optString("message").isNotBlank()) Hub.toast(data.optString("message"))
                dataShown?.let { display(it, pc) }
            }
            "monitor.brightness", "monitor.brightness.error", "busy" -> {
                if (type == "busy" && data.optString("for") != "monitor.brightness.get") return
                if (!canAct(pc) || brightnessId == null || tag.isNotEmpty() && tag != brightnessId) return
                clearBrightness()
                val monitors = data.optJSONArray("items")
                if (type != "monitor.brightness" || monitors == null || monitors.length() == 0) {
                    Hub.toast(data.optString("message").ifBlank { "Управление яркостью недоступно. Проверьте DDC/CI на мониторе." })
                } else showBrightness(pc, monitors)
            }
        }
    }

    private fun sensorText(sensor: JSONObject) = sensor.optString("device") + " · " + sensor.optString("name") + " — " + sensor.optDouble("value") + sensor.optString("unit")
    private fun showSensors(pc: PcConnection) {
        if (!active(pc) || latestSensors.isEmpty()) return
        clearDialog()
        val panel = vbox(act, 16)
        latestSensors.forEach { panel.addView(muted(act, sensorText(it), 14f), lp(b = 12, ctx = act)) }
        controls = AlertDialog.Builder(act).setTitle("Датчики компьютера")
            .setView(ScrollView(act).apply { addView(panel) }).setPositiveButton("Готово", null).show()
    }

    // Observe cancellation before the native SeekBar listener runs. Keep
    // normal Android dispatch for keyboard and accessibility actions.
    private class BrightnessSlider(context: android.content.Context) : SeekBar(context) {
        var cancelled = false
            private set
        override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> cancelled = false
                android.view.MotionEvent.ACTION_CANCEL -> cancelled = true
            }
            return super.dispatchTouchEvent(event)
        }
    }

    private fun showBrightness(pc: PcConnection, monitors: JSONArray) {
        clearDialog()
        val panel = vbox(act, 16)
        val dialog = AlertDialog.Builder(act).setTitle("Яркость мониторов")
            .setView(ScrollView(act).apply { addView(panel) }).setPositiveButton("Готово", null).create()
        for (index in 0 until monitors.length()) {
            val monitor = monitors.optJSONObject(index) ?: continue
            val id = monitor.optInt("id", -1)
            if (id < 0 || !monitor.has("value")) continue
            val name = monitor.optString("name").ifBlank { "Монитор " + (index + 1) }
            val level = monitor.optInt("value").coerceIn(0, 100)
            val label = tv(act, act.getString(R.string.monitor_percent, name, level), 14f)
            panel.addView(label)
            panel.addView(BrightnessSlider(act).apply {
                max = 100
                progress = level
                minimumHeight = act.dp(48)
                contentDescription = name
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    private var dragging = false
                    private var sent = level
                    private fun submit(value: Int) {
                        if (value == sent || !canAct(pc) || controls !== dialog || !dialog.isShowing) return
                        sent = value
                        val destination = monitor.optString("target")
                        if (destination.isEmpty()) Hub.send("monitor.brightness.set", "id" to id, "value" to value)
                        else Hub.send("monitor.brightness.set", "id" to id, "value" to value, "target" to destination)
                    }
                    override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                        label.text = act.getString(R.string.monitor_percent, name, value)
                        if (user && !dragging) submit(value) // DPAD / accessibility
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
                    override fun onStopTrackingTouch(bar: SeekBar) {
                        dragging = false
                        if (cancelled) bar.progress = sent else submit(bar.progress)
                    }
                })
            })
        }
        if (panel.childCount == 0) { Hub.toast("Компьютер не передал данные о мониторах."); return }
        controls = dialog
        brightnessDialog = dialog
        dialog.setOnDismissListener { if (controls === dialog) { controls = null; brightnessDialog = null } }
        dialog.show()
    }

    private fun present(w: Window): Boolean {
        val windows = dataShown?.optJSONArray("windows") ?: return false
        return (0 until windows.length()).any {
            val row = windows.optJSONObject(it)
            row?.optString("id") == w.id && row.optString("title") == w.title
        }
    }

    private fun showActions(pc: PcConnection, w: Window) {
        if (!canAct(pc) || !present(w)) return
        clearDialog()
        selected = w
        val actions = arrayOf("Открыть", "Свернуть", "Развернуть", "Восстановить", "Левая половина", "Правая половина", "Закрыть")
        val menu = AlertDialog.Builder(act).setTitle(w.title).setItems(actions) { origin, choice ->
            if (controls !== origin || !canAct(pc) || !present(w)) return@setItems
            val action = arrayOf("activate", "minimize", "maximize", "restore", "left", "right", "close")[choice]
            if (action == "close") {
                controls = AlertDialog.Builder(act).setTitle("Закрыть окно?")
                    .setMessage(pcName() + "\n\n" + w.title)
                    .setPositiveButton("Закрыть") { confirm, _ ->
                        if (controls === confirm && canAct(pc) && present(w))
                            Hub.send("desktop.act", "id" to w.id, "action" to "close", "expectedTitle" to w.title)
                    }.setNegativeButton("Отмена", null)
                    .setOnDismissListener { if (controls === it) { controls = null; selected = null } }.show()
            } else Hub.send("desktop.act", "id" to w.id, "action" to action)
        }.setOnDismissListener { if (controls === it) { controls = null; selected = null } }.create()
        controls = menu
        menu.show()
    }
    private fun gib(bytes: Long) = String.format(java.util.Locale.getDefault(), "%.1f ГБ", bytes / 1073741824.0)

    private fun display(state: JSONObject, pc: PcConnection) {
        body.removeAllViews()
        brightnessButton = null
        val wide = act.resources.configuration.let { it.screenWidthDp / it.fontScale >= 620 }
        val stats = card(act, 12)
        val windowList = vbox(act)
        val side = vbox(act)
        if (wide) {
            val row = hbox(act).apply { gravity = android.view.Gravity.TOP }
            row.addView(side, lp(0, weight = 1f, r = 12, ctx = act))
            row.addView(windowList, lp(0, weight = 1f, ctx = act))
            body.addView(row)
        } else {
            body.addView(side)
            body.addView(windowList)
        }
        side.addView(stats)
        val metrics = state.optJSONObject("metrics") ?: JSONObject()
        stats.addView(tv(act, "Состояние ПК", 18f, T.text, true))
        stats.addView(muted(act, pcName()), lp(t = 2, ctx = act))
        stats.addView(tv(act, if (metrics.isNull("cpu")) "Процессор — измеряю…" else "Процессор — " + metrics.optInt("cpu") + "%"), lp(t = 10, ctx = act))
        val total = metrics.optLong("memoryTotal")
        if (total > 0 && !metrics.isNull("memoryFree"))
            stats.addView(tv(act, "Память — " + gib(total - metrics.optLong("memoryFree").coerceIn(0L,total)) + " из " + gib(total)))
        val disks = metrics.optJSONArray("disks")
        if (disks != null) for (i in 0 until disks.length()) {
            val disk = disks.optJSONObject(i) ?: continue
            stats.addView(muted(act, disk.optString("name") + " свободно " + gib(disk.optLong("free"))))
        }
        val sensors = state.optJSONArray("sensors") ?: JSONArray()
        latestSensors = (0 until sensors.length()).mapNotNull { sensors.optJSONObject(it) }.filter {
            val value = it.optDouble("value")
            value.isFinite() && if (it.optString("unit") == "°C") value > 0 && value <= 150 else value in 0.0..100.0
        }
        val temperatures = latestSensors.filter { it.optString("unit") == "°C" }
            .groupBy { it.optString("device") }.values.map { group -> group.maxBy { it.optDouble("value") } }
        if (temperatures.isEmpty()) stats.addView(muted(act, "Температуры недоступны для этого оборудования или прав Windows", 12f))
        else temperatures.take(3).forEach { stats.addView(muted(act, sensorText(it)), lp(t = 3, ctx = act)) }
        if (latestSensors.isNotEmpty())
            stats.addView(btn(act, "Все датчики · ${latestSensors.size}", 3) { showSensors(pc) }, lp(t = 8, ctx = act))
        if (Hub.can("keyboard")) {
            val button = btn(act, "Яркость мониторов") {
                if (canAct(pc) && brightnessId == null) {
                    brightnessId = UUID.randomUUID().toString()
                    brightnessButton?.apply { isEnabled = false; text = "Опрашиваю мониторы…" }
                    Hub.send("monitor.brightness.get", "requestId" to brightnessId)
                    Hub.main.postDelayed(timeoutBrightness, 8000)
                }
            }
            if (brightnessId != null) { button.isEnabled = false; button.text = "Опрашиваю мониторы…" }
            brightnessButton = button
            side.addView(button, lp(t = 10, ctx = act))
        }
        if (captureAllowed()) {
            side.addView(btn(act, "Скриншот ПК в загрузки телефона") {
                if (active(pc) && captureAllowed() && dataShown != null) Hub.send("screen.capture", "mon" to Prefs.screenMonitor)
            }, lp(t = 6, ctx = act))
            if (recordPending) side.addView(muted(act, if (recording) "Сохраняю запись…" else "Запускаю запись…"), lp(t = 8, ctx = act))
            else {
                val stop = recording
                if (stop) side.addView(muted(act, "Идёт запись экрана ПК · до 2 минут"), lp(t = 8, ctx = act))
                side.addView(btn(act, if (stop) "Завершить запись и получить AVI" else "Записать экран ПК · до 2 минут") {
                    if (active(pc) && captureAllowed() && !recordPending && recording == stop && dataShown === state) {
                        recordPending = true
                        Hub.send(if (stop) "screen.record.stop" else "screen.record.start", "mon" to Prefs.screenMonitor)
                        Hub.main.postDelayed(timeoutRecord, 10000)
                        display(state, pc)
                    }
                }, lp(t = 6, ctx = act))
            }
        } else side.addView(muted(act, "Для снимков и записи разрешите просмотр экрана и передачу файлов на ПК."), lp(t = 8, ctx = act))
        windowList.addView(sectionTitle(act, "Окна"))
        if (!Hub.can("keyboard"))
            windowList.addView(muted(act, "Только просмотр. Для управления окнами разрешите мышь и клавиатуру на ПК."))
        val windows = state.optJSONArray("windows") ?: JSONArray()
        if (windows.length() == 0) windowList.addView(muted(act, "Нет доступных окон"))
        for (i in 0 until windows.length()) {
            val row = windows.optJSONObject(i) ?: continue
            val window = Window(row.optString("id"), row.optString("title"))
            if (window.title.isBlank()) continue
            if (!Hub.can("keyboard") || window.id.isBlank())
                windowList.addView(tv(act, window.title), lp(t = 8, ctx = act))
            else windowList.addView(btn(act, window.title) { showActions(pc, window) }, lp(t = 6, ctx = act))
        }
    }
}
