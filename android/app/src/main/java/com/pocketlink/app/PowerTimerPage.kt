package com.pocketlink.app

import android.app.AlertDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

internal class PowerTimerPage(act: MainActivity, initialMinutes: Int? = null) : Page(act) {
    private val target = Hub.connectedId ?: Prefs.lastPc()?.fingerprint.orEmpty()
    private var preset = initialMinutes
    private var owner: PowerTarget? = null
    private var dialog: Dialog? = null
    private var visible = false
    private var blocked = false
    private var data = JSONObject()
    private var received = 0L
    private var pending = ""
    private var checking = false
    private var ticks = 0
    private val body = vbox(act,16)
    override val root: View = ScrollView(act).apply {
        val width = if (resources.configuration.screenWidthDp > 760) act.dp(760) else -1
        addView(body, FrameLayout.LayoutParams(width,-2,Gravity.CENTER_HORIZONTAL))
    }
    private val status = muted(act,"")
    private val countdown = tv(act,"",32f,T.text,true)
    private val deadline = muted(act,"")
    private val options = vbox(act)
    private val events = vbox(act)
    private val cancel = btn(act,"Отменить таймер",2) {
        if (ready() && data.optBoolean("active")) send("cancel")
    }
    private val refresh = btn(act,"Обновить состояние") {
        if (Hub.connectedId != null && Hub.connectedId != target)
            act.openUtility(PowerTimerPage(act))
        else if (available() && pending.isEmpty()) {
            blocked = false
            send("get")
        }
    }

