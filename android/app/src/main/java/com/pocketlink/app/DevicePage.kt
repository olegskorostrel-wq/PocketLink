package com.pocketlink.app

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.ScrollView
import androidx.core.widget.doAfterTextChanged

/** Separate the connection picker from application preferences, preserving search destinations. */
class DevicePage(act: MainActivity, internal val destination: String = "") : Page(act) {
    val showsDevices = destination == "Устройства" || destination == "Подключить новый ПК"
    private val destinations = mutableMapOf<String, View>()
    private var destinationPending = destination.isNotEmpty() && destination != "Устройства"
    private val body = vbox(act, 12)
    private var found: List<Discovery.Found> = emptyList()
    private var scanning = false
    private val expanded = mutableSetOf<String>()
    private var manualIp = ""
    private var manualPin = ""
    private var pinField: EditText? = null

    override val root: View = ScrollView(act).apply { isFillViewport = true; addView(body) }

    private var stateNote: android.widget.TextView? = null
    private var lastState: Hub.State? = null
    private var activeOnLastRender: String? = null
    override fun onShow() { render() }
    override fun onHide() { manualPin = ""; pinField?.text?.clear() }
    override fun onHub(ev: String, data: Any?) {
        if (ev != "state" && ev != "config") return
        if (showsDevices && ev == "state" && lastState == Hub.State.CONNECTING && Hub.state == lastState) {
            // Keep the keyboard and the unsent form intact across retry notifications.
            stateNote?.text = connectingNote()
            return
        }
        render()
    }
    private fun connectingNote() = Hub.lastError.ifBlank { "Проверяю доступные способы подключения…" }

    private fun scan() {
        if (scanning) return
        scanning = true
        render()
        Hub.work.execute {
            val f = Discovery.scan(1800)
            Hub.main.post { found = f; scanning = false; render() }
        }
    }

    private fun render() {
        destinations.clear()
        if (destinationPending && destination in listOf("Подключить новый ПК", "Обмен с телефоном", "Пульт и экран", "Разрешения Android")) expanded.add(destination)
        body.removeAllViews()
        if (showsDevices) {
            renderDevices()
        } else {
            renderSettings()
        }
        if (destinationPending) root.post {
            destinations[destination]?.let { target ->
                // A short rectangle only exposed the header, especially with larger text.
                root.scrollTo(0, (target.top - act.dp(4)).coerceAtLeast(0))
                destinationPending = false
            }
        }
    }

    private fun confirmForget(pc: SavedPc) {
        AlertDialog.Builder(act).setTitle(pc.name)
            .setMessage("Забыть компьютер ${pc.host} на телефоне?\nID ${pc.fingerprint.take(8)}\n\nЧтобы вернуть доступ, потребуется новое сопряжение.")
            .setPositiveButton("Забыть") { _, _ -> Hub.forget(pc); render() }
            .setNegativeButton("Отмена", null).show()
    }

