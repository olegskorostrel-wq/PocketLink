package com.pocketlink.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Единая точка связи с ПК: владеет соединением, переподключается, хранит состояние для экранов
 * и раздаёт входящие сообщения функциям (уведомления, SMS, звонки, фото, «найти телефон»).
 * Состояние меняется в главном потоке; поля помечены @Volatile там, где их читают из других потоков.
 */
object Hub {
    enum class State { OFF, CONNECTING, ONLINE }

    interface Observer {
        /** ev: state, json, screen, transfer, config, status, toast. Вызывается в главном потоке. */
        fun onHub(ev: String, data: Any?)
    }

    lateinit var app: android.app.Application
        private set
    private var inited = false
    val main = Handler(Looper.getMainLooper())
    val work = Executors.newCachedThreadPool { r -> Thread(r, "pl-work").apply { isDaemon = true } }
    private val observers = CopyOnWriteArrayList<Observer>()

    @Volatile var state = State.OFF
    @Volatile var conn: PcConnection? = null
    @Volatile var serviceAlive = false
    @Volatile var uiVisible = false

    var pcName = ""
    var pcHost = ""
    var pcOs = ""
    @Volatile var allow = JSONObject()
    @Volatile var commands = JSONArray()
    var macs = listOf<String>()
    var status: JSONObject? = null
    var lastError = ""

    private val transferMap = LinkedHashMap<String, Transfer>()
    private data class Upload(val id: String, val uri: Uri, val name: String, val size: Long, val hash: String, val fingerprint: String)
    private val uploads = java.util.concurrent.ConcurrentHashMap<String, Upload>()
    private val uploadRetries = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private lateinit var outbox: UploadOutbox
    // Outbox writes are serialized already. Don't create a waiting thread per file.
    private val preparation = Executors.newSingleThreadExecutor { r -> Thread(r,"pl-prepare").apply { isDaemon=true } }
    @Volatile private var targetPc: SavedPc? = null
    @Volatile private var activeFingerprint = ""
    val connectedId: String? get() = activeFingerprint.takeIf { state == State.ONLINE && it.length == 64 }
    private var attemptStarted = 0L
    private val relayDelays = RelayRetryGate()
    @Volatile private var usbOnly = false
    @Volatile internal var tabletSink: ((ByteArray) -> Unit)? = null
    val connectionLabel: String get() = when {
        conn?.viaUsb == true -> "USB"
        conn?.viaRelay == true -> LocalNetwork.internetLabel()
        else -> "Локальная сеть"
    }
    internal fun connectingTo(id: String) = state == State.CONNECTING && targetPc?.fingerprint == id
    private var discovering = false
    private var lastDiscovery = 0L

    @Volatile private var gen = 0
    @Volatile private var wantOnline = false
    private var host = ""
    @Volatile private var pin: String? = null
    private var attempt = 0
    private var lastClipFromPc: String? = null

    fun init(ctx: Context) {
        if (inited) return
        inited = true
        app = ctx.applicationContext as android.app.Application
        Prefs.init(app)
        outbox = UploadOutbox(app)
        LocalNetwork.watch(app) { localChanged -> networkChanged(localChanged) }
        Automation.init(app)
        work.execute {
            for (item in outbox.load()) {
                val upload = Upload(item.id, Uri.fromFile(item.file), item.name, item.size, item.hash, item.fingerprint)
                main.post {
                    synchronized(transferMap) {
                        uploads[item.id] = upload
                        showQueued(upload)
                    }
                    resumeUpload(upload)
                }
            }
        }
    }

    fun observe(o: Observer) { if (!observers.contains(o)) observers.add(o) }
    fun unobserve(o: Observer) { observers.remove(o) }

    fun emit(ev: String, data: Any? = null) {
        main.post { for (o in observers) o.onHub(ev, data) }
    }

    fun toast(text: String) = emit("toast", text)

    fun transfers(): List<Transfer> = synchronized(transferMap) { transferMap.values.toList().asReversed() }

    fun can(what: String): Boolean = allow.optBoolean(what, false)
    @Volatile private var pcModules=JSONObject()
    var supportsWindowsEvents=false
        private set
    var supportsAutomationAudio=false
        private set
    var supportsProfiles=false
        private set
    var supportsScenarioTransfer=false
        private set
    var supportsTablet = false
        private set
    var tabletEnabled = false
        private set
    var tabletReserved = false
        private set
    var supportsPowerTimer=false
        private set
    var pcProfiles=JSONObject()
        private set
    fun remoteModuleEnabled(id:String)=pcModules.optBoolean(id,true)
    private fun receiveModules(m:JSONObject){
        supportsWindowsEvents=m.optBoolean("automationEvents",false)
        supportsAutomationAudio=m.optBoolean("automationAudio",false)
        supportsProfiles=m.optBoolean("profilesSupported",false)
        supportsScenarioTransfer=m.optBoolean("scenarioTransfer",false)
        supportsPowerTimer=m.optBoolean("powerTimerSupported",false)
        supportsTablet = m.optBoolean("tabletSupported") && (conn?.viaUsb != true || m.optBoolean("tabletUsb"))
        tabletEnabled = m.optBoolean("tabletEnabled")
        tabletReserved = m.optBoolean("tabletReserved")
        pcProfiles=m.optJSONObject("profiles")?:JSONObject()
        val modules=m.optJSONArray("modules")?:return
        pcModules=JSONObject().also{o->ScenarioRules.objects(modules).forEach{o.put(it.optString("id"),it.optBoolean("enabled"))}}
        if(!remoteModuleEnabled("camera"))PhoneCameraService.stop(app)
        Features.refresh()
    }