    private val timeout = Runnable {
        if (pending.isNotEmpty())
            reset("ПК не ответил. Нажмите «Обновить состояние», чтобы проверить результат.", pause = true)
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!visible) return
            if (owner != null && !available()) reconcile()
            updateCountdown()
            if (++ticks % 5 == 0 && !blocked && pending.isEmpty() && dialog == null && available()) send("get")
            Hub.main.postDelayed(this, 1000)
        }
    }
    private fun available() = visible && Hub.supportsPowerTimer && owner?.valid() == true && owner?.id == target
    private fun ready() = available() && !blocked && (pending.isEmpty() || checking) &&
        data.has("now") && data.optString("phase") != "error"
    private fun serverNow() = data.optLong("now") + SystemClock.elapsedRealtime() - received
    private fun offset(minutes: Int) = ZoneOffset.ofTotalSeconds(minutes.coerceIn(-1080,1080) * 60)

    private fun clearPending() {
        pending = ""
        checking = false
        Hub.main.removeCallbacks(timeout)
    }

    private fun closePrompt() {
        val old = dialog
        dialog = null
        old?.dismiss()
    }

    private fun reset(message: String, pause: Boolean = false) {
        closePrompt()
        clearPending()
        preset = null
        blocked = pause
        data = JSONObject()
        status.text = message
        deadline.text = ""
        controls()
        updateCountdown()
    }

    private fun reconcile() {
        if (!visible) return
        if (available()) return
        val prev = owner
        owner = PowerTarget.current()?.takeIf { it.id == target && Hub.supportsPowerTimer }
        if (owner == null) {
            val text = when {
                Hub.connectedId == null -> "Нет связи с ПК. Отключение телефона не отменяет таймер Windows."
                Hub.connectedId != target -> "Подключён другой ПК. Его таймер нужно открыть отдельно."
                !Hub.can("power") -> "Разрешите этому устройству управлять питанием на ПК."
                else -> act.getString(R.string.timer_requires_update)
            }
            reset(text)
        } else {
            if (prev != null || blocked) reset("")
            send("get")
        }
    }

    private fun send(action: String, extra: JSONObject = JSONObject()) {
        val pc = owner ?: return
        if (!available() || (action != "get" && !ready())) return
        if (pending.isNotEmpty() && !checking) return
        // A poll in flight must never replace a user decision or retarget it.
        clearPending()
        checking = action == "get"
        pending = UUID.randomUUID().toString()
        val message = JSONObject(extra.toString()).put("t","power.timer")
            .put("action",action).put("requestId",pending)
        if (!checking) message.put("timestamp",serverNow()).put("expectedId",data.optString("id"))
        pc.link.sendJson(message)
        Hub.main.postDelayed(timeout,12000)
        if (!checking || !data.has("now")) {
            status.text = if (checking) "Проверяю таймер на ПК…" else "Жду подтверждения ПК…"
            controls()
        }
        refresh.isEnabled = false
    }

    private fun showPrompt(prompt: Dialog) {
        if (!ready()) return
        if (checking) { clearPending(); refresh.isEnabled = true }
        closePrompt()
        dialog = prompt
        prompt.setOnDismissListener { if (dialog === prompt) dialog = null }
        prompt.show()
    }

    private fun confirm(extra: JSONObject, title: String, details: String =
        "Таймер сохранится при закрытии PocketLink и отключении телефона. Несохранённые документы могут помешать выключению.") {
        if (!ready()) return
        val snapshot = data
        val replacement = snapshot.optBoolean("active")
        val text = "Компьютер «${owner?.name}»\n\n" +
            (if (replacement) "Действующий таймер будет заменён.\n\n" else "") + details
        showPrompt(AlertDialog.Builder(act).setTitle(title).setMessage(text)
            .setPositiveButton(when { replacement -> "Заменить"; extra.optString("mode") == "event" -> "Включить"; else -> "Установить" }) { sender, _ ->
                if (sender === dialog && data === snapshot && ready()) {
                    closePrompt()
                    send("set",extra)
                }
            }.setNegativeButton("Отмена",null).create())
    }

    private fun minutes(value: Int) {
        if (value in 1..1440) confirm(JSONObject().put("mode","minutes").put("minutes",value),"Выключить ПК через $value мин?")
    }

    private fun custom() {
        if (!ready()) return
        val edit = input(act,"От 1 до 1440 минут").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setText(act.getString(R.string.timer_interval_minutes, 30))
            setSelectAllOnFocus(true)
        }
        val box = vbox(act,0).apply {
            setPadding(act.dp(20),act.dp(10),act.dp(20),0)
            addView(edit)
        }
        val prompt = AlertDialog.Builder(act).setTitle("Через сколько минут?").setView(box)
            .setNegativeButton("Отмена",null).setPositiveButton("Далее",null).create()
        fun next() {
            if (dialog !== prompt || !prompt.isShowing || !ready()) return
            val value = edit.text.toString().toIntOrNull()
            if (value == null || value !in 1..1440) edit.error = "Введите от 1 до 1440 минут"
            else minutes(value)
        }
        edit.setOnEditorActionListener { _, action, event ->
            when {
                action == EditorInfo.IME_ACTION_NEXT || action == EditorInfo.IME_ACTION_DONE -> { next(); true }
                event != null && (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) -> {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) next()
                    true
                }
                else -> false
            }
        }
        prompt.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        prompt.setOnShowListener {
            prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { next() }
            edit.requestFocus()
            edit.selectAll()
        }
        showPrompt(prompt)
    }

    private fun clock() {
        if (!ready()) return
        val now = Instant.ofEpochMilli(serverNow()).atOffset(offset(data.optInt("offsetMinutes"))).plusMinutes(30)
        lateinit var picker: TimePickerDialog
        picker = TimePickerDialog(act, { _,hour,minute ->
            if (dialog === picker && ready()) {
                val time = "%02d:%02d".format(Locale.ROOT,hour,minute)
                confirm(JSONObject().put("mode","clock").put("at",time), "Выключить ПК в $time?",
                    "По часам компьютера. Если время уже прошло, выключение назначится на завтра. Таймер продолжит работу после отключения телефона.")
            }
        },now.hour,now.minute,true)
        showPrompt(picker)
    }

    private fun event(option: JSONObject) {
        if (!ready() || !option.optBoolean("ready")) return
        val delays = intArrayOf(1,3,5,10)
        showPrompt(AlertDialog.Builder(act).setTitle("Сколько минут оставить на отмену?")
            .setItems(delays.map { "$it мин" }.toTypedArray()) { sender, choice ->
                if (sender === dialog && ready()) {
                    val request = JSONObject().put("mode","event").put("event",option.optString("event"))
                        .put("sourceToken",option.optString("sourceToken")).put("graceMinutes",delays[choice])
                    confirm(request,option.optString("label"),option.optString("detail") +
                        "\n\nПосле завершения начнётся отсчёт ${delays[choice]} мин. В это время можно отменить выключение. Перезапуск PocketLink на ПК отменяет ожидание.")
                }
            }.setNegativeButton("Отмена",null).create())
    }

    init {
        val cfg = act.resources.configuration
        val usable = cfg.screenWidthDp / cfg.fontScale
        val wide = usable >= 540 && cfg.screenHeightDp < cfg.screenWidthDp
        if (wide) body.addView(pageHeading(act,"Таймер выключения"))
        else body.addView(pageHeading(act,"Таймер выключения","Отсчёт выполняется на компьютере"))
        val state = vbox(act).apply {
            addView(countdown)
            addView(deadline,lp(t=6,ctx=act))
            addView(status,lp(t=8,ctx=act))
        }
        val actions = vbox(act).apply {
            addView(cancel,lp(t=if (wide) 0 else 12,ctx=act))
            addView(refresh,lp(t=8,ctx=act))
        }
        body.addView(card(act,if (wide) 12 else 16).apply {
            if (wide) addView(hbox(act).apply {
                addView(state,lp(0,weight=1.2f,r=12,ctx=act))
                addView(actions,lp(0,weight=1f,ctx=act))
            }) else { addView(state); addView(actions) }
        })
        body.addView(options,lp(t=12,ctx=act))
        val columns = when { usable < 296 -> 1; usable >= 660 -> 4; else -> 2 }
        for (pair in listOf(15,30,60,120).chunked(columns)) {
            val row = hbox(act)
            pair.forEachIndexed { index, value ->
                row.addView(btn(act,"Через $value мин") { minutes(value) },
                    lp(0,weight=1f,r=if (index==pair.lastIndex) 0 else 6,ctx=act))
            }
            options.addView(row,lp(t=6,ctx=act))
        }
        options.addView(btn(act,"Свой интервал") { custom() },lp(t=8,ctx=act))
        options.addView(btn(act,"В определённое время ПК") { clock() },lp(t=8,ctx=act))
        body.addView(card(act,16).apply {
            addView(tv(act,"Выключить после…",20f,T.text,true))
            addView(muted(act,"Выберите уже начатое действие. Оставьте PocketLink на ПК в трее. Перезапуск отменяет ожидание."),lp(t=8,ctx=act))
            addView(events,lp(t=8,ctx=act))
        },lp(t=14,ctx=act))
        body.addView(muted(act,"Таймер работает, пока пользователь вошёл в Windows, даже при заблокированном экране. Он не будит спящий ПК и не запускает пропущенное выключение после выхода или сна."),lp(t=12,ctx=act))
    }

    private fun controls() {
        val enabled = ready()
        fun enable(view: View) {
            view.isEnabled = enabled
            if (view is ViewGroup) for (i in 0 until view.childCount) enable(view.getChildAt(i))
        }
        val other = Hub.connectedId != null && Hub.connectedId != target
        refresh.text = if (other) "Открыть таймер другого ПК" else "Обновить состояние"
        refresh.isEnabled = other || (available() && pending.isEmpty())
        refresh.visibility = if (other || available()) View.VISIBLE else View.GONE
        deadline.visibility = if (deadline.text.isNullOrBlank()) View.GONE else View.VISIBLE
        status.visibility = if (status.text.isNullOrBlank()) View.GONE else View.VISIBLE
        enable(options)
        options.alpha = if (enabled) 1f else 0.55f
        cancel.isEnabled = enabled && data.optBoolean("active")
        cancel.visibility = if (data.optBoolean("active")) View.VISIBLE else View.GONE
        events.removeAllViews()
        val list = data.optJSONArray("events") ?: return
        for (index in 0 until list.length()) {
            val option = list.optJSONObject(index) ?: continue
            events.addView(btn(act,option.optString("label")) { event(option) }.apply {
                isEnabled = enabled && option.optBoolean("ready")
                if (!isEnabled) alpha = 0.6f
            },lp(t=6,ctx=act))
            events.addView(muted(act,option.optString("detail")),lp(t=4,b=6,ctx=act))
        }
    }

    private fun updateCountdown() {
        countdown.text = when {
            data.optString("phase") == "error" -> "Не удалось проверить"
            !data.has("now") -> "Нет данных"
            data.optString("phase") == "waiting" -> "Ожидание события"
            !data.optBoolean("active") -> "Таймер выключен"
            else -> {
                val remaining = ((data.optLong("deadline")-serverNow()+999)/1000).coerceAtLeast(0)
                act.getString(R.string.timer_hms,remaining/3600,remaining/60%60,remaining%60)
            }
        }
    }

    private fun accept(value: JSONObject) {
        if (pending.isEmpty() || value.optString("requestId") != pending || !available()) return
        clearPending()
        data = JSONObject(value.toString())
        received = SystemClock.elapsedRealtime()
        ticks = 0
        status.text = value.optString("error").ifEmpty { value.optString("message") }
        deadline.text = if (value.has("deadline"))
            Instant.ofEpochMilli(value.optLong("deadline"))
                .atOffset(offset(value.optInt("deadlineOffsetMinutes",value.optInt("offsetMinutes"))))
                .format(DateTimeFormatter.ofPattern("dd.MM HH:mm")) + " · время ПК"
        else ""
        controls()
        updateCountdown()
        val selected = preset
        preset = null
        if (selected != null && ready() && value.optString("error").isBlank()) minutes(selected)
    }

    override fun onShow() {
        if (visible) { reconcile(); return }
        visible = true
        reconcile()
        Hub.main.removeCallbacks(tick)
        tick.run()
    }

    override fun onHide() {
        visible = false
        owner = null
        reset("")
        Hub.main.removeCallbacks(tick)
    }

    override fun onHub(ev: String, value: Any?) {
        if (!visible) return
        if (ev == "state" || ev == "config") { reconcile(); return }
        if (ev != "json" || value !is JSONObject || !available()) return
        when (value.optString("t")) {
            "denied" -> if (value.optString("what") == "power")
                reset("На ПК нет разрешения управлять питанием. Проверьте доступ и обновите состояние.", pause = true)
            "power.timer.changed" -> if (!blocked) {
                reset("")
                send("get")
            }
            "power.timer" -> accept(value)
        }
    }
}