    private fun renderDevices() {
        body.addView(pageHeading(act, "Устройства"))
        // --- состояние ---
        val online = Hub.state == Hub.State.ONLINE
        lastState = Hub.state
        stateNote = null
        if (online && activeOnLastRender != Hub.connectedId) manualPin = ""
        activeOnLastRender = Hub.connectedId
        val pcs = Prefs.pcs()
        val activePc = pcs.firstOrNull { it.fingerprint == Hub.connectedId }
        val others = pcs.filterNot { it === activePc }
        fun identity(pc: SavedPc) = pc.host + if (pcs.any { it !== pc && (it.host == pc.host || it.name == pc.name) })
            " · ID " + pc.fingerprint.take(8) else ""
        val st = card(act, 16)
        val head = hbox(act)
        val stColor = when (Hub.state) { Hub.State.ONLINE -> T.ok; Hub.State.CONNECTING -> T.accent; Hub.State.OFF -> T.muted }
        head.addView(View(act).apply { background = roundBg(stColor, 6, act) }, lp(act.dp(12), act.dp(12), r = 12, ctx = act))
        val titleCol = vbox(act)
        titleCol.addView(tv(act, when (Hub.state) {
            Hub.State.ONLINE -> Hub.pcName.ifEmpty { activePc?.name ?: "Подключено" }
            Hub.State.CONNECTING -> "Подключаюсь…"
            Hub.State.OFF -> "Нет связи с ПК"
        }, 17f, T.text, true))
        if (online) {
            titleCol.addView(muted(act, Hub.connectionLabel, 13f), lp(t = 2, ctx = act))
            val address = activePc?.let { identity(it) } ?: Hub.pcHost
            titleCol.addView(muted(act, listOf(address, Hub.pcOs).filter { it.isNotBlank() }.joinToString(" · "), 12f), lp(t = 2, ctx = act))
        } else if (Hub.state == Hub.State.CONNECTING) {
            stateNote = muted(act, connectingNote(), 13f)
            titleCol.addView(stateNote, lp(t = 4, ctx = act))
        } else if (Hub.lastError.isNotEmpty()) titleCol.addView(tv(act, Hub.lastError, 13f, T.danger), lp(t = 2, ctx = act))
        else titleCol.addView(muted(act, when {
            Prefs.handoffPending -> "Управление перешло на другое устройство. Чтобы вернуть его, выберите сохранённый ПК."
            pcs.isEmpty() -> "Сканируйте QR-код из PocketLink на компьютере."
            else -> "Выберите компьютер из списка."
        }, 13f), lp(t = 2, ctx = act))
        head.addView(titleCol, lp(0, weight = 1f))
        st.addView(head)
        val narrow = act.resources.configuration.run { screenWidthDp < 385 || fontScale > 1.15f }
        if (Hub.state != Hub.State.OFF) {
            val stop = btn(act, if (online) "Отключить" else "Отменить", 3) { Hub.disconnect() }.apply {
                minHeight = act.dp(44); setPadding(act.dp(12), act.dp(4), act.dp(12), act.dp(4))
            }
            if (narrow || !online) st.addView(stop, lp(t = 10, ctx = act))
            else head.addView(stop, lp(-2, -2, l = 8, ctx = act))
        }
        if (activePc != null) {
            head.addView(iconBtn(act, R.drawable.ic_more) {
                AlertDialog.Builder(act).setTitle(activePc.name)
                    .setMessage("Адрес " + activePc.host + "\nID " + activePc.fingerprint.take(8))
                    .setNeutralButton("Забыть ПК") { _, _ -> confirmForget(activePc) }
                    .setPositiveButton("Готово", null).show()
            }.apply { contentDescription = "Сопряжение с компьютером " + activePc.name }, lp(-2, -2, l = 6, ctx = act))
            st.setOnLongClickListener { confirmForget(activePc); true }
        }
        body.addView(st)

        // --- запомненные ПК ---
        if (others.isNotEmpty()) {
            body.addView(sectionTitle(act, if (activePc == null) "Мои компьютеры" else "Другие компьютеры"))
            for (pc in others) {
                val row = hbox(act, 12).apply { background = ripple(roundBg(T.panel, 14, act, T.line, 1)); isClickable = true }
                val col = vbox(act)
                col.addView(tv(act, pc.name, 15f, T.text, true))
                col.addView(muted(act, identity(pc) + (if (pc.key == null) " · нужен код" else ""), 12f))
                row.addView(col, lp(0, weight = 1f))
                row.addView(btn(act, "Включить") { Hub.wake(pc) }.apply {
                    contentDescription = "Включить компьютер ${pc.name}"
                    minHeight = act.dp(44); setPadding(act.dp(12), act.dp(4), act.dp(12), act.dp(4))
                }, lp(-2, -2, ctx = act))
                row.setOnClickListener {
                    if (pc.key == null) askPin(pc.host) else Hub.connectSaved(pc)
                }
                row.setOnLongClickListener { confirmForget(pc); true }
                row.layoutParams = lp(b = 6, ctx = act)
                body.addView(row)
            }
        }

        // --- поиск и ручное подключение ---
        val c = card(act)
        c.addView(btn(act, "Сканировать QR с ПК", 1) { act.scanPairing() }, lp(b = 8, ctx = act))
        c.addView(btn(act, if (scanning) "Ищу…" else "Найти ПК в сети") { scan() })
        for (f in found) {
            c.addView(btn(act, "${f.name}  ·  ${f.host}", 1) { askPin(f.host) }, lp(t = 8, ctx = act))
        }
        if (found.isEmpty() && !scanning) c.addView(muted(act, "ПК должен быть включён, PocketLink запущен, телефон в той же Wi‑Fi сети.", 12f).apply { setPadding(0, act.dp(8), 0, 0) })
        c.addView(muted(act, "Или вручную", 12f).apply { setPadding(0, act.dp(14), 0, act.dp(4)) })
        val ip = input(act, "IP-адрес ПК").apply {
            setSingleLine()
            setText(manualIp)
            doAfterTextChanged { manualIp = it.toString() }
        }
        val pin = input(act, "Полный код сопряжения с ПК").apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            setText(manualPin)
            doAfterTextChanged { manualPin = it.toString() }
        }
        pinField = pin
        c.addView(ip, lp(b = 6, ctx = act))
        c.addView(pin, lp(b = 8, ctx = act))
        c.addView(btn(act, "Подключиться", 1) {
            manualIp = ip.text.toString().trim(); manualPin = pin.text.toString().trim()
            if (manualIp.isEmpty()) { Hub.toast("Введи IP-адрес ПК") }
            else if (manualPin.isEmpty()) {
                if (Prefs.pcs().count { it.host == manualIp } > 1) Hub.toast("Этот адрес есть у нескольких ПК. Выберите нужный в списке «Мои компьютеры»")
                else if (Prefs.pcByHost(manualIp)?.key != null) Hub.connect(manualIp, null) else Hub.toast("Введи код сопряжения (он на ПК в окне PocketLink)")
            } else { Hub.connect(manualIp, manualPin); pin.text.clear() }
        })
        body.addView(fold("Подключить новый ПК", c, pcs.isEmpty(), "QR-код, поиск в сети, вручную"), lp(t = 8, ctx = act))

