package com.pocketlink.app

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal class RelayTunnel(private val readyTimeoutMs: Long = 12_000, private val makeClient: () -> OkHttpClient = {
    OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .pingInterval(20, TimeUnit.SECONDS).build()
}) : Closeable {
    class Failure(message: String) : IOException(message)

    private val closed = AtomicBoolean(false)
    @Volatile var refusal = 0
        private set
    fun queuedBytes() = websocket?.queueSize() ?: 0L
    @Volatile private var websocket: WebSocket? = null
    @Volatile private var local: Socket? = null
    @Volatile private var listening: ServerSocket? = null
    @Volatile private var client: OkHttpClient? = null
    private val ready = CountDownLatch(1)
    @Volatile private var failure: String? = null
    @Volatile private var opened = false

    fun connect(url: String, room: String, token: String): Socket {
        require(url.startsWith("wss://") && room.matches(Regex("[a-f0-9]{32}")) && token.matches(Regex("[a-f0-9]{64}")))
        val request = Request.Builder().url(url.trimEnd('/') + "/room/" + room)
            .header("X-PocketLink-Role", "phone").header("X-PocketLink-Token", token).build()
        if (closed.get()) throw Failure("Подключение отменено")
        val service = makeClient()
        client = service
        if (closed.get()) { releaseClient(); throw Failure("Подключение отменено") }
        val channel = service.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { opened = true }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text == "ready") ready.countDown() else close()
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try { local?.getOutputStream()?.write(bytes.toByteArray()) ?: throw IOException("Local tunnel closed") }
                catch (_: IOException) { close() }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (closed.get()) return
                refusal = response?.code ?: 0
                if (failure == null) failure = when (t) {
                    is UnknownHostException -> "Не найден адрес посредника. Проверьте сеть и имя сервера."
                    is SSLException -> "Не удалось проверить защищённое соединение с посредником. Проверьте адрес и дату на телефоне."
                    is SocketTimeoutException -> "Посредник не ответил вовремя. Проверьте интернет на телефоне."
                    else -> "Нет связи с посредником. Проверьте интернет и адрес сервера."
                }
                close()
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (failure == null) failure = "Посредник закрыл соединение. Проверьте, запущен ли PocketLink на ПК."
                close()
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close() }
        })
        websocket = channel
        if (closed.get()) channel.cancel()
        val answered = try { ready.await(readyTimeoutMs, TimeUnit.MILLISECONDS) }
            catch (e: InterruptedException) { close(); Thread.currentThread().interrupt(); throw Failure("Подключение прервано") }
        if (!answered || closed.get() || failure != null) {
            val hint = failure ?: when {
                opened -> "Посредник доступен, но ПК не подключился. Проверьте питание ПК и доступ вне дома в PocketLink на Windows."
                else -> "Посредник не ответил вовремя. Проверьте интернет и адрес сервера."
            }
            close()
            throw Failure(hint)
        }
        val loopback = InetAddress.getByName("127.0.0.1")
        val server = ServerSocket().apply { bind(InetSocketAddress(loopback, 0)); soTimeout = 5000 }
        listening = server
        val socket = Socket()
        try {
            if (closed.get()) throw Failure("Подключение отменено")
            socket.connect(InetSocketAddress(loopback, server.localPort), 3000)
            local = server.accept().apply { tcpNoDelay = true }
            if (closed.get()) { local?.close(); throw Failure("Подключение отменено") }
        } catch (e: Exception) {
            socket.close()
            close()
            throw e
        } finally {
            server.close()
            listening = null
        }
        thread(name = "pl-relay", isDaemon = true) {
            try {
                val input = local!!.getInputStream()
                val buffer = ByteArray(32768)
                while (!closed.get()) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    val ws = websocket ?: break
                    // A fast file producer must wait for the bounded WebSocket queue,
                    // not turn ordinary backpressure into a broken PC connection.
                    if (ws.queueSize() > 2 * 1024 * 1024) {
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                        while (!closed.get() && ws.queueSize() > 512 * 1024 && System.nanoTime() < deadline)
                            Thread.sleep(10)
                        if (closed.get()) break
                        if (ws.queueSize() > 512 * 1024) { failure = "Relay outbound queue stalled"; break }
                    }
                    if (!ws.send(buffer.toByteString(0, count))) { failure = "Relay send rejected"; break }
                }
            } catch (_: IOException) {
            } finally { close() }
        }
        return socket
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ready.countDown()
        runCatching { local?.close() }
        runCatching { listening?.close() }
        websocket?.cancel()
        releaseClient()
    }

    private fun releaseClient() {
        client?.connectionPool?.evictAll()
        client?.dispatcher?.executorService?.shutdown()
    }
}