    // ---------- подключение ----------

    /** Запуск при старте приложения или после перезагрузки. */
    fun autoConnectIfNeeded() {
        main.post {
            if (state != State.OFF || wantOnline) return@post
            val pc = Prefs.autoConnectPc() ?: return@post
            // Check and claim the connection in this same main-loop turn. Another posted
            // connect used to race onStart, network callbacks and service restoration.
            connectOnMain(pc.host, null, pc.fingerprint)
        }
    }

    /** pin != null: сопряжение по коду, иначе по сохранённому ключу. */
    fun connectSaved(pc: SavedPc) = connect(pc.host, null, pc.fingerprint)

    fun connectTabletUsb(pc: SavedPc) {
        main.post {
            if (Modules.enabled(app,"tablet") && pc.key != null && pc.fingerprint.length == 64)
                connectOnMain(pc.host, null, pc.fingerprint, usb = true)
        }
    }

    internal fun closeTabletUsb() { if (usbOnly) disconnectNow() }

    fun forget(pc: SavedPc) {
        if (targetPc?.fingerprint == pc.fingerprint || pin?.substringAfter('.') == pc.fingerprint) {
            disconnectNow()
            targetPc = null
            activeFingerprint = ""
            pin = null
        }
        Prefs.removePc(pc)
    }

    fun connect(h: String, pinCode: String?) = connect(h, pinCode, null)

    private fun connect(h: String, pinCode: String?, savedId: String?) {
        main.post { connectOnMain(h, pinCode, savedId) }
    }

    private fun connectOnMain(h: String, pinCode: String?, savedId: String?, usb: Boolean = false) {
        if (!inited) return
        val address = h.trim()
        val saved = when {
            pinCode != null -> Prefs.pcById(pinCode.substringAfter('.').lowercase())
            savedId != null -> Prefs.pcById(savedId)
            else -> Prefs.pcByHost(address)
        }
        if (pinCode == null && saved == null) {
            toast("Выберите компьютер в разделе «Мои компьютеры» или введите код сопряжения")
            return
        }
        if (state != State.OFF) disconnectNow(keepService = true)
        pcName = ""
        pcHost = ""
        allow = JSONObject()
        commands = JSONArray()
        pcModules = JSONObject()
        pcProfiles = JSONObject()
        supportsWindowsEvents = false
        supportsAutomationAudio = false
        supportsProfiles = false
        supportsScenarioTransfer = false
        supportsPowerTimer = false
        supportsTablet = false
        tabletEnabled = false
        tabletReserved = false
        usbOnly = usb
        macs = emptyList()
        wantOnline = true
        LinkService.start(app)
        host = if (savedId != null) saved!!.host else address
        targetPc = saved
        pin = pinCode
        attempt = 0
        lastError = ""
        startAttempt(tryLocal = true)
    }

    fun disconnect() { main.post { disconnectNow() } }

    private fun disconnectNow(keepService: Boolean = false) {
        usbOnly = false
        wantOnline = false
        main.removeCallbacks(retry)
        main.removeCallbacks(networkRetry)
        lastError = ""
        gen++
        conn?.disconnect()
        conn = null
        goOffline("")
        if (!keepService) LinkService.stop(app)
    }

    private val retry = Runnable { if (wantOnline && state != State.ONLINE) startAttempt() }

    private val networkRetry = Runnable {
        if (wantOnline && state != State.ONLINE) startAttempt(tryLocal = true)
    }

    private fun startAttempt(tryLocal: Boolean = false) {
        main.removeCallbacks(retry)
        main.removeCallbacks(networkRetry)
        val id = targetPc?.fingerprint.orEmpty()
        val now = android.os.SystemClock.elapsedRealtime()
        val remaining = if (pin == null && !usbOnly) relayDelays.remaining(id, now) else 0L
        if (remaining > 0) {
            val allowDirect = tryLocal && Prefs.relayFor(id).let {
                !it.enabled || !it.only && LocalNetwork.hasLocalRoute(host)
            }
            if (!allowDirect) {
                lastError = relayDelays.explanation(id, now)
                updateLinkState(State.CONNECTING)
                main.postDelayed(retry, remaining)
                return
            }
        }
        lastError = ""
        attemptStarted = android.os.SystemClock.elapsedRealtime()
        gen++
        conn?.disconnect()
        val my = gen
        val c = PcConnection(ConnListener(my))
        conn = c
        updateLinkState(State.CONNECTING)

        val saved = targetPc
        val usePin = pin
        val mode: Int
        val secret: ByteArray
        val fingerprint: String
        if (usePin != null) {
            if (!usePin.matches(Regex("[0-9]{6}\\.[0-9a-fA-F]{64}"))) {
                wantOnline = false
                conn = null
                goOffline("Нужен полный код сопряжения из окна PocketLink на ПК")
                LinkService.stop(app)
                return
            }
            fingerprint = usePin.substringAfter('.').lowercase()
            mode = Proto.AUTH_PIN; secret = usePin.substringBefore('.').toByteArray(Charsets.UTF_8)
        } else {
            val key = saved?.key
            if (key == null) {
                wantOnline = false
                lastError = "Для этого ПК нужен код сопряжения"
                conn = null
                goOffline(lastError)
                LinkService.stop(app)
                return
            }
            fingerprint = saved.fingerprint
            mode = Proto.AUTH_KEY; secret = Base64.decode(key, Base64.NO_WRAP)
        }
        activeFingerprint = fingerprint
        c.connect(host, mode, secret, Prefs.deviceId, Prefs.deviceName, fingerprint, permitRelay = remaining == 0L && !usbOnly, usb = usbOnly)
    }