        if (pcs.any { it.key != null }) {
            body.addView(actionRow(act, "Доступ через интернет", "Подключение вне дома и режим трафика") {
                act.openUtility(RelaySettingsPage(act, activePc?.fingerprint))
            }, lp(t = 10, ctx = act))
        }
    }

    private fun renderSettings() {
        body.addView(pageHeading(act, "Настройки"))
        body.addView(actionRow(act,"Модули и главная","Включение, порядок и карточки"){act.openUtility(ModulesPage(act))},lp(b=10,ctx=act))
        body.addView(actionRow(act,"Первоначальная настройка","Повторить выбор возможностей"){SetupState.step(act,0);act.openUtility(SetupPage(act))},lp(b=10,ctx=act))
        body.addView(actionRow(act, "Мои компьютеры", "Текущее подключение, смена ПК и сопряжение") {
            act.showDevices()
        }, lp(b = 10, ctx = act))
        val colors = arrayOf("Фиолетовый", "Синий", "Зелёный", "Оранжевый", "Розовый", "Графитовый")
        val colorKeys = arrayOf("purple", "blue", "green", "orange", "pink", "graphite")
        val modes = arrayOf("Как в системе", "Светлая", "Тёмная")
        val modeKeys = arrayOf("system", "light", "dark")
        val appearance = card(act, 4)
        appearance.addView(actionRow(act, "Цвет оформления", colors[colorKeys.indexOf(Prefs.themeAccent).coerceAtLeast(0)]) {
            AlertDialog.Builder(act).setTitle("Цвет оформления").setSingleChoiceItems(colors, colorKeys.indexOf(Prefs.themeAccent)) { dialog, index ->
                Prefs.themeAccent = colorKeys[index]; Hub.sendAppearance(); dialog.dismiss(); act.recreate()
            }.setNegativeButton("Отмена", null).show()
        })
        appearance.addView(actionRow(act, "Тема", modes[modeKeys.indexOf(Prefs.themeMode).coerceAtLeast(0)]) {
            AlertDialog.Builder(act).setTitle("Тема").setSingleChoiceItems(modes, modeKeys.indexOf(Prefs.themeMode)) { dialog, index ->
                Prefs.themeMode = modeKeys[index]; Hub.sendAppearance(); dialog.dismiss(); act.recreate()
            }.setNegativeButton("Отмена", null).show()
        }, lp(t = 4, ctx = act))
        appearance.addView(switchRow(act, "Передавать оформление на ПК", "На ПК включите «Следовать теме телефона». Можно отключить в любой момент.", Prefs.syncAppearanceToPc) { Prefs.syncAppearanceToPc = it; Hub.sendAppearance() }, lp(t = 8, ctx = act))
        body.addView(sectionTitle(act, "Оформление"))
        body.addView(appearance)
        destinations["Оформление"] = appearance
        body.addView(actionRow(act, "Обновления PocketLink", "Проверка и установка новых версий") { act.openUtility(UpdatesPage(act)) }, lp(t = 8, ctx = act))
        body.addView(actionRow(act,"Доступ через интернет","WSS-посредник и параметры подключения"){act.openUtility(RelaySettingsPage(act))},lp(t=8,ctx=act))

        // --- что делиться ---
        val s = card(act, 12)
        if(Modules.enabled(act,"notifications"))s.addView(switchRow(act, "Уведомления", "Показывать на ПК, отвечать и закрывать оттуда", Prefs.shareNotifs) { Prefs.shareNotifs = it; Features.sharingChanged() })
        if(Modules.enabled(act,"communications"))s.addView(switchRow(act, "SMS", "Читать и отправлять с ПК", Prefs.shareSms) { Prefs.shareSms = it; Features.sharingChanged() })
        if(Modules.enabled(act,"communications"))s.addView(switchRow(act, "Звонки", "Принимать, сбрасывать и набирать с ПК", Prefs.shareCalls) { Prefs.shareCalls = it; Features.sharingChanged() })
        if(Modules.enabled(act,"gallery"))s.addView(switchRow(act, "Фото и видео", "Просмотр и скачивание на ПК", Prefs.sharePhotos) { Prefs.sharePhotos = it; Features.sharingChanged() })
        s.addView(switchRow(act, "Буфер обмена", "Слать на ПК само, пока приложение открыто", Prefs.clipAuto) { Prefs.clipAuto = it })
        s.addView(switchRow(act, "Автоподключение", "Держать связь с последним ПК в фоне и после перезагрузки", Prefs.autoConnect) { Prefs.autoConnect = it })
        val sharing = buildList {
            if (Modules.enabled(act,"notifications")) add("Уведомления")
            if (Modules.enabled(act,"communications")) add("SMS и звонки")
            if (Modules.enabled(act,"gallery")) add("Фото и видео")
            add("Буфер обмена")
            add("Автоподключение")
        }
        body.addView(fold("Обмен с телефоном", s, false, sharing.joinToString(" · ")), lp(t = 8, ctx = act))

        val controls = card(act, 12)
        controls.addView(switchRow(act, "Кнопки громкости", null, Prefs.pcVolumeKeys) { Prefs.pcVolumeKeys = it })
        controls.addView(actionRow(act, "Настройки тачпада", "Чувствительность, движение у края и прокрутка") {
            val box = vbox(act, 14)
            val label = tv(act, "Чувствительность", 15f)
            val slider = android.widget.SeekBar(act).apply {
                max = 275
                progress = ((Prefs.pointerSensitivity - 0.25f) * 100).toInt()
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: android.widget.SeekBar, p: Int, fromUser: Boolean) {
                        Prefs.pointerSensitivity = 0.25f + p / 100f
                        label.text = label.context.getString(R.string.sensitivity, Prefs.pointerSensitivity)
                    }
                    override fun onStartTrackingTouch(s: android.widget.SeekBar) {}
                    override fun onStopTrackingTouch(s: android.widget.SeekBar) {}
                })
            }
            box.addView(label)
            box.addView(slider)
            box.addView(FunctionSettings.edgeMotionRow(act))
            box.addView(switchRow(act, "Естественная прокрутка", "Палец вниз — содержимое вниз", Prefs.naturalScroll) { Prefs.naturalScroll = it })
            AlertDialog.Builder(act).setTitle("Тачпад")
                .setView(android.widget.ScrollView(act).apply { addView(box) })
                .setPositiveButton("Готово", null).show()
        }, lp(t = 8, ctx = act))
        controls.addView(actionRow(act, "Качество экрана ПК", "Чёткость и скорость трансляции") {
            val options = arrayOf("Экономный · 1280 px, 8 кадров/с", "Чёткий текст · 1920 px, 12 кадров/с", "Максимальная детализация · 2560 px, 15 кадров/с", "Плавность · 1280 px, до 30 кадров/с")
            AlertDialog.Builder(act).setTitle("Качество экрана")
                .setItems(options) { _, index ->
                    Prefs.screenWidth = intArrayOf(1280, 1920, 2560, 1280)[index]
                    Prefs.screenQuality = intArrayOf(60, 80, 88, 75)[index]
                    Prefs.screenFps = intArrayOf(8, 12, 15, 30)[index]
                    Hub.toast("Применится при следующем запуске экрана")
                }.show()
        }, lp(t = 8, ctx = act))
        controls.addView(switchRow(act, "Касания управляют ПК", "Выключи для просмотра без случайных кликов", Prefs.screenControl) { Prefs.screenControl = it })
        body.addView(fold("Пульт и экран", controls, false, "Кнопки громкости, тачпад и качество экрана"), lp(t = 8, ctx = act))

        // --- права ---
        val p = card(act, 12)
        if(Modules.enabled(act,"notifications")||Automation.needsNotifications())p.addView(permRow("Доступ к уведомлениям", Features.hasNotifAccess()) {
            act.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        fun permissions(title:String, required:Array<String>, limited:String?=null) {
            val missing=required.filterNot(Features::granted)
            p.addView(permRow(title, missing.isEmpty(), limited ?: if(missing.size < required.size) "Частичный доступ" else null) {
                act.askPerms(missing.toTypedArray()) { resetFeatures() }
            })
        }
        if(Modules.enabled(act,"communications")) {
            permissions("SMS и контакты",arrayOf(Manifest.permission.READ_SMS,Manifest.permission.SEND_SMS,Manifest.permission.READ_CONTACTS),
                if(Features.hasSms() && !Features.granted(Manifest.permission.SEND_SMS)) "Только чтение SMS" else null)
            permissions("Звонки",arrayOf(Manifest.permission.READ_PHONE_STATE,Manifest.permission.READ_CALL_LOG,
                Manifest.permission.ANSWER_PHONE_CALLS,Manifest.permission.CALL_PHONE))
        }
        if(Modules.enabled(act,"gallery")) {
            val images=Build.VERSION.SDK_INT < 33 || Features.granted(Manifest.permission.READ_MEDIA_IMAGES)
            val videos=Build.VERSION.SDK_INT < 33 || Features.granted(Manifest.permission.READ_MEDIA_VIDEO)
            val full=if(Build.VERSION.SDK_INT>=33)images && videos else Features.hasPhotos()
            val status=when {
                full -> null
                Build.VERSION.SDK_INT>=34 && Features.granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> "Только выбранные файлы"
                images && !videos -> "Только фото"
                videos && !images -> "Только видео"
                else -> null
            }
            p.addView(permRow("Фото и видео", full, status) {
                act.askPerms(if (Build.VERSION.SDK_INT >= 34) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) else if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)) { resetFeatures() }
            })
        }
        if (Build.VERSION.SDK_INT >= 33) {
            p.addView(permRow("Показ уведомлений приложения", Features.granted(Manifest.permission.POST_NOTIFICATIONS)) {
                act.askPerms(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) { render() }
            })
        }
        val pm = act.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager
        p.addView(permRow("Работа в фоне без ограничений", pm.isIgnoringBatteryOptimizations(act.packageName)) {
            try {
                act.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + act.packageName)))
            } catch (_: Exception) { act.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        })
        body.addView(fold("Разрешения Android", p, false, "Доступы и работа в фоне"), lp(t = 8, ctx = act))

        // --- прочее ---
        val o = card(act)
        o.addView(tv(act, "Имя: ${Prefs.deviceName}", 15f))
        o.addView(btn(act, "Изменить имя") {
            val e = EditText(act).apply { setText(Prefs.deviceName); setSingleLine() }
            AlertDialog.Builder(act).setTitle("Имя телефона").setView(e)
                .setPositiveButton("Сохранить") { _, _ -> if (e.text.isNotBlank()) { Prefs.deviceName = e.text.toString(); render() } }
                .setNegativeButton("Отмена", null).show()
        }, lp(t = 8, ctx = act))
        o.addView(muted(act, "Плитка «Буфер на ПК» добавляется в шторку быстрых настроек (изменить → найти PocketLink).", 12f).apply { setPadding(0, act.dp(10), 0, 0) })
        body.addView(fold("Этот телефон", o, false, "Имя и плитка быстрых настроек"), lp(t = 8, ctx = act))
    }

    private fun fold(title: String, content: View, defaultOpen: Boolean = false, subtitle: String? = null): View {
        val box = vbox(act)
        destinations[title] = box
        val open = if (expanded.contains("!" + title)) false else defaultOpen || expanded.contains(title)
        content.visibility = if (open) View.VISIBLE else View.GONE
        val chevron = tv(act, "›", 24f, T.muted).apply { rotation = if (open) 90f else 0f }
        val header = hbox(act, 14).apply {
            minimumHeight = act.dp(58)
            background = ripple(roundBg(T.panel, 16, act, T.line, 1))
            isClickable = true
            contentDescription = title
            val col = vbox(act)
            col.addView(tv(act, title, 15f, T.text, true))
            if (subtitle != null) col.addView(muted(act, subtitle, 12f), lp(t = 2, ctx = act))
            addView(col, lp(0, weight = 1f, r = 8, ctx = act))
            addView(chevron)
            setOnClickListener {
                val next = content.visibility != View.VISIBLE
                content.visibility = if (next) View.VISIBLE else View.GONE
                if (next) { expanded.add(title); expanded.remove("!" + title) }
                else { expanded.remove(title); expanded.add("!" + title) }
                chevron.rotation = if (next) 90f else 0f
            }
        }
        box.addView(header)
        box.addView(content, lp(t = 8, ctx = act))
        return box
    }

    private fun permRow(title: String, ok: Boolean, partial:String?=null, onClick: () -> Unit): View {
        val r = hbox(act).apply { setPadding(0, act.dp(6), 0, act.dp(6)) }
        val label=vbox(act)
        label.addView(tv(act, title, 14f))
        if (!ok && partial!=null) label.addView(muted(act,partial,12f),lp(t=2,ctx=act))
        r.addView(label, lp(0, weight = 1f, r=8, ctx=act))
        if (ok) r.addView(tv(act, "✓ выдано", 13f, T.ok, true))
        else r.addView(btn(act, if(partial==null) "Выдать" else "Изменить", 1) { onClick() }.apply {
            minHeight = act.dp(36); setPadding(act.dp(14), act.dp(4), act.dp(14), act.dp(4))
        })
        return r
    }

    private fun resetFeatures() {
        Features.sharingChanged()
        render()
    }

    private fun askPin(host: String) {
        val e = EditText(act).apply { hint = "Полный код с ПК"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD; setSingleLine() }
        AlertDialog.Builder(act).setTitle("Сопряжение с $host").setMessage("На ПК нажми «Новый код» и вставь сюда полный код. Он действует пять минут.").setView(e)
            .setPositiveButton("Подключить") { _, _ -> val c = e.text.toString().trim(); if (c.isNotEmpty()) Hub.connect(host, c) }
            .setNegativeButton("Отмена", null).show()
    }
}
