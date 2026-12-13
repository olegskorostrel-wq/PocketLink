package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.util.Base64
import com.pocketlink.app.*
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Ephemeral emulator only. The test peer cannot control Windows or read user data. */
object ReconnectQa {
    fun run(runner: Instrumentation, options: Bundle) {
        check(android.os.Build.MODEL.contains("sdk",true) || android.os.Build.FINGERPRINT.contains("generic"))
        val ctx = runner.targetContext
        val fixture = JSONObject(File(options.getString("fixture") ?: error("Missing fixture")).readText())
        val url = fixture.getString("url")
        check(url == "wss://localhost:48832")
        val room = fixture.getString("room")
        val token = fixture.getString("token")
        val pin = fixture.getString("pin")
        val sessionKey = Base64.decode(fixture.getString("sessionKey"), Base64.NO_WRAP)
        val saved = SavedPc("127.0.0.1", "Тестовый компьютер", Base64.encodeToString(sessionKey, Base64.NO_WRAP), emptyList(), pin)
        val relay = Prefs.PcRelay(url, room, token, true, false)
        val direct = options.getString("stage") == "direct"
        val folder = File(ctx.getExternalFilesDir(null), "reconnect-qa").apply { mkdirs() }
        val report = mutableListOf<String>()
        val clock = { SystemClock.elapsedRealtime() }
        fun ui(action: () -> Unit) = runner.runOnMainSync(action)
        fun awaitCondition(limit: Long = 6000L, test: () -> Boolean) {
            val end = clock() + limit
            while (!test()) { check(clock() < end) { "Timed out" }; Thread.sleep(50) }
        }
        fun test(name: String, action: () -> Unit) {
            val start = clock()
            val result = try { action(); "PASS $name (${clock()-start} ms)" }
                catch (t: Throwable) {
                    val line = t.stackTrace.firstOrNull { it.fileName == "ReconnectQa.kt" }?.lineNumber
                    "FAIL $name ${t.javaClass.simpleName} at $line"
                }
            report += result
            runner.sendStatus(0, Bundle().apply { putString("stream", result + "\n") })
        }
        fun shown(view: View): List<TextView> {
            if (view.visibility != View.VISIBLE) return emptyList()
            return when (view) {
                is TextView -> listOf(view)
                is ViewGroup -> (0 until view.childCount).flatMap { shown(view.getChildAt(it)) }
                else -> emptyList()
            }
        }
        fun checkHeader(screen: MainActivity) {
            val names = listOf("PocketLink", "Подключено", "Подключаюсь…", "В сети", "Связь…")
            val header = shown(screen.window.decorView).filter { it.text.toString() in names }
            check(header.any { it.text.toString() != "PocketLink" })
            check(header.all { label ->
                val layout = label.layout ?: return@all false
                (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 } &&
                    layout.getLineEnd(layout.lineCount - 1) == label.text.length
            })
            val tabs = shown(screen.window.decorView).filter {
                (it.parent as? View)?.contentDescription == it.text.toString() &&
                    it.text.toString() in listOf("Главная", "Управление", "Файлы", "Сценарии", "Модули")
            }
            val config = screen.resources.configuration
            check(tabs.isNotEmpty())
            if (config.screenWidthDp >= 400 && config.fontScale <= 1.05f) {
                check(tabs.any { it.text.toString() == "Управление" })
            }
            tabs.forEach { label ->
                val layout = requireNotNull(label.layout)
                check((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
                check(layout.getLineEnd(layout.lineCount - 1) == label.text.length)
                if (tabs.size > 1) check(layout.lineCount == 1) { "Wrapped tab ${label.text}" }
            }
        }
        fun shot(name: String) {
            runner.waitForIdleSync()
            Thread.sleep(450)
            val bitmap = runner.uiAutomation.takeScreenshot()
            File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        Hub.init(ctx)
        check(Prefs.pcs().isEmpty()) { "Requires a fresh disposable emulator" }
        check(ctx.packageName.endsWith(".reconnectqa"))
        SetupState.finish(ctx)
        ctx.getSharedPreferences("updates", android.content.Context.MODE_PRIVATE)
            .edit().putLong("checked", System.currentTimeMillis()).apply()
        val oldAuto = Prefs.autoConnect
        Prefs.autoConnect = false
        // The isolated loopback desktop also lets RelayQa check local priority
        // and the setup UI on an otherwise empty emulator.
        if (options.getString("stage") == "settings") {
            try {
                Prefs.savePc(saved)
                RelayQa.run(runner)
            } finally {
                Prefs.removePc(saved)
                Prefs.autoConnect = oldAuto
                sessionKey.fill(0)
            }
            return
        }
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) { throw CertificateException() }
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                val cert = chain.first()
                cert.checkValidity()
                val hash = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it.toInt() and 255) }
                if (hash != fixture.getString("certificateHash")) throw CertificateException()
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        fun tunnel(wait: Long = 6000) = RelayTunnel(wait) {
            OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust).followRedirects(false).build()
        }
        var act: MainActivity? = null
        var live: PcConnection? = null
        val calls = AtomicInteger()
        val events = LinkedBlockingQueue<String>()
        val mouseReplies = LinkedBlockingQueue<JSONObject>()
        val listener = object : PcConnection.Listener {
            override fun onConnected(host: String) { events.offer("online") }
            override fun onDisconnected(reason: String) { events.offer("offline") }
            override fun onAuthFailed(reason: Int) { events.offer("refused") }
            override fun onClipboard(text: String) {}
            override fun onTransfer(t: Transfer) {}
            override fun onScreen(jpeg: ByteArray) {}
            override fun openIncomingFile(name: String, size: Long): IncomingTarget? = null
            override fun onJson(msg: JSONObject) {
                if (msg.optString("what")=="mouse" || msg.optString("t")=="test.pointer.report")
                    mouseReplies.offer(msg)
                else events.offer(msg.optString("t"))
            }
        }
        fun connect(permit: Boolean, only: Boolean): PcConnection {
            live?.disconnect()
            events.clear()
            Prefs.setRelayFor(pin, relay.copy(only = only))
            return PcConnection(listener) { calls.incrementAndGet(); tunnel() }.also {
                live = it
                it.connect(saved.host, Proto.AUTH_KEY, sessionKey, "emulator-qa", "QA", pin, permit)
            }
        }
        fun ping(c: PcConnection) {
            c.sendJson(JSONObject().put("t", "test.ping"))
            check(events.poll(5, TimeUnit.SECONDS) == "test.pong")
        }
        fun pointerDelivery(c: PcConnection) {
            mouseReplies.clear()
            val screenTap = JSONObject().put("t","screen.tap").put("x",.75).put("y",.625).put("btn",0)
            // Protected target: no stray UP or replay. A second refusal is throttled.
            repeat(2) { c.button(0,true); c.button(0,false) }
            c.sendJson(screenTap)
            c.sendJson(JSONObject().put("t","test.pointer.window").put("elevated",false))
            c.move(7,3); c.button(0,true); c.move(8,4); c.button(0,false)
            c.sendJson(screenTap)
            c.sendJson(JSONObject().put("t","test.pointer.report"))
            for (source in listOf("remote","screen")) {
                val denial = requireNotNull(mouseReplies.poll(5,TimeUnit.SECONDS))
                check(denial.optString("t")=="denied" && denial.optString("what")=="mouse" &&
                    denial.optString("reason")=="elevated" && denial.optString("source")==source && denial.length()==4)
            }
            val reply = requireNotNull(mouseReplies.poll(5,TimeUnit.SECONDS))
            check(reply.optString("t")=="test.pointer.report")
            check(reply.optString("events")=="at=-251,500/p1=7,3/0-Down/p1=8,4/0-Up/at=-251,500/0-Click")
            ping(c)
        }
        try {
            if (!direct) {
                test("retry windows are per PC and survive LAN success for 401/403/429") {
                    for (status in listOf(401,403,429)) {
                        val gate = RelayRetryGate()
                        val delay = InternetPolicy.retry(1, status, 500)
                        check(delay == 65500L)
                        gate.record(pin, 1000, delay, status)
                        gate.connected(pin, false)
                        check(gate.remaining(pin, 66499) == 1L && gate.remaining(pin, 66500) == 0L)
                        check(gate.remaining("another-pc", 1001) == 0L)
                    }
                    check(connectionRoute(true, true, true, false) == ConnectionRoute.WAIT)
                    check(connectionRoute(true, false, true, false) == ConnectionRoute.LOCAL)
                    check(connectionRoute(true, false, true, true) == ConnectionRoute.LOCAL_THEN_RELAY)
                    check(connectionRoute(true, false, false, true) == ConnectionRoute.RELAY)
                    check(connectionRoute(false, true, false, true) == ConnectionRoute.LOCAL)
                }
                test("closed tunnel never opens a transport") {
                    var opened = false
                    val c = RelayTunnel { opened = true; OkHttpClient() }
                    c.close()
                    check(runCatching { c.connect(url,room,token) }.isFailure && !opened)
                }
                test("real WSS rejects untrusted test CA in the production client") {
                    val c = RelayTunnel()
                    val e = runCatching { c.connect(url,room,token) }.exceptionOrNull()
                    check(e is RelayTunnel.Failure && e.message!!.contains("защищённое") && c.refusal == 0)
                }
                test("actual relay rejects invalid disposable credential and reports 403") {
                    val c = tunnel()
                    val invalid = (if (token.startsWith("0")) "1" else "0") + token.drop(1)
                    check(runCatching { c.connect(url,room,invalid) }.isFailure && c.refusal == 403)
                }
                test("single simulated 429 is preserved without retry") {
                    val c = tunnel()
                    check(runCatching { c.connect(url,fixture.getString("limitRoom"),token) }.isFailure && c.refusal == 429)
                }
                test("WSS open but PC absent has a distinct timeout") {
                    val c = tunnel(1800)
                    val error = runCatching { c.connect(url,fixture.getString("idleRoom"),token) }.exceptionOrNull()
                    check(error is RelayTunnel.Failure && error.message!!.contains("ПК не подключился"))
                }
                test("relay cooldown cannot be bypassed on LAN failure or by relay-only mode") {
                    for (only in listOf(true,false)) {
                        val c = connect(false,only)
                        check(events.poll(4,TimeUnit.SECONDS) == "offline" && !c.attemptedRelay && calls.get() == 0)
                    }
                }
                test("direct TCP failure falls back to WSS, authenticates pinned TLS, echoes and disconnects") {
                    val c = connect(true,false)
                    check(events.poll(10,TimeUnit.SECONDS) == "online" && c.viaRelay)
                    ping(c)
                    c.sendJson(JSONObject().put("t", "test.drop"))
                    check(events.poll(6,TimeUnit.SECONDS) == "offline" && !c.isConnected)
                }
                test("new WSS session after peer loss can exchange commands") {
                    val c = connect(true,true)
                    check(events.poll(12,TimeUnit.SECONDS) == "online" && c.viaRelay)
                    ping(c)
                    check(calls.get() == 2)
                }
                test("TLS over WSS delivers refusal, drag and next click in order") {
                    pointerDelivery(requireNotNull(live).also { check(it.viaRelay) })
                }
            } else {
                test("direct route authenticates during cooldown, no contact with relay") {
                    val c = connect(false,false)
                    check(events.poll(6,TimeUnit.SECONDS) == "online" && !c.viaRelay && calls.get() == 0)
                    ping(c)
                }
                test("direct TLS delivers refusal, drag and next click in order") {
                    val c = requireNotNull(live)
                    try { check(!c.viaRelay); pointerDelivery(c) } finally { c.disconnect() }
                }
                test("manual retry stays blocked for relay-only and reconnects on LAN with the same pairing") {
                    val screen = runner.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                    act = screen
                    Prefs.savePc(saved)
                    Prefs.setRelayFor(pin, relay.copy(only = true))
                    val gate = Hub::class.java.getDeclaredField("relayDelays").run { isAccessible = true; get(Hub) as RelayRetryGate }
                    ui { gate.record(pin,clock(),65000,429); Hub.connectSaved(saved) }
                    awaitCondition { Hub.connectingTo(pin) && Hub.conn == null && Hub.lastError.contains("ограничил") }
                    ui { screen.openUtility(RelaySettingsPage(screen,pin)) }
                    shot("retry-hold")
                    ui { checkHeader(screen) }
                    ui { Hub.connectSaved(saved) }
                    runner.waitForIdleSync()
                    check(Hub.conn == null && gate.remaining(pin,clock()) > 0)
                    Prefs.setRelayFor(pin,relay)
                    ui { Hub.connectSaved(saved) }
                    awaitCondition { Hub.state == Hub.State.ONLINE }
                    check(Hub.connectedId == pin && Hub.conn?.viaRelay == false && Hub.lastError.isBlank())
                    check(Prefs.pcById(pin)?.key == saved.key && gate.remaining(pin,clock()) > 0)
                    ui { screen.openUtility(RelaySettingsPage(screen,pin)) }
                    shot("relay-lan")
                    ui { screen.showDevices() }
                    shot("devices-lan")
                    ui {
                        checkHeader(screen)
                        val content = shown(screen.window.decorView)
                        check(content.any { it.text.toString() == "Доступ через интернет" })
                        check(content.count { it.text.toString() == saved.name } == 1)
                        check(content.none { it.text.toString() == "Включить" })
                        check(content.none { it is EditText })
                    }
                }
                test("same-name PCs at one address are distinguished and access opens the active one") {
                    val screen = requireNotNull(act)
                    val otherId = if (pin.startsWith('e')) "f".repeat(64) else "e".repeat(64)
                    val other = SavedPc(saved.host,saved.name,saved.key,emptyList(), otherId)
                    try {
                        ui {
                            Prefs.savePc(other)
                            screen.openUtility(DevicePage(screen, "Устройства"))
                        }
                        shot("devices-two")
                        ui {
                            val labels = shown(screen.window.decorView)
                            check(labels.count { it.text.toString() == "Включить" } == 1)
                            check(labels.any { it.text.contains(pin.take(8)) } && labels.any { it.text.contains(otherId.take(8)) })
                            var entry = labels.single { it.text.toString() == "Доступ через интернет" } as View
                            while (!entry.isClickable) entry = entry.parent as View
                            entry.performClick()
                        }
                        runner.waitForIdleSync()
                        ui {
                            val labels = shown(screen.window.decorView)
                            check(labels.any { it.text.contains(pin.take(8)) })
                            check(labels.none { it.text.contains(otherId.take(8)) })
                        }
                    } finally {
                        Prefs.removePc(other)
                        Prefs.savePc(saved)
                    }
                }
                val replies = LinkedBlockingQueue<JSONObject>()
                val observer = object : Hub.Observer {
                    override fun onHub(ev: String, data: Any?) {
                        if (ev == "json" && data is JSONObject &&
                            (data.optString("t").startsWith("test.youtube.") || data.optString("t") == "youtube.state")) replies.offer(data)
                    }
                }
                fun answer(type: String): JSONObject {
                    val end = clock() + 4000L
                    while (clock() < end) {
                        val result = replies.poll(100, TimeUnit.MILLISECONDS) ?: continue
                        if (result.optString("t") == type) return result
                    }
                    error("No reply for $type")
                }
                fun count(): Int {
                    ui { Hub.send("test.youtube.count") }
                    return answer("test.youtube.count").getInt("count")
                }
                Hub.observe(observer)
                try {
                    lateinit var page: YouTubePage
                    test("extension offline: Firefox setup steps replace the empty player") {
                        val screen = requireNotNull(act)
                        ui { page = YouTubePage(screen); screen.openUtility(page) }
                        check(!answer("youtube.state").getBoolean("extensionConnected"))
                        shot("youtube-connect")
                        ui {
                            val labels = shown(page.root)
                            check(labels.any { it.text.contains("Ctrl+Shift+A") })
                            check(labels.none { it is EditText })
                        }
                    }
                    test("revoked YouTube permission stops polling and rejects stale state") {
                        ui { Hub.send("test.youtube.configure", "enabled" to false, "search" to false) }
                        awaitCondition { Hub.allow.has("youtube") && !Hub.can("youtube") }
                        runner.waitForIdleSync()
                        val before = count()
                        check(before > 0)
                        ui { page.onHub("json", JSONObject().put("t","youtube.state").put("connected",true)) }
                        shot("youtube-denied")
                        ui {
                            val labels = shown(page.root)
                            check(labels.any { it.text.contains("ПК запретил") })
                            check(labels.none { it is EditText })
                        }
                        Thread.sleep(3200)
                        check(count() == before)
                    }
                    test("granting access resumes requests and sends search without an active video") {
                        replies.clear()
                        ui { Hub.send("test.youtube.configure", "enabled" to true, "search" to true) }
                        check(answer("youtube.state").getBoolean("extensionConnected"))
                        shot("youtube-search")
                        ui {
                            val labels = shown(page.root)
                            check(labels.none { it.text.toString() == "Далее" || it.text.toString().equals("Результаты поиска", true) })
                            labels.filterIsInstance<EditText>().single().setText("Тестовый поиск")
                            labels.single { it.text.toString() == "Найти" }.performClick()
                        }
                        answer("test.youtube.searched")
                        ui {
                            val field = shown(page.root).filterIsInstance<EditText>().single()
                            field.requestFocus()
                            field.setSelection(field.text.length)
                            field.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                                .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                        }
                        fun keyboardVisible(): Boolean {
                            var visible = false
                            ui { visible = ViewCompat.getRootWindowInsets(page.root)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
                            return visible
                        }
                        awaitCondition { keyboardVisible() }
                        shot("youtube-keyboard")
                        ui { shown(page.root).filterIsInstance<EditText>().single().onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) }
                        answer("test.youtube.searched")
                        awaitCondition { !keyboardVisible() }
                    }
                    test("player reflects 15 percent, mute, speed and timeline, hardware seek key reaches Windows") {
                        replies.clear()
                        ui { Hub.send("test.youtube.player") }
                        awaitCondition {
                            val state = answer("youtube.state")
                            state.optString("videoId") == "abcdefghijk"
                        }
                        runner.waitForIdleSync()
                        fun control(name: String): View {
                            val matches = arrayListOf<View>()
                            page.root.findViewsWithText(matches,name,View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                            return matches.single { it.contentDescription == name }
                        }
                        ui {
                            val labels = shown(page.root)
                            val volumeLabel = labels.single { it.text.toString() == "15 %" }
                            check(volumeLabel.width >= volumeLabel.paint.measureText("100 %"))
                            check(labels.any { it.text.toString() == "1:07 / 1:02:05 · Без звука" })
                            check(labels.any { it.text.toString() == "Скорость 1,25×" })
                            check(control("Включить звук YouTube").isEnabled)
                            check(control("Пауза").isEnabled)
                            val volume = control("Громкость YouTube") as SeekBar
                            check(volume.progress == 15)
                            volume.requestRectangleOnScreen(android.graphics.Rect(0,0,volume.width,volume.height),true)
                        }
                        shot("youtube-volume")
                        ui {
                            val key = android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                            check(control("Громкость YouTube").onKeyDown(key, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, key)))
                        }
                        val updated = answer("test.youtube.volume").getInt("volume")
                        check(updated in 16..100)
                        runner.waitForIdleSync()
                        ui {
                            check(shown(page.root).any { it.text.toString() == "$updated %" })
                            check(control("Выключить звук YouTube").isEnabled)
                        }
                    }
                    test("recreation keeps the selected PC and Back destination, without saving a draft key") {
                        val old = requireNotNull(act)
                        val draft = "not-a-key"
                        ui {
                            old.showDevices()
                            old.openUtility(RelaySettingsPage(old, pin))
                            shown(old.window.decorView).filterIsInstance<EditText>()
                                .single { it.contentDescription == "Секрет посредника" }.setText(draft)
                        }
                        val monitor = runner.addMonitor(MainActivity::class.java.name, null, false)
                        try {
                            ui { old.recreate() }
                            val restored = requireNotNull(monitor.waitForActivityWithTimeout(6000) as? MainActivity)
                            act = restored
                            runner.waitForIdleSync()
                            ui {
                                val fields = shown(restored.window.decorView)
                                check(fields.any { it.text.contains(pin.take(8)) })
                                check(fields.filterIsInstance<EditText>().single { it.contentDescription == "Секрет посредника" }
                                    .text.toString() == token)
                                restored.navigateBack()
                            }
                            runner.waitForIdleSync()
                            ui { check(shown(restored.window.decorView).any { it.text.toString() == "Подключить новый ПК" }) }
                        } finally { runner.removeMonitor(monitor) }
                    }
                } finally { Hub.unobserve(observer) }
            }
        } finally {
            live?.disconnect()
            ui { Hub.disconnect(); act?.finish() }
            runner.waitForIdleSync()
            Prefs.removePc(saved)
            Prefs.setRelayFor(pin, Prefs.PcRelay())
            Prefs.autoConnect = oldAuto
            sessionKey.fill(0)
        }
        runner.finish(if (report.any { it.startsWith("FAIL") }) Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply { putString("stream", "DONE " + report.size + " tests\n") })
    }
}