    private fun scheduleRetry(reason: String, previous: PcConnection?) {
        if (!wantOnline) { goOffline(reason); return }
        val statusCode = previous?.relayRefusal ?: 0
        val id = targetPc?.fingerprint.orEmpty()
        val now = android.os.SystemClock.elapsedRealtime()
        attempt++
        val delay = when {
            previous?.attemptedRelay == true -> InternetPolicy.retry(attempt, statusCode, kotlin.random.Random.nextInt(1001)).also {
                relayDelays.record(id, now, it, statusCode)
            }
            relayDelays.remaining(id, now) > 0 -> relayDelays.remaining(id, now)
            uiVisible || uploads.isNotEmpty() -> minOf(350L * attempt, 3000L)
            else -> minOf(1000L * attempt, 12000L)
        }
        lastError = if (statusCode in listOf(401, 403, 409, 429, 503) ||
            previous?.attemptedRelay != true && relayDelays.remaining(id, now) > 0)
            relayDelays.explanation(id, now).ifEmpty { reason } else reason
        updateLinkState(State.CONNECTING)
        main.removeCallbacks(retry)
        main.postDelayed(retry, delay)
        // Search immediately after the first failure; keep the pinned identity until authentication.
        if (pin == null && previous?.relayOnly != true && !discovering && now - lastDiscovery > 3000 &&
            (previous?.attemptedRelay != true || LocalNetwork.hasLan())) {
            discovering = true; lastDiscovery = now
            work.execute { rediscover() }
        }
    }

    private fun rediscover() {
        val identity = targetPc
        val found = identity?.let { pc -> Discovery.scan(1000).firstOrNull {
            it.host != host && (it.fingerprint == pc.fingerprint || it.fingerprint.isEmpty() && it.name.equals(pc.name, ignoreCase = true))
        } }
        main.post {
            discovering = false
            if (found != null && targetPc === identity && wantOnline && state != State.ONLINE && found.host != host) {
                host = found.host
                // Never save an unauthenticated UDP advertisement as the trusted PC address.
                startAttempt(tryLocal = true)
            }
        }
    }

    fun foreground() {
        main.post {
            if (wantOnline && !serviceAlive) LinkService.start(app)
            conn?.checkNow()
            if (wantOnline && conn == null && state != State.ONLINE && android.os.SystemClock.elapsedRealtime() - attemptStarted > 6000) startAttempt(tryLocal = true)
            else autoConnectIfNeeded()
        }
    }
    private fun networkChanged(localChanged: Boolean) {
        main.post {
            if (usbOnly) return@post
            if (!wantOnline) { autoConnectIfNeeded(); return@post }
            // A VPN or mobile default-route change must not interrupt a working LAN session.
            if (!localChanged && state == State.ONLINE && conn?.viaRelay != true) return@post
            if (state == State.ONLINE) conn?.invalidate("Сеть изменилась, восстанавливаю связь")
            main.removeCallbacks(retry)
            main.removeCallbacks(networkRetry)
            main.postDelayed(networkRetry, 350)
        }
    }
    fun connectForShare() {
        main.post {
            if (state == State.ONLINE) { conn?.checkNow(); return@post }
            if (wantOnline) { if (conn == null && android.os.SystemClock.elapsedRealtime() - attemptStarted > 4000) startAttempt(tryLocal = true); return@post }
            val pc = Prefs.lastPc()
            if (pc?.key != null) connectSaved(pc) else toast("Сначала подключите ПК в настройках")
        }
    }

    private fun goOffline(reason: String) {
        Features.stop()
        status = null
        updateLinkState(State.OFF)
        if (reason.isNotEmpty()) toast(reason)
    }

    private fun updateLinkState(s: State) {
        state = s
        if (s != State.ONLINE) {
            shareReadyFor = null
            supportsShareAck = false
            resetClipboardRequests()
        }
        emit("state")
        if (serviceAlive) Notifier.refreshLink(app)
    }

    private class ConnListener(val g: Int) : PcConnection.Listener {
        private fun live() = g == gen

        override fun onConnected(host: String) {
            main.post {
                if (!live()) return@post
                attempt = 0
                relayDelays.connected(activeFingerprint, conn?.viaRelay == true)
                lastError = ""
                main.removeCallbacks(retry)
                main.removeCallbacks(networkRetry)
                pcHost = host
                updateLinkState(State.ONLINE)
                sendHello()
            }
        }

