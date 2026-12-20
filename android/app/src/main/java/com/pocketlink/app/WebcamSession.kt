package com.pocketlink.app

import android.Manifest
import org.json.JSONObject
import java.util.UUID

/** One user gesture, one foreground permission check, one reply from the same PC. */
internal class WebcamSession(
    private val act: MainActivity,
    private val visible: () -> Boolean,
    private val facing: () -> String,
    private val display: Boolean = false,
    private val changed: () -> Unit,
    private val problem: (String) -> Unit
) {
    // A rotating display replaces its video surface, not this token. No Activity
    // or View goes into the foreground service.
    private val displayOwner = if (display) Any() else null
    private var target: PcConnection? = null
    private var permission: Any? = null
    private var request: String? = null
    // A hidden self-view stays hidden across surface rotation, only for this camera run.
    var hiddenPreviewId: String? = null
    val waiting get() = target != null
    val ownsCamera get() = displayOwner != null && PhoneCameraService.belongsTo(displayOwner)
    val available get() = Hub.state == Hub.State.ONLINE && Modules.available(act, "camera")
    val allowed get() = available && Hub.can("camera")

    private val timeout = Runnable {
        if (waiting) {
            cancel(true)
            problem(act.getString(R.string.camera_timeout))
            changed()
        }
    }

    fun prepare() {
        if (!visible() || waiting || PhoneCameraService.active || !available) return
        if (!allowed) {
            problem(act.getString(R.string.camera_denied_pc))
            return
        }
        target = Hub.conn ?: return
        val gesture = Any()
        permission = gesture
        changed()
        act.askPerms(arrayOf(Manifest.permission.CAMERA)) {
            if (permission !== gesture) return@askPerms
            permission = null
            when {
                !valid() -> cancel(false)
                !Features.granted(Manifest.permission.CAMERA) -> {
                    cancel(false)
                    problem(act.getString(R.string.camera_denied_phone))
                }
                else -> {
                    request = UUID.randomUUID().toString()
                    Hub.send("camera.prepare", "requestId" to request)
                    Hub.main.postDelayed(timeout, 15_000)
                }
            }
            changed()
        }
    }

    private fun valid() = visible() && target === Hub.conn && allowed && !PhoneCameraService.active

    private fun cancel(notify: Boolean) {
        Hub.main.removeCallbacks(timeout)
        if (notify && request != null && target === Hub.conn && Hub.state == Hub.State.ONLINE)
            Hub.send("camera.stop", "requestId" to request)
        permission = null
        target = null
        request = null
    }

    fun stop() {
        if (waiting) cancel(true)
        else if (PhoneCameraService.active) {
            PhoneCameraService.stop(act)
            Hub.send("camera.stop", "requestId" to UUID.randomUUID().toString())
        }
        changed()
    }

    fun close() {
        cancel(true)
        // Do not tear down the independent webcam when leaving a display.
        if (ownsCamera) stop()
    }

    fun onHub(event: String, data: Any?) {
        when (event) {
            "state", "config", "modules" -> {
                if (waiting && !valid()) cancel(target === Hub.conn && !PhoneCameraService.active)
                if (ownsCamera && !allowed) PhoneCameraService.stop(act)
            }
            "camera.local" -> Unit
            "camera.display.error" -> {
                if (data !is PhoneCameraService.DisplayError || data.owner !== displayOwner ||
                    !visible() || waiting || PhoneCameraService.active) return
                problem(data.text)
            }
            "json" -> {
                if (data !is JSONObject || request == null || target !== Hub.conn) return
                when (data.optString("t")) {
                    "webcam.state" -> {
                        val id = data.optString("requestId")
                        // Only the standalone page supports old PCs without echo.
                        val ready = data.optBoolean("ready")
                        if (id != request && (id.isNotEmpty() || (display && ready))) return
                        val start = ready && valid()
                        cancel(ready && !start && !PhoneCameraService.active)
                        if (start) {
                            if (!PhoneCameraService.start(act, facing(), displayOwner))
                                problem("Не удалось запустить камеру. Повторите из приложения.")
                        } else if (!ready && visible()) {
                            problem(data.optString("message").ifBlank { "Камера на ПК не готова." })
                        }
                    }
                    "denied" -> {
                        if (data.optString("what") != "camera") return
                        cancel(false)
                        problem(act.getString(R.string.camera_denied_pc))
                    }
                    else -> return
                }
            }
            else -> return
        }
        changed()
    }
}
