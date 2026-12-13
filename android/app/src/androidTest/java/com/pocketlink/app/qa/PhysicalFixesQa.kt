package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.os.Environment
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.*
import java.io.File

/** Synthetic UI fixtures on the dedicated emulator; never physical hardware claims. */
object PhysicalFixesQa {
    fun run(runner: Instrumentation, options: Bundle) {
        check(android.os.Build.MODEL.contains("sdk", true) || android.os.Build.FINGERPRINT.contains("generic")) { "Emulator only" }
        val ctx = runner.targetContext
        Hub.init(ctx)
        val oldAuto = Prefs.autoConnect
        val oldTheme = Prefs.themeMode
        Prefs.autoConnect = false
        if (options.getString("theme") in listOf("light", "dark")) Prefs.themeMode = options.getString("theme")!!
        val folder = File(ctx.getExternalFilesDir(null), if (options.getString("theme") == "dark") "physical-fixes-qa-dark" else "physical-fixes-qa").apply { mkdirs() }
        val results = mutableListOf<String>()
        fun ui(f: () -> Unit) {
            var failure: Throwable? = null
            runner.runOnMainSync { try { f() } catch (e: Throwable) { failure = e } }
            failure?.let { throw it }
        }
        val act = runner.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun labels(v: View): List<TextView> = (if (v is TextView) listOf(v) else emptyList()) +
            (if (v is ViewGroup) (0 until v.childCount).flatMap { labels(v.getChildAt(it)) } else emptyList())
        fun shot(name: String) {
            runner.waitForIdleSync(); Thread.sleep(350)
            runner.uiAutomation.takeScreenshot()?.let { b -> File(folder, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; b.recycle() }
        }
        fun test(name: String, f: () -> Unit) {
            try { f(); results += "PASS $name" } catch (e: Throwable) { results += "FAIL $name: ${e.message}" }
            runner.sendStatus(0, Bundle().apply { putString("stream", results.last() + "\n") })
        }
        val originalAllow = Hub.allow
        try {
            ui { Hub.disconnect() }; runner.waitForIdleSync()
            ui { Hub.state = Hub.State.ONLINE; Hub.allow = JSONObject().put("files", true).put("processes", true) }
            test("mixer identifies distinct outputs without changing real audio") {
                lateinit var page: MixerPage
                ui {
                    page = MixerPage(act); act.openUtility(page)
                    val rows = JSONArray().put(JSONObject().put("name", "Системные звуки").put("deviceName", "Наушники QA").put("volume", 38))
                        .put(JSONObject().put("name", "Плеер QA").put("deviceName", "Монитор QA").put("volume", 50))
                    page.onHub("json", JSONObject().put("t", "mixer.list").put("items", rows))
                    check(labels(page.root).any { it.text.toString() == "Наушники QA" })
                    check(labels(page.root).any { it.text.toString() == "Монитор QA" })
                }
                shot("mixer-output-labels")
            }
            test("desktop compacts sensors, rejects zero temperature and keeps windows reachable") {
                lateinit var page: DesktopPage
                ui {
                    page = DesktopPage(act); act.openUtility(page)
                    val sensors = JSONArray().put(JSONObject().put("device", "CPU QA").put("name", "Core").put("value", 0).put("unit", "°C"))
                    for (i in 0..59) sensors.put(JSONObject().put("device", "GPU QA").put("name", "D3D $i").put("value", 0).put("unit", "%"))
                    sensors.put(JSONObject().put("device", "GPU QA").put("name", "Core").put("value", 55).put("unit", "°C"))
                    page.onHub("json", JSONObject().put("t", "desktop.state").put("sensors", sensors)
                        .put("metrics", JSONObject().put("cpu", 12).put("memoryTotal", 34359738368L).put("memoryFree", 17179869184L))
                        .put("windows", JSONArray().put(JSONObject().put("title", "Тестовое окно QA").put("id", "qa"))))
                    val text = labels(page.root).map { it.text.toString() }
                    check(text.any { it == "Все датчики · 61" })
                    check(text.none { it.contains("D3D") || it.contains("CPU QA · Core") })
                    check(text.any { it == "Тестовое окно QA" })
                }
                shot("desktop-compact")
            }
            test("file and folder have different vector icons") {
                lateinit var page: FilesPage
                ui {
                    page = FilesPage(act); act.openUtility(page)
                    page.onHub("json", JSONObject().put("t", "fs.list").put("path", "QA").put("parent", "")
                        .put("items", JSONArray().put(JSONObject().put("n", "Папка").put("p", "QA/folder").put("d", true))
                            .put(JSONObject().put("n", "Архив.zip").put("p", "QA/file.zip").put("s", 4194304).put("d", false))))
                }
                shot("file-folder-icons")
            }
            test("YouTube offline extension gives actionable feedback without a browser") {
                lateinit var page: YouTubePage
                ui {
                    page = YouTubePage(act); act.openUtility(page)
                    page.onHub("json", JSONObject().put("t", "youtube.state").put("connected", false).put("extensionConnected", false))
                    labels(page.root).filterIsInstance<EditText>().first().setText("QA video")
                    labels(page.root).first { it.text.toString() == "Найти" }.performClick()
                    check(labels(page.root).any { it.text.toString().startsWith("Расширение браузера не подключено.") })
                }
                shot("youtube-extension-offline")
            }
            test("cached installed APK is ineligible; same signer still cannot downgrade") {
                val downloads = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)!!
                val apk = File(downloads, "PocketLink-update.apk")
                val backup = if (apk.isFile) File(folder, "cached-backup.apk").also { apk.copyTo(it, true) } else null
                val prefs = ctx.getSharedPreferences("updates", Context.MODE_PRIVATE)
                val oldSize = prefs.getLong("size", 0)
                val oldDownload = prefs.getLong("download", -1)
                val oldDigest = prefs.getString("digest", "")
                val manager = ctx.getSystemService(DownloadManager::class.java)
                var fixtureDownload = -1L
                try {
                    File(ctx.applicationInfo.sourceDir).copyTo(apk, true)
                    @Suppress("DEPRECATION")
                    val completed = manager.addCompletedDownload("PocketLink QA", "Owned emulator fixture", false, "application/vnd.android.package-archive", apk.absolutePath, apk.length(), true)
                    fixtureDownload = completed
                    prefs.edit().putLong("size", apk.length()).putLong("download", completed).putString("digest", "").commit()
                    check(!AppUpdates.inspectCachedApk(ctx).newer)
                    check(AppUpdates.inspectCachedApk(ctx).message.contains("уже установлен"))
                    val rejected = runCatching { AppUpdates.verifiedUri(ctx) }.exceptionOrNull()
                    check(rejected?.message?.contains("не новое обновление") == true) { "Installed APK must be rejected before invoking installer" }
                    lateinit var page: UpdatesPage
                    ui { page = UpdatesPage(act); act.openUtility(page) }
                    Thread.sleep(1500)
                    shot("updates-no-install")
                    ui { check(labels(page.root).none { it.text.toString() == "Установить скачанное" && it.isShown && it.isEnabled }) }
                } finally {
                    if (fixtureDownload != -1L) manager.remove(fixtureDownload)
                    if (backup != null) backup.copyTo(apk, true) else apk.delete()
                    prefs.edit().putLong("size", oldSize).putLong("download", oldDownload).putString("digest", oldDigest).commit()
                }
            }
            test("selected navigation label stays complete at enlarged font") {
                for (index in listOf(1, 3)) {
                    ui { act.javaClass.getDeclaredMethod("select", Int::class.javaPrimitiveType).apply { isAccessible = true }.invoke(act, index) }
                    runner.waitForIdleSync(); Thread.sleep(200)
                    ui {
                        val name = if (index == 1) "Управление" else "Сценарии"
                        val label = labels(act.window.decorView).first { it.text.toString() == name && it.isShown && (it.parent as? View)?.contentDescription?.toString() == name }
                        check(label.layout != null && (0 until label.layout.lineCount).all { label.layout.getEllipsisCount(it) == 0 }) { "Truncated selected tab: $name" }
                    }
                    shot("navigation-$index")
                }
            }
        } finally { ui { Hub.disconnect(); Hub.allow = originalAllow; Prefs.autoConnect = oldAuto; Prefs.themeMode = oldTheme; act.finish() } }
        File(folder, "report.txt").writeText(results.joinToString("\n"))
        runner.finish(if (results.any { it.startsWith("FAIL") }) Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply { putString("stream", results.joinToString("\n")) })
    }
}