        override fun onDisconnected(reason: String) {
            main.post {
                if (!live()) return@post
                Features.stop()
                val previous = conn
                conn = null
                status = null
                if (usbOnly) {
                    // A broken cable must not start a screen stream on mobile data.
                    usbOnly = false
                    wantOnline = false
                    lastError = if (reason.contains("сертификат")) reason
                        else "USB отключён. Проверьте кабель, разрешение планшета и нажмите «Подготовить USB» на ПК."
                    goOffline(lastError)
                    LinkService.stop(app)
                } else scheduleRetry(reason,previous)
            }
        }

        override fun onAuthFailed(reason: Int) {
            main.post {
                if (!live()) return@post
                wantOnline = false
                conn = null
                val msg = if (usbOnly) {
                    usbOnly = false
                    "ПК не подтвердил USB. Проверьте выбранный компьютер и сопряжение по Wi-Fi."
                } else when (reason) {
                    Proto.FAIL_UNKNOWN -> {
                        // ПК забыл этот телефон: старый ключ бесполезен
                        targetPc?.takeIf { pin == null }?.let { it.key = null; Prefs.savePc(it) }
                        "ПК не знает этот телефон: введите код сопряжения заново"
                    }
                    Proto.FAIL_PAIRING_OFF -> "На ПК выключены новые сопряжения"
                    else -> "Неверный код сопряжения"
                }
                lastError = msg
                goOffline(msg)
                LinkService.stop(app)
            }
        }

        override fun onClipboard(text: String) {
            main.post { if (live()) applyRemoteClip(text) }
        }
        override fun onJson(msg: JSONObject) {
            if (live()) onMessage(msg, g)
        }

        override fun onTablet(packet: ByteArray) {
            if (live()) tabletSink?.invoke(packet)
        }

        override fun onScreen(jpeg: ByteArray) {
            if (live()) emit("screen", jpeg)
        }

        override fun onScreenVideo(packet: ByteArray) {
            if (live()) emit("screen.video", packet)
        }

        override fun onTransfer(t: Transfer) {
            if (!live()) {
                // Storage may finish after a reconnect. Never replace a newer offer with the old job.
                if (t.id.startsWith("d") && synchronized(transferMap) { transferMap[t.id] === t }) emit("transfer",t)
                return
            }
            if (t.id.startsWith("u")) {
                val owner = uploads[t.id.substring(1)] ?: return
                if (owner.fingerprint != activeFingerprint) return
                t.recipient = owner.fingerprint
            }
            if (t.id.startsWith("u") && t.state == "done") {
                val id = t.id.substring(1); uploads.remove(id); uploadRetries.remove(id); work.execute { outbox.remove(id) }
            } else if (t.id.startsWith("u") && t.state == "failed") {
                val id = t.id.substring(1)
                val count = uploadRetries.merge(id, 1) { a,b -> a+b } ?: 1
                t.nextUploadRetry(count)?.let { delay ->
                    main.postDelayed({
                        if (live() && wantOnline && uploadRetries[id] == count &&
                            synchronized(transferMap) { transferMap[t.id] === t && t.state == "failed" })
                            uploads[id]?.let { resumeUpload(it) }
                    }, delay)
                }
            }
            publishTransfer(t)
        }

        override fun openIncomingFile(name: String, size: Long): IncomingTarget? = IncomingStorage.open(app, name)
    }

    /** Последний текст, пришедший с ПК: нужен, чтобы не отправлять его обратно как «новый буфер». */
    fun isFromPc(text: String) = text == lastClipFromPc

    // ---------- сообщения ----------

