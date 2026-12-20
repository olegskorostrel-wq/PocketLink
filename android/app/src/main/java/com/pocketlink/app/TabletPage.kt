package com.pocketlink.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class TabletPage(act: MainActivity) : Page(act) {
    override val root = FrameLayout(act)
    private val prefs = act.getSharedPreferences("second-display",Context.MODE_PRIVATE)
    private var shown = false
    private var stage: TabletStage? = null
    private val camera = WebcamSession(act,
        visible = { shown && root.isShown && stage?.link === Hub.conn && stage != null },
        facing = { "front" }, display = true,
        changed = { stage?.cameraChanged() },
        problem = { stage?.cameraProblem(it) })
    private var note = ""
    private var usbChoice: AlertDialog? = null
    private var quality = prefs.getInt("quality",0).coerceIn(0,2)
    private var hz = prefs.getInt("rate",30).takeIf { it == 15 || it == 30 || it == 60 } ?: 30
    private var left = prefs.getBoolean("left",false)
    private var jpeg = prefs.getBoolean("jpeg",false)
    private val retryRotation = Runnable {
        val current = stage
        if (shown && current != null && current.link === Hub.conn && current.requested != pixels()) start(current)
    }

    private fun savedOffline() = if (Hub.state == Hub.State.OFF) Prefs.pcs() else emptyList()

    private fun issue(saved: List<SavedPc> = savedOffline()): String? = when {
        !Modules.enabled(act,"tablet") -> "Включите «Второй экран» в менеджере модулей."
        Hub.state == Hub.State.CONNECTING -> "Подключаемся к компьютеру…"
        Hub.state == Hub.State.OFF -> when {
            Hub.lastError.isNotBlank() -> Hub.lastError
            Prefs.handoffPending -> "ПК завершил сеанс, когда подключилось другое устройство. Сопряжение сохранено."
            saved.any { it.key != null } -> "Сопряжение сохранено. Подключитесь по домашней сети или через USB."
            else -> "Откройте на ПК «Устройства» и покажите QR-код. Подключите планшет к той же сети."
        }
        Hub.conn?.viaRelay == true -> "Для второго экрана подключите USB или войдите в одну сеть с ПК. Через интернет доступен обычный просмотр."
        !Hub.supportsTablet -> "Обновите PocketLink на ПК до версии с поддержкой второго экрана."
        !Hub.tabletEnabled -> "В PocketLink на ПК откройте «Модули» и включите «Второй экран»."
        !Hub.remoteModuleEnabled("tablet") -> "На ПК откройте «Второй экран» и разрешите доступ этому устройству."
        !Hub.can("screen") -> "Разрешите просмотр экрана в настройках PocketLink на ПК и в разрешениях этого устройства."
        !Hub.tabletReserved -> "На ПК откройте «Второй экран». Установите виртуальный дисплей и выделите его для планшета."
        else -> null
    }

    override fun onShow() {
        shown = true
        if (stage == null) render()
    }
    override fun onHide() {
        shown = false
        usbChoice?.dismiss()
        usbChoice = null
        stop()
    }

    override fun onHub(ev: String, data: Any?) {
        if (!shown) return
        if (stage != null) camera.onHub(ev, data)
        if (ev == "json" && data is JSONObject && data.optString("t") == "tablet.state") {
            stage?.state(data)
        }
        if (ev == "state" || ev == "config" || ev == "modules") {
            val current = stage
            if (current != null) {
                val issue = issue()
                if (Hub.conn !== current.link || issue != null) stop(issue ?: "Компьютер изменился. Подключите экран повторно.")
                else current.permissionsChanged()
            } else {
                note = ""
                render()
            }
        }
    }

    fun orientationChanged() {
        if (!shown) return
        root.removeCallbacks(retryRotation)
        if (stage == null) render()
        else root.postDelayed(retryRotation,320)
    }

    fun back(): Boolean {
        if (stage?.hideKeyboard() == true) return true
        if (stage == null) return false
        stop()
        return true
    }

    private fun pixels(): Point {
        val size = Point()
        if (Build.VERSION.SDK_INT >= 30) {
            val r = act.windowManager.currentWindowMetrics.bounds
            size.set(r.width(),r.height())
        } else @Suppress("DEPRECATION") act.windowManager.defaultDisplay.getRealSize(size)
        val horizontal = size.x >= size.y
        val longer = max(size.x,size.y).coerceAtLeast(1)
        val shorter = min(size.x,size.y)
        val w = when (quality) { 1 -> 1920; 2 -> 1280; else -> longer.coerceIn(800,2560) and -2 }
        val h = when (quality) { 1 -> 1080; 2 -> 720
            else -> (shorter * w.toDouble() / longer).roundToInt().coerceIn(480, min(2560,4096000 / w)) and -2 }
        return if (horizontal) Point(w,h) else Point(h,w)
    }

    private fun start(replace: TabletStage? = null) {
        val link = Hub.conn ?: return
        if (!shown || issue()!=null || stage!==replace || (replace != null && replace.link !== link)) return
        root.removeCallbacks(retryRotation)
        val previous = replace?.retireForResize()
        note = ""
        val next = TabletStage(act,link,pixels(),if (jpeg) 15 else hz,jpeg,left,prefs,previous,camera) { source, message ->
            if (stage === source) stop(message)
        }
        stage = next
        root.removeAllViews()
        act.setScreenImmersive(true)
        root.fill(next)
        next.requestFocus()
    }

    private fun stop(message: String = "") {
        root.removeCallbacks(retryRotation)
        val old = stage
        stage = null
        camera.close()
        old?.close()
        if (old != null) {
            root.removeAllViews()
            act.setScreenImmersive(false)
        }
        note = message
        if (shown) render()
    }

    // Do not tear down the current connection for a USB attempt which this
    // PC has already told us it will reject. Another saved PC may be ready.
    private fun usbPeers() = Prefs.pcs().filter {
        it.key != null && it.fingerprint.length == 64 &&
            (it.fingerprint != Hub.connectedId || (Hub.supportsTablet && Hub.tabletEnabled &&
                Hub.remoteModuleEnabled("tablet") && Hub.can("screen")))
    }

    private fun connectUsb() {
        val pcs = usbPeers()
        val current = pcs.firstOrNull { it.fingerprint == Hub.connectedId }
        if (pcs.isEmpty()) { act.showDevices(); return }
        if (pcs.size == 1) { Hub.connectTabletUsb(pcs.first()); return }
        val sorted = pcs.sortedByDescending { it == current }
        usbChoice = AlertDialog.Builder(act).setTitle("Какой ПК подключён кабелем?")
            .setItems(sorted.map { it.name + "  ·  " + it.host }.toTypedArray()) { _, i -> Hub.connectTabletUsb(sorted[i]) }
            .setNegativeButton("Отмена",null).show()
    }

    private fun render() {
        if (stage != null || !shown) return
        val saved = savedOffline()
        val reconnect = saved.singleOrNull()?.takeIf { it.key != null && it.fingerprint.length == 64 }
        val error = issue(saved)
        val online = Hub.state == Hub.State.ONLINE
        val usb = Hub.conn?.viaUsb == true
        val conf = act.resources.configuration
        val wide = conf.screenWidthDp >= 760 && conf.fontScale < 1.4f
        val oldY = (root.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        val body = vbox(act,16)
        body.addView(pageHeading(act,"Второй экран","Отдельный рабочий стол Windows на планшете"))
        val head = card(act,18)
        if (wide) head.addView(TabletDiagram(act,left),lp(h=act.dp(112),b=16,ctx=act))
        val caption = when {
            online -> Hub.pcName.ifBlank { "Компьютер" }
            Hub.state == Hub.State.CONNECTING -> "Подключение"
            reconnect != null -> reconnect.name.filterNot { it.isISOControl() }.trim().take(96).ifBlank { "Сохранённый ПК" }
            else -> "Подключите компьютер"
        }
        val row = hbox(act)
        row.addView(tv(act,caption,18f,T.text,true),lp(0,weight=1f))
        if (online) row.addView(tv(act,if (usb) "USB" else if (Hub.conn?.viaRelay==true) "Интернет" else "Сеть",13f,T.accent,true).apply {
            background = roundBg(T.accentSoft,13,act)
            setPadding(act.dp(12),act.dp(5),act.dp(12),act.dp(5))
        },lp(-2,l=10,ctx=act))
        head.addView(row)
        val side = if (left) "левый" else "правый"
        val drag = "Перетащите окно за $side край рабочего стола."
        val ready = when {
            !Hub.can("keyboard") -> "Только просмотр. Для ввода разрешите мышь и клавиатуру в настройках ПК."
            camera.available && PhoneCameraService.active -> "$drag Веб-камера уже включена, остановить её можно на панели."
            camera.allowed -> "$drag На панели экрана есть клавиатура и фронтальная камера."
            else -> "$drag Клавиатура и режим ввода — на панели планшета."
        }
        head.addView(tv(act,note.ifBlank { error ?: ready },14f,if (note.isNotBlank()) T.text else T.muted),lp(t=8,ctx=act))
        if (error == null) head.addView(btn(act,"Расширить рабочий стол",1) { start() },lp(t=16,ctx=act))
        else if (reconnect != null) {
            head.addView(btn(act,"Подключиться снова",1) { Hub.connectSaved(reconnect) },lp(t=14,ctx=act))
            head.addView(btn(act,"Другой компьютер",3) { act.showDevices() },lp(t=6,ctx=act))
        } else if (Hub.state == Hub.State.OFF)
            head.addView(btn(act,"Выбрать компьютер",1) { act.showDevices() },lp(t=14,ctx=act))
        val methods = vbox(act)
        if (usb) {
            methods.addView(btn(act,"Вернуться к обычной связи",3) {
                Hub.connectedId?.let(Prefs::pcById)?.let(Hub::connectSaved)
            })
        } else if (Hub.state != Hub.State.CONNECTING && usbPeers().isNotEmpty()) {
            methods.addView(btn(act,"Подключиться по USB",if (error == null) 3 else 0) { connectUsb() })
        }
        if (methods.childCount > 0) head.addView(methods,lp(t=9,ctx=act))

        val options = card(act,16)
        options.addView(tv(act,"Изображение",17f,T.text,true))
        fun choice(title: String, list: List<String>, selected: Int, change: (Int) -> Unit) {
            options.addView(muted(act,title),lp(t=13,b=6,ctx=act))
            val segment = Segmented(act,list) { i -> change(i); render() }
            segment.select(selected)
            options.addView(segment.view)
        }
        val px = pixels()
        choice("Разрешение  ·  ${px.x} × ${px.y}",listOf("Авто","1080p","720p"),quality) {
            quality = it
            prefs.edit().putInt("quality",it).apply()
        }
        if (!jpeg) choice("Кадров в секунду",listOf("15","30","60"),listOf(15,30,60).indexOf(hz)) {
            hz = listOf(15,30,60)[it]
            prefs.edit().putInt("rate",hz).apply()
        }
        choice("Планшет относительно ПК",listOf("Слева","Справа"),if (left) 0 else 1) {
            left = it == 0
            prefs.edit().putBoolean("left",left).apply()
        }
        options.addView(switchRow(act,"Совместимость JPEG",if (jpeg) "До 15 кадров/с. Трафик выше." else "Если H.264 не показывает картинку",jpeg,true) {
            jpeg = it
            prefs.edit().putBoolean("jpeg",it).apply()
            render()
        },lp(t=6,ctx=act))
        options.addView(muted(act,"Windows выберет ближайший доступный режим. Картинка сохранит пропорции.",12f))
        val help = vbox(act)
        help.addView(actionRow(act,"Первое подключение","Драйвер, доступ и кабель USB") {
            AlertDialog.Builder(act).setTitle("Настройте один раз")
                .setMessage("1. Подключите планшет к PocketLink в одной сети с ПК.\n\n2. На ПК включите модуль «Второй экран», установите указанный виртуальный дисплей и выделите его для планшета. Разрешите доступ нужному устройству.\n\n3. Для USB включите отладку по USB, подключите кабель для данных и нажмите «Подготовить USB» на ПК. Подтвердите отладку только для своего ПК. Затем выберите USB здесь. Для Wi-Fi пропустите этот шаг.\n\n4. Выберите расположение и нажмите «Расширить рабочий стол». Кнопка «Назад» завершит сеанс.")
                .setPositiveButton("Понятно",null).show()
        })
        help.addView(actionRow(act,"Просмотр экрана ПК","Показать существующий монитор без драйвера") {
            act.openUtility(ScreenPage(act))
        },lp(t=9,ctx=act))
        if (wide) {
            val grid = hbox(act).apply { gravity = Gravity.TOP }
            val col = vbox(act)
            col.addView(head)
            col.addView(help,lp(t=12,ctx=act))
            grid.addView(col,lp(0,weight=1f,r=8,ctx=act))
            grid.addView(options,lp(0,weight=1f,l=8,ctx=act))
            body.addView(grid)
        } else {
            body.addView(head)
            body.addView(options,lp(t=12,ctx=act))
            body.addView(help,lp(t=12,ctx=act))
        }
        val scroll = ScrollView(act).apply { addView(body) }
        root.removeAllViews()
        root.addView(scroll,FrameLayout.LayoutParams(if (conf.screenWidthDp>1024) act.dp(1024) else -1,-1,Gravity.CENTER_HORIZONTAL))
        if (oldY>0 && note.isBlank()) scroll.post { scroll.scrollTo(0,oldY) }
    }
}

// Vector diagram also reflects the selected edge, including left-hand layouts.
private class TabletDiagram(ctx: Context, private val left: Boolean): View(ctx) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = T.accent
        strokeWidth = 2.5f
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = T.accentSoft }
    override fun onDraw(canvas: Canvas) {
        val s = min(width/230f,height/108f)
        canvas.save()
        canvas.translate(width/2f, height/2f)
        canvas.scale(if (left) -s else s,s)
        canvas.translate(-115f,-54f)
        fun panel(a: Float,b: Float,c: Float,d: Float,r: Float) {
            canvas.drawRoundRect(a,b,c,d,r,r,fill)
            canvas.drawRoundRect(a,b,c,d,r,r,line)
        }
        panel(5f,7f,135f,85f,7f)
        panel(148f,27f,225f,85f,7f)
        panel(45f,26f,104f,68f,4f)
        canvas.drawLine(45f,36f,104f,36f,line)
        canvas.drawLine(70f,85f,70f,101f,line)
        canvas.drawLine(53f,101f,87f,101f,line)
        canvas.drawLine(180f,79f,194f,79f,line)
        canvas.drawLine(115f,54f,183f,54f,line)
        canvas.drawLine(172f,43f,183f,54f,line)
        canvas.drawLine(172f,65f,183f,54f,line)
        canvas.restore()
    }
}
