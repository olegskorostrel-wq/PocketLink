package com.pocketlink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.view.MotionEvent
import android.view.View
import android.widget.ProgressBar
import android.widget.ScrollView
import org.json.JSONObject

@SuppressLint("ClickableViewAccessibility")
class MicrophonePage(act: MainActivity) : Page(act) {
    override val hasSettings = true
    private var selected = ""
    private var chosenName = ""
    private var choosing = false
    private var routeHost: String? = null
    private var routeQuery = ""
    private var routeDialog: AlertDialog? = null
    private var cableOutput: Boolean? = null
    private val timedOut = Runnable {
        if (shown && routeQuery.isNotEmpty()) {
            choosing = false
            routeQuery = ""
            output.text = "ПК не прислал список. Нажмите «Устройство ПК», чтобы повторить."
        }
    }
    private var shown = false
    private val status = muted(act, "")
    private val output = muted(act, "Для Discord используйте VB-CABLE")
    private val received = tv(act, "", 14f, T.text, true)
    private val backgroundHint = muted(act, "")
    private val level = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        visibility = View.GONE
        contentDescription = "Уровень микрофона телефона"
    }
    private val toggle = btn(act, "Включить микрофон", 1) {
        if (PhoneMicrophoneService.status.active) PhoneMicrophoneService.stop(act)
        else requestStart(hold = false)
    }

    override fun openSettings() {
        AlertDialog.Builder(act).setTitle("Микрофон в Discord")
            .setMessage("В PocketLink на Windows откройте «Микрофон телефона» и проверьте готовность VB-CABLE. На телефоне оставьте CABLE Input. В Discord на ПК откройте «Голос и видео», выберите CABLE Output в качестве устройства ввода и запустите проверку микрофона.")
            .setPositiveButton("Понятно", null).show()
    }

    override val root: View = ScrollView(act).apply {
        addView(vbox(act, 16).apply {
            addView(pageHeading(act, "Микрофон", "Голос телефона в приложениях ПК"))
            addView(card(act, 16).apply {
                addView(status)
                addView(level, lp(t = 8, ctx = act))
                addView(received, lp(t = 8, ctx = act))
                addView(output, lp(t = 8, ctx = act))
            }, lp(b = 16, ctx = act))
            addView(actionRow(act, "Устройство ПК", "Куда PocketLink выводит звук на Windows") {
                if (PhoneMicrophoneService.status.active) {
                    status.text = "Остановите микрофон перед сменой аудиовыхода"
                } else if (Hub.state == Hub.State.ONLINE && Hub.can("microphone")) {
                    queryDevices(pick = true)
                } else renderStatus()
            }, lp(b = 16, ctx = act))
            addView(toggle, lp(b = 10, ctx = act))
            addView(backgroundHint, lp(b = 12, ctx = act))
            addView(btn(act, "Удерживай, чтобы говорить", 1) {}.apply {
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            view.parent.requestDisallowInterceptTouchEvent(true)
                            if (!PhoneMicrophoneService.status.active) requestStart(hold = true)
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            view.parent.requestDisallowInterceptTouchEvent(false)
                            PhoneMicrophoneService.stop(act, holdOnly = true)
                        }
                    }
                    true
                }
            }, lp(b = 16, ctx = act))
            addView(actionRow(act, "Как настроить Discord", "VB-CABLE и проверка входа") { openSettings() })
        })
    }

    private fun clearQuery() {
        Hub.main.removeCallbacks(timedOut)
        routeQuery = ""
        choosing = false
        routeDialog?.dismiss()
        routeDialog = null
    }

    private fun queryDevices(pick: Boolean = false) {
        clearQuery()
        val pc = Hub.connectedId
        if (routeHost != pc || !Hub.can("microphone")) {
            routeHost = pc
            selected = ""
            chosenName = ""
            cableOutput = null
        }
        if (pc == null || !Hub.can("microphone")) {
            output.text = "Выбор аудиовыхода недоступен"
            return
        }
        choosing = pick
        routeQuery = java.util.UUID.randomUUID().toString()
        output.setText(R.string.mic_check_outputs)
        Hub.send("microphone.devices", "requestId" to routeQuery)
        Hub.main.postDelayed(timedOut, 8000)
    }

    private fun renderStatus() {
        val current = PhoneMicrophoneService.status
        toggle.text = if (current.active) "Остановить микрофон" else "Включить микрофон"
        status.text = when {
            Hub.state != Hub.State.ONLINE -> "Нет связи с ПК"
            !Hub.can("microphone") -> "Разрешите микрофон для этого телефона в PocketLink на ПК"
            current.message.isNotEmpty() -> current.message
            else -> "Микрофон выключен"
        }
        received.visibility = if (current.active && current.receiver.isNotEmpty()) View.VISIBLE else View.GONE
        val live = if (current.device.isNotEmpty()) "\n${current.device}" else ""
        val reading = current.receiver + live
        if (received.text.toString() != reading) received.text = reading
        output.visibility = if (current.active && current.device.isNotEmpty()) View.GONE else View.VISIBLE
        level.progress = current.level ?: 0
        level.visibility = if (current.active && current.level != null) View.VISIBLE else View.GONE
    }

    private fun requestStart(hold: Boolean) {
        if (!shown || !Modules.enabled(act, "microphone")) return
        if (Hub.state != Hub.State.ONLINE || !Hub.can("microphone")) {
            renderStatus()
            return
        }
        if (!Features.granted(Manifest.permission.RECORD_AUDIO)) {
            val permissionConnection = Hub.conn
            act.askPerms(arrayOf(Manifest.permission.RECORD_AUDIO)) {
                root.post {
                    if (!shown || !root.isShown || permissionConnection !== Hub.conn) return@post
                    if (!Features.granted(Manifest.permission.RECORD_AUDIO)) {
                        status.text = status.context.getString(R.string.mic_denied)
                    } else if (hold) {
                        status.text = "Доступ выдан. Удерживайте кнопку, чтобы говорить."
                    } else requestStart(hold = false)
                }
            }
            return
        }
        if (routeHost != Hub.connectedId) {
            queryDevices()
            status.text = "Подключён другой ПК. Проверьте устройство и включите микрофон заново."
            return
        }
        routeDialog?.dismiss()
        choosing = false
        PhoneMicrophoneService.start(act, selected, hold)
    }

    override fun onShow() {
        shown = true
        backgroundHint.text = if (PhoneMicrophoneService.notificationVisible(act))
            "При сворачивании звук продолжит передаваться. Остановить можно из уведомления."
        else "Уведомления отключены. При сворачивании микрофон работает. Чтобы остановить, вернитесь сюда."
        renderStatus()
        queryDevices()
    }

    override fun onHide() {
        shown = false
        clearQuery()
        PhoneMicrophoneService.stop(act, holdOnly = true)
    }

    override fun onHub(ev: String, data: Any?) {
        if (!shown) return
        if (ev == "state" || ev == "config") {
            renderStatus()
            queryDevices()
        } else if (ev == "microphone.local") renderStatus()
        if (ev != "json" || data !is JSONObject) return
        if (data.optString("t") == "denied" && data.optString("what") == "microphone") {
            clearQuery()
            output.text = "Проверьте модуль микрофона и разрешение для телефона на ПК."
            return
        }
        if (data.optString("t") != "microphone.devices" || routeQuery.isEmpty() || routeHost != Hub.connectedId) return
        val reply = data.optString("requestId")
        if (reply.isNotEmpty() && reply != routeQuery) return
        Hub.main.removeCallbacks(timedOut)
        routeQuery = ""
        cableOutput = if (data.has("cableOutput")) data.optBoolean("cableOutput") else null
        val pick = choosing
        choosing = false
        if (data.has("message")) {
            output.text = data.optString("message")
            return
        }
        val items = data.optJSONArray("items") ?: return
        val devices = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
        val selectedDevice = devices.firstOrNull { it.optString("id") == selected }
            ?: devices.firstOrNull { it.optBoolean("recommended") }
        selected = selectedDevice?.optString("id").orEmpty()
        chosenName = selectedDevice?.optString("name").orEmpty()
        showRoute(selectedDevice)
        if (pick && devices.isNotEmpty()) {
            routeDialog = AlertDialog.Builder(act).setTitle("Куда передавать голос")
                .setItems(devices.map { it.optString("name") }.toTypedArray()) { _, index ->
                    if (!shown || routeHost != Hub.connectedId || PhoneMicrophoneService.status.active) return@setItems
                    val device = devices[index]
                    selected = device.optString("id")
                    chosenName = device.optString("name")
                    showRoute(device)
                }.show()
        }
    }

    private fun showRoute(device: JSONObject?) {
        output.text = when {
            device == null -> "VB-CABLE не найден. Проверьте раздел «Микрофон телефона» на ПК."
            device.optBoolean("recommended") && cableOutput == false -> "CABLE Output отключён. Включите его в устройствах ввода Windows."
            device.optBoolean("recommended") -> "$chosenName · в Discord выберите CABLE Output"
            else -> "$chosenName · звук пойдёт на этот выход. Для Discord выберите здесь CABLE Input."
        }
    }
}