    private fun appearanceJson() = JSONObject()
        .put("mode", Prefs.themeMode).put("accent", Prefs.themeAccent).put("enabled", Prefs.syncAppearanceToPc)
        .put("dark", Prefs.themeMode == "dark" || Prefs.themeMode == "system" && (app.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES)

    fun sendAppearance() { send(appearanceJson().put("t", "appearance.set")) }
    fun moduleCapabilities()=JSONObject().also{o->Modules.all.forEach{o.put(it.id,Modules.enabled(app,it.id))}}
    fun sendCapabilities() {
        send(JSONObject().put("t","capabilities").put("modules",moduleCapabilities())
            .put("perms",Features.permsJson()).put("sharing", Features.sharingJson()))
    }

    private fun sendHello() {
        val bat = Features.batteryJson()
        send(
            JSONObject().put("t", "hello")
                .put("name", Prefs.deviceName).put("model", Build.MODEL ?: "").put("sdk", Build.VERSION.RELEASE ?: "")
                .put("version", app.packageManager.getPackageInfo(app.packageName, 0).versionName).put("clipboardAck", true)
                .put("appearance", appearanceJson())
                .put("battery", bat)
                .put("perms", Features.permsJson())
                .put("sharing", Features.sharingJson())
                .put("modules",moduleCapabilities())
        )
    }

    private fun onMessage(m: JSONObject, g: Int) {
        when (val t = m.optString("t")) {
            "hello" -> main.post { if (g == gen) handleHello(m) }
            "pc.config" -> main.post {
                if (g != gen) return@post
                val filesAllowed = can("files")
                m.optJSONObject("allow")?.let { allow = it }
                m.optJSONArray("commands")?.let { commands = it }
                receiveModules(m)
                if (!can("clipboard")) resetClipboardRequests()
                emit("config")
                if (!filesAllowed && can("files")) retryForConnectedPc()
            }
            "pc.status" -> main.post { if (g == gen) { status = m; emit("status", m) } }
            "clip.apply" -> main.post {
                if (g != gen) return@post
                val text=m.optString("text")
                val ok=text.toByteArray(Charsets.UTF_8).size<=128*1024 && applyRemoteClip(text)
                send(JSONObject().put("t", "clip.applied").put("id", m.optInt("id")).put("ok", ok))
            }
            "session.disconnect" -> main.post {
                if (g != gen) return@post
                if (m.optBoolean("handoff")) Prefs.pauseAfterHandoff(activeFingerprint)
                // Apply the stop in this turn, before EOF can queue another retry.
                disconnectNow()
            }
            "clip.pc.result" -> main.post {
                if (g != gen) return@post
                finishClipRequest()
                toast(m.optString("message"))
            }
            "clip.ack" -> main.post {
                if (g == gen && pendingClipboard.remove(m.optInt("id"))) {
                    toast(if (m.optBoolean("ok")) "Получено на ПК" else "Не удалось записать в буфер ПК")
                }
            }
            "fs.error" -> main.post { if (g == gen) toast(m.optString("message").take(180)) }
            "denied" -> main.post {
                if (g != gen) return@post
                if (m.optString("what") == "clipboard") resetClipboardRequests()
                // Pending screens and foreground services must be able to stop waiting immediately.
                for (o in observers) o.onHub("json", m)
                // Отказ мыши показывается на активном пульте или экране с пояснением.
                if (m.optString("what") != "mouse") toast(deniedText(m.optString("what"), m.optString("reason")))
            }
            "ping" -> main.post {
                if (g == gen) {
                    val txt = m.optString("msg").ifEmpty { "Ping с ПК" }
                    Notifier.info(app, "PocketLink", txt)
                }
            }
            else -> {
                // функции телефона; остальное (fs.list, apps.list, proc.list, screen.info…) отдаём экранам
                main.post {
                    if (g != gen) return@post
                    if (!Features.handle(m) || t == "share.text") for (o in observers) o.onHub("json",m)
                }
            }
        }
    }

    private fun deniedText(what: String, reason: String = "") = when (what) {
        "microphone" -> "На ПК запрещён микрофон для этого телефона"
        "camera" -> "На ПК запрещена камера для этого телефона"
        "desktop" -> "На ПК отключён мониторинг"
        "mirror" -> "На ПК отключено управление телефоном"
        "keyboard" -> when (reason) {
            "invalid" -> "ПК не распознал сочетание. Проверьте клавишу и модификаторы."
            "length" -> "Текст слишком длинный для ввода. Передайте его через буфер обмена."
            "blocked" -> "Windows не приняла ввод. Проверьте активное окно. Если оно запущено от администратора, используйте клавиатуру ПК."
            "partial" -> "Windows приняла только часть ввода. Проверьте результат на ПК перед повтором."
            else -> "На ПК запрещены мышь и клавиатура"
        }
        "audio" -> "На ПК запрещено управление звуком"
        "files" -> "На ПК запрещён доступ к файлам"
        "clipboard" -> "На ПК запрещён доступ к буферу обмена"
        "power" -> "На ПК запрещено управление питанием"
        "commands" -> "На ПК запрещены команды и программы"
        "processes" -> "На ПК запрещён диспетчер задач"
        "screen" -> "На ПК запрещён просмотр экрана"
        else -> "Действие запрещено на ПК"
    }

    private fun handleHello(m: JSONObject) {
        pcName = m.optString("name")
        pcOs = m.optString("os")
        val ml = mutableListOf<String>()
        m.optJSONArray("mac")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.optString("mac")?.takeIf { it.isNotEmpty() }?.let { ml += it }
        }
        macs = ml
        val prev = targetPc?.takeIf { it.fingerprint == activeFingerprint }
        val key = m.optString("key").ifEmpty { prev?.key }
        val fingerprint = activeFingerprint.takeIf { it.length == 64 } ?: return
        targetPc = SavedPc(host, pcName, key, ml, fingerprint)
        Prefs.savePc(targetPc!!, connected = true)
        pin = null // после сопряжения дальше работаем по ключу
        // Publish capabilities only after pinning the identity for this connection.
        receiveModules(m)
        allow = m.optJSONObject("allow") ?: JSONObject()
        shareReadyFor = conn
        supportsShareAck = m.optBoolean("shareTextAck")
        m.optJSONArray("commands")?.let { commands = it }
        Features.start()
        if (serviceAlive) Notifier.refreshLink(app)
        emit("config")
        retryForConnectedPc()
    }

    private fun retryForConnectedPc() {
        for (upload in uploads.values) if (upload.fingerprint == activeFingerprint) {
            uploadRetries.remove(upload.id)
            resumeUpload(upload)
        }
    }

    fun send(o: JSONObject) { conn?.sendJson(o) }

