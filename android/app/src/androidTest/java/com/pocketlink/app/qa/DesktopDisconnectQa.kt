package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import com.pocketlink.app.Hub
import com.pocketlink.app.MainActivity
import com.pocketlink.app.Prefs
import java.io.File

internal object DesktopDisconnectQa {
    fun run(runner: Instrumentation, options: Bundle) {
        check(android.os.Build.MODEL.contains("sdk", true) || android.os.Build.FINGERPRINT.contains("generic"))
        val context = runner.targetContext
        Hub.init(context)
        val previousAutoConnect = Prefs.autoConnect
        val folder = File(context.getExternalFilesDir(null), "desktop-disconnect-qa").apply { mkdirs() }
        val marker = File(folder, "ready.txt")
        val report = File(folder, "report.txt")
        marker.delete()
        Prefs.autoConnect = false
        val activity = runner.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        fun waitFor(state: Hub.State) {
            val deadline = SystemClock.elapsedRealtime() + 15000
            while (Hub.state != state) {
                check(SystemClock.elapsedRealtime() < deadline) { "Expected $state, got ${Hub.state}" }
                Thread.sleep(100)
            }
        }
        var result: String
        try {
            val saved = Prefs.pcByHost("127.0.0.1")
            Hub.connect("127.0.0.1", if (saved?.key == null) options.getString("pairing") else null)
            waitFor(Hub.State.ONLINE)
            marker.writeText("ready")
            waitFor(Hub.State.OFF)
            Thread.sleep(4000)
            check(Hub.state == Hub.State.OFF) { "Phone reconnected after the Windows user disconnected it" }
            check(Prefs.pcByHost("127.0.0.1")?.key != null) { "Disconnect erased pairing" }
            Hub.connect("127.0.0.1", null)
            waitFor(Hub.State.ONLINE)
            result = "PASS Windows owner disconnect stops Android reconnect, preserves pairing and permits manual reconnect"
        } catch (e: Throwable) {
            result = "FAIL ${e.message}"
        } finally {
            Hub.disconnect()
            Prefs.autoConnect = previousAutoConnect
            runner.runOnMainSync { activity.finish() }
        }
        report.writeText(result)
        runner.finish(if (result.startsWith("PASS")) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", result + "\n") })
    }
}
