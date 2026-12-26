package com.pocketlink.app

import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread

/**
 * Куда писать входящий файл. [finish] вызывается ровно один раз: success = true, если файл получен целиком,
 * иначе нужно удалить недокачанные данные.
 */
class IncomingTarget(val stream: OutputStream, private val onFinish: (success: Boolean) -> Unit) {
    private val done = AtomicBoolean(false)

    /** Безопасно вызывать повторно: сработает только первый вызов. */
    fun finish(success: Boolean) {
        if (done.compareAndSet(false, true)) onFinish(success)
    }
}

/** Состояние одной передачи файла (для списка передач). */
class Transfer(val id: String, val incoming: Boolean, val name: String, val size: Long) {
    @Volatile var done = 0L
    @Volatile var detail = ""
    // Only the in-memory history retains this routing hint after the durable copy is removed.
    @Volatile internal var recipient: String? = null
    @Volatile var state = "active"

    // A definite storage failure needs user action. A transient I/O failure
    // gets three attempts per connection, then stays in the durable outbox.
    internal fun nextUploadRetry(failures: Int): Long? {
        if (state != "failed" || detail.isNotEmpty()) return null
        if (failures in 1..3) return 1500L shl (failures - 1)
        detail = "ПК не подтвердил получение. Проверьте подключение и доступ к папке загрузок на ПК."
        return null
    }
}

/**
 * Одно соединение с ПК. После закрытия объект не переиспользуется, для нового подключения создаётся новый.
 * Все команды идут по TLS. Движения объединяются только между соседними командами.
 * Все колбэки Listener приходят из сетевых потоков, не из UI.
 */
class PcConnection internal constructor(private val listener: Listener, private val relayFactory: () -> RelayTunnel) {
    constructor(listener: Listener) : this(listener, { RelayTunnel() })
    @Volatile var viaUsb = false
        private set
    @Volatile var viaRelay=false
        private set

    interface Listener {
        fun onConnected(host: String)
        fun onDisconnected(reason: String)
        fun onAuthFailed(reason: Int)
        fun onClipboard(text: String)
        fun onJson(msg: JSONObject)
        fun onScreen(jpeg: ByteArray)
        fun onScreenVideo(packet: ByteArray) {}
        fun onTablet(packet: ByteArray) {}
        fun onTransfer(t: Transfer)

        /** Вернуть null, если файл принять нельзя. */
        fun openIncomingFile(name: String, size: Long): IncomingTarget?
    }

    private class Incoming(val target: IncomingTarget, val tr: Transfer) {
        var lastReport = 0L
    }

    private val incoming = HashMap<Int, Incoming>()
    private val closed = AtomicBoolean(false)

    @Volatile
    var isConnected = false
        private set

    @Volatile private var authenticatedPc = ""
    internal fun connectedTo(fingerprint: String) =
        isConnected && !closed.get() && fingerprint.isNotEmpty() && authenticatedPc.equals(fingerprint, ignoreCase = true)

    @Volatile private var socket: Socket? = null
    @Volatile private var tunnel: RelayTunnel? = null
    val attemptedRelay get() = tunnel != null
    @Volatile var relayOnly = false
        private set
    val relayRefusal get() = tunnel?.refusal ?: 0
    private var downloads: ResumableDownload? = null
    private var out: OutputStream? = null
    private val writeLock = Any()


