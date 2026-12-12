package com.pocketlink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs

/** Audio capture starts only through the visible microphone page and ends on the same connection. */
class PhoneMicrophoneService : Service() {
    internal data class Status(val active: Boolean, val message: String, val level: Int? = null)
    private data class Request(val id: String, val device: String, val hold: Boolean)

    companion object {
        private const val Channel = "phone-microphone"
        private const val NotificationId = 24
        private var pending: Request? = null
        @Volatile internal var status = Status(false, "")
            private set

        private fun publish(value: Status) {
            status = value
            Hub.emit("microphone.local")
        }

        internal fun start(ctx: Context, device: String, hold: Boolean) {
            if (pending != null) return
            val request = Request(UUID.randomUUID().toString(), device, hold)
            pending = request
            publish(Status(true, "Подключаю микрофон к ПК…"))
            try {
                ctx.startForegroundService(Intent(ctx, PhoneMicrophoneService::class.java).putExtra("request", request.id))
            } catch (_: RuntimeException) {
                pending = null
                publish(Status(false, "Android запретил запуск. Откройте PocketLink и попробуйте снова."))
            }
        }

        internal fun stop(ctx: Context, holdOnly: Boolean = false) {
            val request = pending ?: return
            if (holdOnly && !request.hold) return
            pending = null
            publish(Status(false, "Микрофон остановлен"))
            ctx.stopService(Intent(ctx, PhoneMicrophoneService::class.java))
        }
    }

    private var request: Request? = null
    private var link: PcConnection? = null
    private var waiting = false
    private val capturing = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null
    private val timeout = Runnable {
        finishCapture("ПК не ответил. Проверьте подключение и готовность VB-CABLE в PocketLink на Windows.")
    }
    private val observer = object : Hub.Observer {
        override fun onHub(ev: String, data: Any?) {
            val current = request ?: return
            if (pending != current) return
            if (ev == "state" && (Hub.state != Hub.State.ONLINE || Hub.conn !== link)) {
                finishCapture("Микрофон остановлен: потеряна связь с ПК")
            } else if (ev == "config" && !Hub.can("microphone")) {
                finishCapture("Микрофон остановлен: на ПК отозвано разрешение")
            } else if (ev == "json" && data is JSONObject && waiting) {
                if (data.optString("t") == "denied" && data.optString("what") == "microphone") {
                    finishCapture("На ПК запрещён микрофон для этого телефона")
                } else if (data.optString("t") == "microphone.ready") {
                    val replyId = data.optString("requestId")
                    if (replyId.isNotEmpty() && replyId != current.id) return
                    waiting = false
                    Hub.main.removeCallbacks(timeout)
                    if (data.optBoolean("ok")) capture(current)
                    else finishCapture(data.optString("message").ifBlank { "ПК не смог открыть аудиовыход" })
                }
            }
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            finishCapture("Микрофон остановлен")
            return START_NOT_STICKY
        }
        val current = pending
        if (current == null || intent?.getStringExtra("request") != current.id) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (request != null) return START_NOT_STICKY
        request = current
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !Modules.enabled(this, "microphone") || Hub.state != Hub.State.ONLINE || !Hub.can("microphone")) {
            finishCapture("Проверьте разрешение на микрофон и подключение к ПК")
            return START_NOT_STICKY
        }
        link = Hub.conn
        val connection = link
        if (connection == null) {
            finishCapture("Нет связи с ПК")
            return START_NOT_STICKY
        }
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(Channel, "Микрофон PocketLink", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, NotificationId, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(this, NotificationId,
                Intent(this, PhoneMicrophoneService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(this, Channel)
                .setSmallIcon(Notifier.smallIcon(this))
                .setContentTitle("Микрофон PocketLink")
                .setContentText("Передача голоса на ПК")
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(0, "Остановить", stop).build())
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NotificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NotificationId, notification)
            }
        } catch (_: RuntimeException) {
            finishCapture("Android запретил запись. Запустите микрофон из открытого PocketLink.")
            return START_NOT_STICKY
        }
        Hub.observe(observer)
        waiting = true
        connection.sendJson(JSONObject().put("t", "microphone.start").put("device", current.device).put("requestId", current.id))
        Hub.main.postDelayed(timeout, 8000)
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun capture(current: Request) {
        val connection = link ?: return
        if (!capturing.compareAndSet(false, true)) return
        thread(name = "pl-microphone", isDaemon = true) {
            var input: AudioRecord? = null
            var error = "Android прервал запись. Проверьте системный доступ к микрофону."
            try {
                val minimum = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                check(minimum > 0)
                val audio = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 48000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 9600))
                input = audio
                recorder = audio
                check(audio.state == AudioRecord.STATE_INITIALIZED)
                if (!capturing.get()) return@thread
                audio.startRecording()
                check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                val frame = ByteArray(1920)
                var peak = 0
                var updated = 0L
                var zeroReads = 0
                while (capturing.get() && connection.isConnected) {
                    val count = audio.read(frame, 0, frame.size)
                    if (count < 0 || !capturing.get()) break
                    if (count == 0) {
                        if (++zeroReads >= 20) break
                        Thread.sleep(20)
                        continue
                    }
                    zeroReads = 0
                    connection.sendMicrophone(frame.copyOf(count))
                    for (i in 0 until count - 1 step 2) {
                        val sample = (frame[i].toInt() and 255) or (frame[i + 1].toInt() shl 8)
                        peak = maxOf(peak, abs(sample))
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - updated >= 350) {
                        val level = (peak * 100 / 32768).coerceIn(0, 100)
                        Hub.main.post {
                            if (pending == current && capturing.get()) {
                                val message = if (level > 0) "Микрофон включён · звук передаётся" else "Микрофон включён · сигнала пока нет"
                                publish(Status(true, message, level))
                            }
                        }
                        updated = now
                        peak = 0
                    }
                }
                if (!connection.isConnected) error = "Микрофон остановлен: потеряна связь с ПК"
            } catch (_: Exception) {
                error = "Не удалось записать звук. Проверьте разрешение и освободите микрофон."
            } finally {
                runCatching { input?.stop() }
                runCatching { input?.release() }
                recorder = null
                if (capturing.getAndSet(false)) Hub.main.post {
                    if (pending == current) finishCapture(error)
                }
            }
        }
    }

    private fun finishCapture(message: String) {
        if (pending == request) {
            pending = null
            publish(Status(false, message))
        }
        stopSelf()
    }

    override fun onDestroy() {
        Hub.unobserve(observer)
        Hub.main.removeCallbacks(timeout)
        capturing.set(false)
        runCatching { recorder?.stop() }
        link?.stopMicrophone()
        if (pending == request) {
            pending = null
            publish(Status(false, "Микрофон остановлен"))
        }
        super.onDestroy()
    }
}