    fun send(t: String, vararg kv: Pair<String, Any?>) {
        val o = JSONObject().put("t", t)
        for ((k, v) in kv) o.put(k, v)
        send(o)
    }

    // Only the active PC with a current clipboard permission may change the system buffer.
    internal fun applyRemoteClip(text:String):Boolean {
        if (state!=State.ONLINE || !can("clipboard") || text.isEmpty()) return false
        return try {
            val cm=app.getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("PocketLink",text))
            lastClipFromPc=text
            finishClipRequest()
            val source=conn
            main.post {
                if(source!=null && conn===source && state==State.ONLINE && can("clipboard"))
                    for(observer in observers) observer.onHub("clip",text)
            }
            true
        } catch (_:Exception) { false }
    }

    /** Do not resolve content URIs or send items flagged as sensitive by their source. */
    fun readClipboard(cm:ClipboardManager, manual:Boolean=false):String? {
        fun unavailable(reason:String):String? { if(manual) toast(reason); return null }
        if(state!=State.ONLINE)return unavailable("Нет связи с ПК")
        if(!can("clipboard"))return unavailable(deniedText("clipboard"))
        val item=runCatching { cm.primaryClip }.getOrNull()
        if(item==null || item.itemCount==0)return unavailable("Буфер обмена пуст")
        if(item.description.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE)==true)
            return unavailable("Текст помечен как конфиденциальный. PocketLink не отправляет его на ПК.")
        if(!manual && item.description.label?.toString()=="PocketLink")return null
        val content=item.getItemAt(0)
        val text=content.text?.toString() ?: content.uri?.takeIf { it.scheme=="https" || it.scheme=="http" }?.toString()
        return text?.takeIf { it.isNotEmpty() } ?: unavailable("В буфере обмена нет текста")
    }

    private var clipRequestTimeout: Runnable? = null
    val requestingClip get() = clipRequestTimeout != null

    private fun finishClipRequest() {
        val pending = clipRequestTimeout ?: return
        main.removeCallbacks(pending)
        clipRequestTimeout = null
        emit("clip.request")
    }

    private fun resetClipboardRequests() {
        pendingClipboard.clear()
        finishClipRequest()
    }

    fun requestCurrentClipboard() {
        if (requestingClip) return
        val source = conn
        if (state != State.ONLINE || source?.isConnected != true) { toast("Нет связи с ПК"); return }
        if (!can("clipboard")) { toast(deniedText("clipboard")); return }
        val timeout = Runnable {
            finishClipRequest()
            if (conn === source && state == State.ONLINE) toast("ПК не ответил. Повторите запрос буфера.")
        }
        clipRequestTimeout = timeout
        main.postDelayed(timeout, 10000)
        emit("clip.request")
        source.sendJson(JSONObject().put("t", "clip.pc.request"))
    }

    fun sendCurrentClipboard() {
        readClipboard(app.getSystemService(ClipboardManager::class.java),manual=true)?.let(::sendClipboardManually)
    }

    fun sendClipboard(text: String): Boolean {
        if (state!=State.ONLINE || !can("clipboard") || text.isEmpty()) return false
        if (isFromPc(text)) return false
        return conn?.takeIf { it.isConnected }?.sendClipboard(text) ?: false
    }

    private var clipboardSequence = 0
    private val pendingClipboard = mutableSetOf<Int>()

    // The TCP connection can be online before this session's permissions arrive.
    private var shareReadyFor: PcConnection? = null
    private var supportsShareAck = false
    internal val shareReady get() = state == State.ONLINE && conn != null && shareReadyFor === conn

    fun sendClipboardManually(text: String) { enqueueClipboard(text, false) }
    internal fun sendSharedText(text: String) = shareReady && enqueueClipboard(text, true)

    private fun enqueueClipboard(text: String, shared: Boolean): Boolean {
        fun fail(reason: String): Boolean { toast(reason); return false }
        if (state!=State.ONLINE) return fail("Нет связи с ПК")
        if (!can("clipboard")) return fail(deniedText("clipboard"))
        if (text.isEmpty()) return fail("Буфер обмена пуст")
        if ('\u0000' in text) return fail("В тексте есть нулевой символ. Передайте его файлом.")
        if (text.length > Proto.MAX_FRAME - 16 || text.toByteArray().size > Proto.MAX_FRAME - 16)
            return fail("Текст слишком большой. Передайте его файлом.")
        if (pendingClipboard.size >= 8) return fail("Дождитесь ответа ПК")
        if (clipboardSequence == Int.MAX_VALUE) clipboardSequence = 0
        val id = ++clipboardSequence
        val queued = if (shared && supportsShareAck) conn?.requestSharedText(text, id)
                     else conn?.requestClipboard(text, id)
        if (queued != true) return fail(if (state == State.ONLINE) "Не удалось отправить буфер" else "Нет связи с ПК")
        pendingClipboard += id
        main.postDelayed({
            if (pendingClipboard.remove(id)) toast("ПК не подтвердил получение")
        }, 6000)
        return true
    }

    // ---------- файлы ----------

    fun shareDestination(): String? {
        val id = if (wantOnline) targetPc?.fingerprint ?: pin?.substringAfter('.')
            else Prefs.lastPc()?.takeIf { it.key != null }?.fingerprint
        return id?.lowercase()?.takeIf { it.length == 64 }
    }

    fun sendUri(uri: Uri, relativeName: String? = null, destination: String? = shareDestination(), gallery: Features.Grant? = null): Boolean =
        prepareUpload(uri, relativeName, destination, gallery, savedSelection = false)

    // Only the explicit Android share chooser can queue for a different saved PC.
    // Normal pickers, folder uploads and gallery requests retain their live target checks.
    internal fun queueSharedFiles(uris: List<Uri>, fingerprint: String): Int {
        if (Prefs.pcById(fingerprint)?.key == null) {
            toast("Этот компьютер больше не сопряжён. Выберите получателя заново.")
            return 0
        }
        var accepted = 0
        for (uri in uris) {
            if (!prepareUpload(uri, null, fingerprint, null, savedSelection = true)) break
            accepted++
        }
        return accepted
    }

    private fun prepareUpload(uri: Uri, relativeName: String?, destination: String?, gallery: Features.Grant?, savedSelection: Boolean): Boolean {
        fun stillAllowed() = gallery == null || (gallery.fingerprint == destination && gallery.active() && can("files"))
        if (!stillAllowed()) return false
        if (destination == null) { toast("Сначала подключите ПК в настройках"); return false }
        val current = destination == shareDestination()
        if (!savedSelection && !current) {
            toast("Выбран другой ПК. Отправка остановлена.")
            return false
        }
        val stageId = "prepare-" + java.util.UUID.randomUUID()
        val stage = Transfer(stageId, false, relativeName ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Файл", 0).apply {
            state = "preparing"
        }
        synchronized(transferMap) {
            if (transferMap.values.count { it.state == "preparing" } + uploads.size >= 128) {
                toast("Очередь отправки заполнена. Дождитесь окончания передачи.")
                return false
            }
            transferMap[stageId] = stage
        }
        emit("transfer",stage)
        if (current) connectForShare()
        preparation.execute {
            if (stage.state == "cancelled") return@execute
            val power = TransferPower.acquire()
            try {
                if (!stillAllowed()) {
                    cancelUpload(stageId)
                    return@execute
                }
                val cr = app.contentResolver
                var name = uri.lastPathSegment ?: "file"
                runCatching { cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) {
                        it.getString(0)?.let { n -> name = n }
                    }
                } }
                var reported = 0L
                val item = outbox.enqueueChecked(relativeName ?: name, destination, { size ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - reported >= 300) {
                        stage.done = size
                        reported = now
                        emit("transfer",stage)
                    }
                    stage.state != "cancelled" && stillAllowed()
                }) { cr.openInputStream(uri) }
                val upload = Upload(item.id, Uri.fromFile(item.file), item.name, item.size, item.hash, item.fingerprint)
                // Keep the staging row (and its cancel button) until its replacement is ready.
                // Reconnect must never see an upload before the corresponding queued row exists.
                main.post {
                    if (!stillAllowed()) cancelUpload(stageId)
                    val cancelled = synchronized(transferMap) {
                        if (stage.state == "cancelled") true else {
                            transferMap.remove(stageId)
                            uploads[item.id] = upload
                            showQueued(upload)
                            false
                        }
                    }
                    if (cancelled) work.execute { outbox.remove(item.id) }
                    else resumeUpload(upload)
                }
            } catch (e: Exception) {
                if (!stillAllowed()) {
                    cancelUpload(stageId)
                    return@execute
                }
                gallery?.send("photo.error")
                val reason = when {
                    e is SecurityException -> "Android не дал прочитать файл. Выберите его заново через системное меню."
                    e is java.io.FileNotFoundException -> "Файл перемещён или недоступен. Проверьте источник."
                    e.message?.startsWith("Недостаточно места") == true -> "Недостаточно места для очереди отправки."
                    else -> "Не удалось прочитать файл. Проверьте доступ и свободное место."
                }
                synchronized(transferMap) {
                    if (stage.state == "cancelled") return@execute
                    transferMap.remove(stageId)
                    publishTransfer(Transfer("error-" + java.util.UUID.randomUUID(), false, stage.name, 0).apply {
                        state = "unreadable"
                        detail = reason
                    })
                }
                toast(reason)
            } finally { TransferPower.release(power) }
        }
        return true
    }

    private fun publishTransfer(t: Transfer) {
        synchronized(transferMap) {
            transferMap[t.id] = t
            // The outbox holds up to 128 files. Its active entries must stay accessible.
            while (transferMap.size > 40) {
                val old = transferMap.entries.firstOrNull {
                    it.value.state in listOf("done","cancelled","unreadable") ||
                        (it.value.state == "failed" && !uploads.containsKey(it.key.removePrefix("u")))
                } ?: break
                transferMap.remove(old.key)
            }
        }
        emit("transfer", t)
    }

    private fun showQueued(upload: Upload) {
        if (uploads[upload.id] !== upload) return
        val transfer = Transfer("u" + upload.id, false, upload.name, upload.size).apply {
            recipient = upload.fingerprint
            state = "queued"
        }
        publishTransfer(transfer)
    }

    private fun resumeUpload(upload: Upload) {
        // A PC switch can replace conn between checking the selected PC and dispatching a file.
        val target = conn ?: return
        if (uploads[upload.id] !== upload || activeFingerprint != upload.fingerprint ||
            !target.connectedTo(upload.fingerprint) || !can("files")) return
        target.upload(upload.id, upload.name, upload.size, upload.hash) {
            app.contentResolver.openInputStream(upload.uri)
        }
    }

    fun cancelUpload(transferId: String) {
        if (transferId.startsWith("prepare-")) {
            synchronized(transferMap) { transferMap[transferId]?.state = "cancelled" }
            emit("transfer")
            return
        }
        if (transferId.startsWith("d")) { conn?.cancelDownload(transferId.substring(1)); return }
        if (!transferId.startsWith("u")) return
        val id = transferId.substring(1)
        val owner = uploads.remove(id)
        uploadRetries.remove(id)
        synchronized(transferMap) { transferMap[transferId]?.apply { detail = ""; state = "cancelled" } }
        emit("transfer")
        work.execute { outbox.remove(id) }
        val target = conn
        if (owner != null && target?.connectedTo(owner.fingerprint) == true)
            target.cancelUpload(id, notifyPeer = can("files"))
    }

    internal fun uploadDestination(transferId: String): String? =
        if (transferId.startsWith("u")) uploads[transferId.drop(1)]?.fingerprint else null

    fun retryUpload(transferId: String) {
        val upload = uploads[transferId.removePrefix("u")] ?: return
        if (shareDestination() != upload.fingerprint) {
            toast("Файл ждёт подключения к выбранному компьютеру.")
            return
        }
        if (state == State.ONLINE && !can("files")) {
            toast("На ПК отключена передача файлов. Проверьте разрешения этого устройства.")
            return
        }
        uploadRetries.remove(upload.id)
        connectForShare()
        resumeUpload(upload)
    }

    fun sendFolder(tree: Uri, destination: String) {
        work.execute {
            try {
                val resolver = app.contentResolver
                val rootId = android.provider.DocumentsContract.getTreeDocumentId(tree)
                val pending = java.util.ArrayDeque<Pair<String, String>>()
                pending.add(rootId to "")
                var count = 0
                var skippedFolders = false
                while (pending.isNotEmpty()) {
                    val (parent, prefix) = pending.removeFirst()
                    if (prefix.count { it == '/' } > 14) { skippedFolders = true; continue }
                    val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
                    val result = resolver.query(children, arrayOf(
                        android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE
                    ), null, null, null) ?: throw java.io.IOException("No folder listing")
                    result.use { cursor ->
                        while (cursor.moveToNext()) {
                            val id = cursor.getString(0)
                            val name = prefix + cursor.getString(1).replace('/', '_').replace('\\', '_')
                            if (cursor.getString(2) == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) pending.add(id to "$name/")
                            else {
                                if (count >= 2000 || !sendUri(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id), name, destination)) {
                                    toast("Отправка папки остановлена. Принято файлов: $count. Остальные не добавлены.")
                                    return@execute
                                }
                                count++
                            }
                        }
                    }
                }
                toast(if (skippedFolders) "Принято файлов: $count. Слишком глубокие подпапки пропущены." else "Принято на подготовку: $count")
            } catch (_: Exception) { toast("Не удалось прочитать всю папку. Проверьте очередь передач.") }
        }
    }

    fun sendFileStream(name: String, size: Long, opener: () -> java.io.InputStream?) {
        val c = conn ?: return
        work.execute {
            val s = try { opener() } catch (_: Exception) { null }
            if (s == null) toast("Не удалось открыть файл") else c.sendFile(name, size, s)
        }
    }

    // ---------- Wake-on-LAN ----------

    fun wake(pc: SavedPc) {
        if(WakeHelpers.tryWake(pc))return
        work.execute {
            var sent = 0
            var validMacs=0
            for (mac in pc.macs) {
                val bytes = parseMac(mac) ?: continue
                validMacs++
                val pkt = ByteArray(6 + 16 * 6)
                for (i in 0 until 6) pkt[i] = 0xFF.toByte()
                for (i in 0 until 16) System.arraycopy(bytes, 0, pkt, 6 + i * 6, 6)
                try {
                    var written=false
                    DatagramSocket().use { s ->
                        LocalNetwork.bind(s)
                        s.broadcast = true
                        for (port in intArrayOf(9, 7)) {
                            for(address in LocalNetwork.broadcasts())runCatching{s.send(DatagramPacket(pkt,pkt.size,address,port));written=true}
                        }
                    }
                    if(written)sent++
                } catch (_: Exception) { }
            }
            toast(if(sent>0)"Сигнал включения отправлен; запуск ПК не подтверждён" else if(validMacs>0)"Не удалось отправить сигнал по локальной сети. Проверьте Wi-Fi или сервер включения" else "Нет сохранённых MAC-адресов ПК: подключитесь к нему хотя бы раз")
        }
    }

    private fun parseMac(s: String): ByteArray? {
        val parts = s.split('-', ':').filter { it.isNotEmpty() }
        if (parts.size != 6||parts.any{!it.matches(Regex("[0-9a-fA-F]{2}"))}) return null
        return try { ByteArray(6) { parts[it].toInt(16).toByte() } } catch (_: Exception) { null }
    }
}