    private val control = Executors.newSingleThreadExecutor { r -> Thread(r, "pl-ctl").apply { isDaemon = true } }
    private val fileExec = Executors.newSingleThreadExecutor { r -> Thread(r, "pl-file").apply { isDaemon = true } }
    private val nextFileId = AtomicInteger(1)
    private val microphoneSending = AtomicBoolean(false)
    private val microphonePending = java.util.ArrayDeque<ByteArray>()
    private val cameraSending = AtomicBoolean(false)
    val cameraBusy: Boolean get() = cameraSending.get() || !isConnected || (viaRelay && (tunnel?.queuedBytes() ?: 0L) > 131072L)
    private val cameraExec = Executors.newSingleThreadExecutor { r -> Thread(r, "pl-camera-send").apply { isDaemon = true } }
    private val audioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "pl-audio").apply { isDaemon = true } }
    private val uploadReplies = ConcurrentHashMap<String, CompletableFuture<JSONObject>>()
    private val activeUploads = ConcurrentHashMap.newKeySet<String>()
    private val cancelledUploads = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastReceive = android.os.SystemClock.elapsedRealtime()
    @Volatile private var healthDeadline = Long.MAX_VALUE

    private class Motion(val type: Int, var dx: Int, var dy: Int)
    private val orderLock = Any()
    private var pendingMotion: Motion? = null

    // ---------- подключение ----------

    /** mode: Proto.AUTH_PIN (secret = код) или Proto.AUTH_KEY (secret = ключ устройства). */
    fun connect(host: String, mode: Int, secret: ByteArray, deviceId: String, deviceName: String, fingerprint: String,
                permitRelay: Boolean = true, usb: Boolean = false) {
        if (closed.get()) return
        thread(name = "pl-connect", isDaemon = true) {
            try {
                // USB never accepts a pairing code or falls through to a relay.
                if (usb && mode != Proto.AUTH_KEY) throw IOException("Pair first")
                val relay = if (!usb && mode == Proto.AUTH_KEY) Prefs.relayFor(fingerprint) else Prefs.PcRelay()
                val relayEnabled = relay.enabled && mode == Proto.AUTH_KEY
                relayOnly = relayEnabled && relay.only
                val route = connectionRoute(relayEnabled, relayOnly,
                    relayEnabled && !relayOnly && LocalNetwork.hasLocalRoute(host), permitRelay)
                if (closed.get()) return@thread
                if (route == ConnectionRoute.WAIT) throw IOException("Relay retry pending")

                fun openTunnel(): Socket {
                    if (closed.get()) throw IOException("Cancelled")
                    val transport = relayFactory()
                    tunnel = transport
                    if (closed.get()) { transport.close(); throw IOException("Cancelled") }
                    return transport.connect(relay.url, relay.room, relay.token)
                }

                var throughRelay = route == ConnectionRoute.RELAY
                val raw = if (throughRelay) openTunnel() else {
                    val direct = if (usb) Socket() else LocalNetwork.socket(host)
                    // Publish the socket before connect so a network change cancels it immediately.
                    socket = direct
                    if (closed.get()) { direct.close(); return@thread }
                    try {
                        val endpoint = if (usb) InetSocketAddress("127.0.0.1", Proto.TABLET_USB_PORT)
                            else InetSocketAddress(host, Proto.TCP_PORT)
                        direct.connect(endpoint, if (relayEnabled) 1800 else 2500)
                        direct
                    } catch (e: IOException) {
                        direct.close()
                        if (closed.get() || route != ConnectionRoute.LOCAL_THEN_RELAY) throw e
                        throughRelay = true
                        openTunnel()
                    }
                }
                socket = raw
                if (closed.get()) { raw.close(); return@thread }
                raw.tcpNoDelay = true
                raw.keepAlive = true
                // A TLS identity failure below must never be treated as a reason to bypass certificate checking.
                raw.soTimeout = 5000
                val s = PinnedTls.connect(raw, host, fingerprint)
                socket = s
                if (closed.get()) { s.close(); return@thread }
                val monitored = object : java.io.FilterInputStream(s.getInputStream()) {
                    override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                        val received = super.read(buffer, offset, count)
                        if (received > 0) { lastReceive = android.os.SystemClock.elapsedRealtime(); healthDeadline = Long.MAX_VALUE }
                        return received
                    }
                    override fun read(): Int {
                        val value = super.read()
                        if (value >= 0) { lastReceive = android.os.SystemClock.elapsedRealtime(); healthDeadline = Long.MAX_VALUE }
                        return value
                    }
                }
                val input = DataInputStream(monitored)
                out = s.getOutputStream()

                val (type, nonce) = readFrame(input)
                if (type != Proto.CHALLENGE || nonce.size != 16) throw IOException("bad handshake")

                val mac = Mac.getInstance("HmacSHA256")
                    .apply { init(SecretKeySpec(secret, "HmacSHA256")) }
                    .doFinal(nonce)
                val idB = deviceId.take(60).toByteArray(Charsets.UTF_8)
                val nameB = deviceName.take(30).toByteArray(Charsets.UTF_8)
                val auth = ByteBuffer.allocate(1 + 1 + idB.size + 1 + nameB.size + mac.size)
                    .put(mode.toByte())
                    .put(idB.size.toByte()).put(idB)
                    .put(nameB.size.toByte()).put(nameB)
                    .put(mac).array()
                writeFrame(Proto.AUTH, auth)

                val (rType, rData) = readFrame(input)
                if (rType == Proto.AUTH_FAIL) {
                    val reason = if (rData.isNotEmpty()) rData[0].toInt() else Proto.FAIL_PIN
                    if (closed.compareAndSet(false, true)) {
                        cleanup()
                        listener.onAuthFailed(reason)
                    }
                    return@thread
                }
                if (rType != Proto.AUTH_OK || rData.size < 10) throw IOException("bad auth reply")

                s.soTimeout = 45000 // Backup read timeout; the independent heartbeat watchdog reconnects earlier.

                if (closed.get()) { s.close(); return@thread }
                viaUsb = usb
                viaRelay = throughRelay
                authenticatedPc = fingerprint
                isConnected = true
                lastReceive = android.os.SystemClock.elapsedRealtime()
                downloads = ResumableDownload(Hub.app, fingerprint, { message ->
                    if (viaRelay && message.optString("t")=="download.offset")
                        message.put("budgetKiB",InternetPolicy.current.fileKiB)
                    sendJson(message)
                }, listener::onTransfer)
                listener.onConnected(host)
                startKeepAlive()

                while (!closed.get()) {
                    val (t, d) = readFrame(input)
                    when (t) {
                        Proto.CLIPBOARD -> listener.onClipboard(String(d, Charsets.UTF_8))
                        Proto.FILE_START -> startIncoming(d)
                        Proto.FILE_CHUNK -> chunkIncoming(d)
                        Proto.FILE_END -> endIncoming(d)
                        0x35 -> downloads?.chunk(d)
                        Proto.SCREEN -> listener.onScreen(d)
                        Proto.SCREEN_VIDEO -> listener.onScreenVideo(d)
                        Proto.TABLET -> listener.onTablet(d)
                        Proto.MSG -> {
                            val o = try { JSONObject(String(d, Charsets.UTF_8)) } catch (_: Exception) { null }
                            if (o != null) {
                                if (o.optString("t").startsWith("download.")) downloads?.message(o)
                                if (o.optString("t").startsWith("upload.")) {
                                    uploadReplies.remove(o.optString("id"))?.complete(o)
                                }
                                listener.onJson(o)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                close(describe(e))
            }
        }
    }

    private fun describe(e: Exception) = when (e) {
        is SSLHandshakeException -> "Не удалось подтвердить сертификат ПК. Проверь код и версию PocketLink."
        is RelayTunnel.Failure -> e.message ?: "Не удалось открыть соединение через интернет"
        is SocketTimeoutException -> if (attemptedRelay) "Посредник доступен, но ПК не ответил вовремя" else "Нет ответа от ПК"
        is ConnectException, is NoRouteToHostException -> "Не удалось подключиться к ПК"
        else -> "Соединение потеряно"
    }

    fun disconnect() = close(null)
    fun invalidate(reason: String) = close(reason)
    fun checkNow() {
        if (!isConnected || closed.get()) return
        if (android.os.SystemClock.elapsedRealtime() - lastReceive > 5000) healthDeadline = android.os.SystemClock.elapsedRealtime() + 3000
        thread(name="pl-health-probe",isDaemon=true) { runCatching { writeFrame(Proto.PING, ByteArray(0)) } }
    }

    private fun cleanup() {
        isConnected = false
        runCatching { socket?.close() }
        tunnel?.close()
        downloads?.close()
        control.shutdownNow()
        fileExec.shutdownNow()
        audioExec.shutdownNow()
        synchronized(microphonePending){microphonePending.clear()}
        cameraExec.shutdownNow()
        for (reply in uploadReplies.values) reply.completeExceptionally(IOException("Connection closed"))
        uploadReplies.clear()
        synchronized(orderLock) { pendingMotion = null }
        abortAllIncoming()
    }

    private fun close(reason: String?) {
        if (!closed.compareAndSet(false, true)) return
        isConnected = false
        // TLS close can flush bytes and block; never perform it on Android's UI thread.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            thread(name="pl-close",isDaemon=true) { cleanup() }
        else cleanup()
        if (reason != null) listener.onDisconnected(reason)
    }

    // ---------- входящие файлы (ПК -> телефон) ----------

    private fun startIncoming(d: ByteArray) {
        if (d.size <= 12) return
        val bb = ByteBuffer.wrap(d)
        val id = bb.getInt()
        val size = bb.getLong()
        val name = sanitizeName(String(d, 12, d.size - 12, Charsets.UTF_8))

        val previous = synchronized(incoming) { incoming.remove(id) }
        if (previous != null) abortIncoming(previous)

        val tooMany = synchronized(incoming) { incoming.size >= MAX_INCOMING }
        val tr = Transfer("i$id", true, name, size)
        if (tooMany || size < 0 || size > MAX_INCOMING_SIZE) {
            tr.state = "failed"; listener.onTransfer(tr)
            return
        }
        val target = try { listener.openIncomingFile(name, size) } catch (e: Exception) { null }
        if (target == null) {
            tr.state = "failed"; listener.onTransfer(tr)
            return
        }
        synchronized(incoming) { incoming[id] = Incoming(target, tr) }
        listener.onTransfer(tr)
    }

    private fun chunkIncoming(d: ByteArray) {
        if (d.size <= 4) return
        val id = ByteBuffer.wrap(d).getInt()
        val inc = synchronized(incoming) { incoming[id] } ?: return
        val n = d.size - 4
        if (inc.tr.done + n > inc.tr.size) {
            failIncoming(id, inc)
            return
        }
        try {
            inc.target.stream.write(d, 4, n)
        } catch (e: IOException) {
            failIncoming(id, inc)
            return
        }
        inc.tr.done += n
        val now = System.currentTimeMillis()
        if (now - inc.lastReport > 250) {
            inc.lastReport = now
            listener.onTransfer(inc.tr)
        }
    }

    private fun endIncoming(d: ByteArray) {
        if (d.size < 4) return
        val id = ByteBuffer.wrap(d).getInt()
        val inc = synchronized(incoming) { incoming.remove(id) } ?: return
        var ok = inc.tr.done == inc.tr.size
        try { inc.target.stream.close() } catch (e: IOException) { ok = false }
        try { inc.target.finish(ok) } catch (_: Exception) { ok = false }
        inc.tr.state = if (ok) "done" else "failed"
        listener.onTransfer(inc.tr)
    }

    private fun failIncoming(id: Int, inc: Incoming) {
        synchronized(incoming) { incoming.remove(id) }
        abortIncoming(inc)
        inc.tr.state = "failed"
        listener.onTransfer(inc.tr)
    }

    private fun abortIncoming(inc: Incoming) {
        runCatching { inc.target.stream.close() }
        runCatching { inc.target.finish(false) }
    }

    private fun abortAllIncoming() {
        val all = synchronized(incoming) {
            val copy = incoming.values.toList()
            incoming.clear()
            copy
        }
        if (all.isEmpty()) return
        thread(name = "pl-abort", isDaemon = true) {
            all.forEach { abortIncoming(it); it.tr.state = "failed"; listener.onTransfer(it.tr) }
        }
    }

    private fun sanitizeName(raw: String): String {
        var n = raw.substringAfterLast('/').substringAfterLast('\\')
        n = n.filter { it >= ' ' && it !in "<>:\"|?*" }.trim().trimEnd('.')
        if (n.isEmpty()) n = "file"
        if (n.length <= 220) return n
        val ext = n.substringAfterLast('.', "").take(20).let { if (it.isEmpty()) "" else ".$it" }
        return n.substringBeforeLast('.', n).take(220 - ext.length) + ext
    }

    private companion object {
        const val MAX_INCOMING = 8
        const val MAX_INCOMING_SIZE = 8L * 1024 * 1024 * 1024
    }

    // ---------- кадры TCP ----------

    private fun readFrame(inp: DataInputStream): Pair<Int, ByteArray> {
        val len = inp.readInt()
        if (len < 1 || len > Proto.MAX_FRAME) throw IOException("bad frame length")
        val type = inp.readUnsignedByte()
        val data = ByteArray(len - 1)
        inp.readFully(data)
        return type to data
    }

    private fun writeFrame(type: Int, data: ByteArray) {
        val frame = ByteBuffer.allocate(5 + data.size)
            .putInt(1 + data.size).put(type.toByte()).put(data).array()
        synchronized(writeLock) {
            val o = out ?: throw IOException("not connected")
            o.write(frame)
            o.flush()
        }
    }

    /** Отправка из любого потока (в том числе главного) через единый поток управления. */
    private fun submit(block: () -> Unit) = synchronized(orderLock) {
        // Закрываем пачку до постановки нажатия в очередь. Иначе движение после
        // зажатия ЛКМ могло слиться с наведением, предшествующим зажатию.
        pendingMotion = null
        enqueue(block)
    }

    private fun enqueue(block: () -> Unit): Boolean {
        return try {
            control.execute {
                try { block() } catch (e: Exception) { close("Соединение потеряно") }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    private fun startKeepAlive() = thread(name = "pl-ping", isDaemon = true) {
        var checked = android.os.SystemClock.elapsedRealtime()
        var nextPing = checked
        while (!closed.get()) {
            try { Thread.sleep(1000) } catch (_: InterruptedException) { return@thread }
            val now = android.os.SystemClock.elapsedRealtime()
            // Give a live socket a chance to answer after Android wakes from deep sleep.
            if (now - checked > 10000) { lastReceive = now; healthDeadline = now + 5000 }
            checked = now
            if (now > healthDeadline || now - lastReceive > (if (Hub.uiVisible) 12000 else 25000)) { close("Восстанавливаю связь с ПК"); return@thread }
            if (now >= nextPing) {
                nextPing = now + 4000
                submit { writeFrame(Proto.PING, ByteArray(0)) }
            }
        }
    }

    // ---------- мышь ----------

    fun move(dx: Int, dy: Int) = motion(Proto.UDP_MOVE, dx, dy)
    fun scroll(dx: Int, dy: Int) = motion(Proto.UDP_SCROLL, dx, dy)

    private fun motion(type: Int, dx: Int, dy: Int) {
        if (!isConnected || (dx == 0 && dy == 0)) return
        synchronized(orderLock) {
            val last = pendingMotion
            if (last != null && last.type == type) {
                last.dx += dx
                last.dy += dy
                return
            }
            val batch = Motion(type, dx, dy)
            pendingMotion = batch
            enqueue {
                // После снятия пачки с очереди новые точки пишутся в следующую.
                // Не удерживаем блокировку UI во время записи в сеть.
                synchronized(orderLock) { if (pendingMotion === batch) pendingMotion = null }
                var x = batch.dx
                var y = batch.dy
                while ((x != 0 || y != 0) && !closed.get()) {
                    val a = x.coerceIn(-32767, 32767)
                    val b = y.coerceIn(-32767, 32767)
                    sendPointer(type, a, b)
                    x -= a
                    y -= b
                }
            }
        }
    }

    private fun sendPointer(type: Int, a: Int, b: Int) {
        val data = ByteBuffer.allocate(5).put(type.toByte()).putShort(a.toShort()).putShort(b.toShort()).array()
        writeFrame(Proto.POINTER, data)
    }

    // ---------- остальное (TCP) ----------

    fun button(button: Int, down: Boolean) {
        submit { writeFrame(Proto.BUTTON, byteArrayOf(button.toByte(), if (down) 1 else 0)) }
    }

    fun sendText(text: String): Boolean {
        if (!isConnected || text.isEmpty() || text.length > Proto.MAX_TYPED_UNITS) return false
        val bytes = text.toByteArray(Charsets.UTF_8)
        return bytes.size <= Proto.MAX_FRAME - 16 && submit { writeFrame(Proto.TEXT, bytes) }
    }

    fun sendMicrophone(bytes: ByteArray) {
        if(!isConnected||bytes.isEmpty()||bytes.size>9600||bytes.size%2!=0)return
        synchronized(microphonePending){
            // Absorb short TLS/file-transfer jitter, without an unbounded delayed voice queue.
            if(microphonePending.size>=3)microphonePending.removeFirst()
            microphonePending.addLast(bytes)
            if(!microphoneSending.compareAndSet(false,true))return
        }
        try{audioExec.execute {
            while(true){
                val chunk=synchronized(microphonePending){
                    if(microphonePending.isEmpty()){microphoneSending.set(false);null}else microphonePending.removeFirst()
                }?:return@execute
                try{writeFrame(Proto.MICROPHONE,chunk)}catch(e:IOException){
                    synchronized(microphonePending){microphonePending.clear();microphoneSending.set(false)}
                    close(describe(e));return@execute
                }
            }
        }}catch(_:RejectedExecutionException){synchronized(microphonePending){microphonePending.clear();microphoneSending.set(false)}}
    }

    internal fun stopMicrophone() {
        synchronized(microphonePending) { microphonePending.clear() }
        sendJson(JSONObject().put("t", "microphone.stop"))
    }

    fun sendCamera(jpeg: ByteArray, orientation: Int, mirrored: Boolean, onSent: ((Int) -> Unit)? = null) {
        if (!isConnected || jpeg.size > 900000 || !cameraSending.compareAndSet(false, true)) return
        try { cameraExec.execute {
            try {
                writeFrame(Proto.CAMERA, byteArrayOf(((orientation / 90) and 3).toByte(), if (mirrored) 1 else 0) + jpeg)
                onSent?.invoke(jpeg.size)
            }
            catch (error: IOException) { close(describe(error)) }
            finally { cameraSending.set(false) }
        } } catch (_: RejectedExecutionException) { cameraSending.set(false) }
    }

    fun sendClipboard(text: String): Boolean {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return isConnected && bytes.size <= Proto.MAX_FRAME - 16 && submit { writeFrame(Proto.CLIPBOARD, bytes) }
    }

    fun requestClipboard(text: String, id: Int): Boolean {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (!isConnected || bytes.size > Proto.MAX_FRAME - 16) return false
        return try {
            control.execute {
                try { writeFrame(Proto.CLIPBOARD_REQUEST, ByteBuffer.allocate(bytes.size + 4).putInt(id).put(bytes).array()) }
                catch (e: IOException) { close(describe(e)) }
            }
            true
        } catch (_: RejectedExecutionException) { false }
    }

    internal fun requestSharedText(text: String, id: Int): Boolean {
        if (!isConnected || id <= 0) return false
        val bytes = JSONObject().put("t","share.text").put("id",id).put("text",text)
            .toString().toByteArray(Charsets.UTF_8)
        return bytes.size <= Proto.MAX_FRAME - 16 && submit { writeFrame(Proto.MSG, bytes) }
    }

    fun sendJson(o: JSONObject) {
        val bytes = o.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > Proto.MAX_FRAME - 16) return
        submit { writeFrame(Proto.MSG, bytes) }
    }

    fun cancelUpload(id: String, notifyPeer: Boolean = true) {
        // A file cancelled before dispatch never reaches the worker's finally block.
        if (id in activeUploads) {
            cancelledUploads += id
            if (id !in activeUploads) cancelledUploads.remove(id)
        }
        uploadReplies.remove(id)?.completeExceptionally(IOException("Cancelled"))
        if (notifyPeer) sendJson(JSONObject().put("t", "upload.cancel").put("id", id))
    }

    fun cancelDownload(id: String) { downloads?.cancel(id) }

    fun upload(id: String, name: String, size: Long, hash: String, open: () -> InputStream?) {
        if (!activeUploads.add(id)) return
        try {
            fileExec.execute {
                val transfer = Transfer("u$id", false, name, size)
                val power = TransferPower.acquire()
                fun readReply(reply: JSONObject): JSONObject {
                    // Show only known reasons. Never render remote exception text or PC paths.
                    transfer.detail = when (reply.optString("reason")) {
                        "disk_full" -> "Освободите место на ПК и повторите отправку."
                        "storage_denied" -> "На ПК нет доступа к папке загрузок. Разрешите запись или выберите другую папку."
                        else -> ""
                    }
                    return reply
                }
                try {
                    if (closed.get() || id in cancelledUploads) throw IOException("Transfer interrupted")
                    listener.onTransfer(transfer)
                    val offsetReply = CompletableFuture<JSONObject>()
                    uploadReplies[id] = offsetReply
                    writeFrame(Proto.MSG, JSONObject().put("t", "upload.begin").put("id", id).put("name", name)
                        .put("size", size).put("hash", hash).toString().toByteArray(Charsets.UTF_8))
                    val offset = readReply(offsetReply.get(12, TimeUnit.SECONDS)).optLong("offset", -1)
                    if (offset < 0 || offset > size) throw IOException("Transfer rejected")
                    transfer.done = offset
                    // Disk errors can arrive while chunks are still flowing.
                    val completed = CompletableFuture<JSONObject>()
                    uploadReplies[id] = completed
                    fun checkReceiver() {
                        if (completed.isDone) {
                            readReply(completed.get())
                            throw IOException("Receiver stopped transfer")
                        }
                    }
                    val input = open() ?: run {
                        transfer.detail = "Копия файла на устройстве недоступна. Отмените передачу и выберите файл заново."
                        throw IOException("Source is unavailable")
                    }
                    input.use {
                        var skip = offset
                        while (skip > 0) {
                            val skipped = it.skip(skip)
                            if (skipped > 0) skip -= skipped
                            else { if (it.read() < 0) throw IOException("Source changed"); skip-- }
                        }
                        val buffer = ByteArray(65536 + 32)
                        id.toByteArray(Charsets.US_ASCII).copyInto(buffer)
                        var reported = 0L
                        val limit = if (viaRelay) InternetPolicy.current.fileKiB else 0
                        var nextChunk = 0L
                        while (transfer.done < size) {
                            checkReceiver()
                            if (closed.get() || id in cancelledUploads) throw IOException("Transfer interrupted")
                            val count = it.read(buffer, 32, minOf(65536L, size - transfer.done).toInt())
                            if (count <= 0) throw IOException("Source changed")
                            if (limit > 0) {
                                val wait = nextChunk - System.nanoTime()
                                if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait)
                                if (closed.get() || id in cancelledUploads) throw IOException("Transfer interrupted")
                                nextChunk = System.nanoTime() + InternetPolicy.intervalNs(count,limit)
                            }
                            writeFrame(Proto.RESUMABLE_CHUNK, buffer.copyOf(32 + count))
                            transfer.done += count
                            if (System.currentTimeMillis() - reported > 200) {
                                listener.onTransfer(transfer)
                                reported = System.currentTimeMillis()
                            }
                        }
                    }
                    if (closed.get() || id in cancelledUploads) throw IOException("Transfer interrupted")
                    checkReceiver()
                    transfer.state = "verifying"
                    listener.onTransfer(transfer)
                    writeFrame(Proto.MSG, JSONObject().put("t", "upload.finish").put("id", id).toString().toByteArray(Charsets.UTF_8))
                    if (!readReply(completed.get(120, TimeUnit.SECONDS)).optBoolean("ok")) throw IOException("Checksum verification failed")
                    transfer.state = "done"
                } catch (_: Exception) {
                    transfer.state = if (id in cancelledUploads) "cancelled" else "failed"
                } finally {
                    TransferPower.release(power)
                    uploadReplies.remove(id)
                    activeUploads.remove(id)
                    cancelledUploads.remove(id)
                    listener.onTransfer(transfer)
                }
            }
        } catch (_: RejectedExecutionException) { activeUploads.remove(id) }
    }

    /** Отправка файла в отдельном потоке, чтобы не блокировать мышь и кнопки. */
    fun sendFile(name: String, size: Long, stream: InputStream) {
        try {
            fileExec.execute { doSendFile(name, size, stream) }
        } catch (_: RejectedExecutionException) {
            runCatching { stream.close() }
        }
    }

    private fun doSendFile(name: String, size: Long, stream: InputStream) {
        val id = nextFileId.getAndIncrement()
        val tr = Transfer("o$id", false, name, size)
        listener.onTransfer(tr)
        try {
            stream.use { input ->
                val nameBytes = name.toByteArray(Charsets.UTF_8)
                writeFrame(
                    Proto.FILE_START,
                    ByteBuffer.allocate(12 + nameBytes.size).putInt(id).putLong(size).put(nameBytes).array()
                )
                val buf = ByteArray(64 * 1024)
                var lastReport = 0L
                while (true) {
                    val n = try { input.read(buf) } catch (_: IOException) { -2 }
                    if (n <= 0) break
                    writeFrame(Proto.FILE_CHUNK, ByteBuffer.allocate(4 + n).putInt(id).put(buf, 0, n).array())
                    tr.done += n
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 250) {
                        lastReport = now
                        listener.onTransfer(tr)
                    }
                }
                writeFrame(Proto.FILE_END, ByteBuffer.allocate(4).putInt(id).array())
                tr.state = if (tr.done == size) "done" else "failed"
                listener.onTransfer(tr)
            }
        } catch (e: Exception) {
            tr.state = "failed"
            listener.onTransfer(tr)
            close("Соединение потеряно")
        }
    }
}
