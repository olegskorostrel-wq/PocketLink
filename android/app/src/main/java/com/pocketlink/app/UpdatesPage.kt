package com.pocketlink.app

import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.widget.ScrollView

private fun openVerifiedPackage(act: MainActivity, uri: Uri): String {
    if (!act.packageManager.canRequestPackageInstalls()) {
        act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
        return "Разрешите установку из PocketLink и снова выберите «Установить скачанное»."
    }
    act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    return "Подтвердите обновление в системном окне Android."
}

class UpdatesPage internal constructor(
    act: MainActivity,
    private var requested: AppUpdates.Release? = null,
    private val source: UpdateSource = AppUpdates,
    private val openInstaller: (Uri) -> String = { openVerifiedPackage(act,it) }
) : Page(act) {
    private var visit = 0L
    private lateinit var checkButton: android.widget.TextView
    private val body = vbox(act, 16)
    private val message = tv(act, "Проверить новые версии на GitHub", 16f)
    private val progress = muted(act, "")
    private var release: AppUpdates.Release? = null
    private var offlineRelease: AppUpdates.Release? = null
    private var checking = false
    private var visible = false
    private lateinit var downloadButton: android.widget.TextView
    private lateinit var installButton: android.widget.TextView
    private var inspectedKey: String? = null
    private var cachedApk: AppUpdates.CachedApk? = null
    private var installing = false
    private var installMessage: String? = null
    private val tick = object : Runnable {
        override fun run() {
            if (!visible) return
            showProgress()
        }
    }
    override val root: View = ScrollView(act).apply {
        addView(body)
        val wide = resources.configuration.screenWidthDp >= 560
        val title = tv(act, "Обновления", 22f, T.text, true)
        val installed = muted(act, "Установлена версия ${AppUpdates.installed(act)}")
        val header = if (wide) hbox(act) else vbox(act)
        header.addView(title, if (wide) lp(-2, r = 16, ctx = act) else lp())
        header.addView(installed, if (wide) lp(0, weight = 1f) else lp(t = 2, ctx = act))
        body.addView(header, lp(b = 10, ctx = act))
        val info = card(act, 12)
        info.addView(message)
        info.addView(progress, lp(t = 6, ctx = act))
        installButton = btn(act, "Установить скачанное", 1) { install() }.apply {
            isEnabled = false
            visibility = View.GONE
        }
        downloadButton = btn(act, "Скачать обновление", 1) {
            val r = release
            if (r == null || installing || checking) return@btn
            if (active(source.progress(act))) {
                Hub.toast("Обновление уже скачивается"); return@btn
            }
            requested = null
            runCatching { source.download(act, r); showProgress() }.onFailure { Hub.toast(it.message ?: "Не удалось скачать обновление") }
        }.apply { isEnabled = false; visibility = View.GONE }
        checkButton = btn(act, "Проверить сейчас", 3) { requested = null; check() }
        if (wide && resources.configuration.fontScale <= 1.35f) {
            val actions = hbox(act)
            actions.addView(installButton, lp(0, weight = 1f, r = 8, ctx = act))
            actions.addView(downloadButton, lp(0, weight = 1f, r = 8, ctx = act))
            actions.addView(checkButton, lp(0, weight = 1f))
            info.addView(actions, lp(t = 8, ctx = act))
            body.addView(info)
        } else {
            info.addView(installButton, lp(t = 8, ctx = act))
            info.addView(downloadButton, lp(t = 8, ctx = act))
            body.addView(info)
            body.addView(checkButton, lp(t = 10, ctx = act))
        }
        body.addView(muted(act, "Ручная проверка включает предварительные версии с GitHub."), lp(t = 6, ctx = act))
        body.addView(switchRow(act, "Сообщать о новых версиях", "Проверять раз в сутки и показывать уведомления.", AppUpdates.promptsEnabled(act)) {
            if (!it) requested = null
            AppUpdates.promptsEnabled(act, it)
        }, lp(t = 8, ctx = act))
        body.addView(muted(act, "Перед установкой PocketLink сверит подпись приложения и контрольную сумму, если её опубликовали на GitHub. Android попросит подтвердить установку. Настройки и сопряжения сохранятся."), lp(t = 12, ctx = act))
        body.addView(btn(act, "Открыть релизы на GitHub") {
            act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/olegskorostrel-wq/PocketLink/releases")))
        }, lp(t = 16, ctx = act))
    }
    private fun active(p: AppUpdates.Progress?) = when (p?.status) {
        DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED -> true
        else -> false
    }

    private fun current(stamp: Long) = visible && stamp == visit && !act.isFinishing && !act.isDestroyed
    private fun focused() = Hub.uiVisible && act.hasWindowFocus()

    private fun check() {
        if (checking || installing || !visible) return
        val stamp = visit
        checking = true
        release = null
        offlineRelease = null
        message.text = message.context.getString(R.string.update_check)
        showProgress()
        Hub.work.execute {
            val result = runCatching { source.check(act) }
            Hub.main.post {
                if (!current(stamp)) return@post
                checking = false
                val found = result.getOrNull()
                release = found
                offlineRelease = if (result.isFailure) AppUpdates.cachedRelease(act) else null
                message.text = when {
                    result.isFailure -> act.getString(R.string.update_failed, result.exceptionOrNull()?.message ?: act.getString(R.string.check_connection))
                    found == null -> "Установлена актуальная версия"
                    else -> act.getString(R.string.update_available, found.version, fmtSize(found.size))
                }
                val wanted = requested
                if (wanted != null) {
                    if (found != wanted) {
                        requested = null
                        if (found != null) message.text = act.getString(R.string.update_replaced, found.version)
                    } else {
                        val existing = source.progress(act)
                        val same = source.matches(act,wanted)
                        if (active(existing)) {
                            if (!same) {
                                requested = null
                                message.text = "Дождитесь окончания текущей загрузки и проверьте обновления ещё раз."
                            }
                        } else if (existing?.status != DownloadManager.STATUS_SUCCESSFUL || !same) {
                            runCatching { source.download(act,wanted) }.onFailure {
                                requested = null
                                message.text = it.message ?: "Не удалось начать загрузку"
                            }
                        }
                    }
                }
                showProgress()
            }
        }
    }

    private fun showProgress() {
        Hub.main.removeCallbacks(tick)
        if (!visible || installing) return
        val p = source.progress(act)
        checkButton.isEnabled = !checking
        var offerInstall = false
        var inspecting = false
        val label = if (p?.status == DownloadManager.STATUS_SUCCESSFUL) {
            val key = source.cachedApkKey(act)
            if (inspectedKey != key) {
                val stamp = visit
                inspectedKey = key; cachedApk = null; installMessage = null
                Hub.work.execute {
                    val inspected = runCatching { source.inspectCachedApk(act) }
                        .getOrElse { AppUpdates.CachedApk(false, "Не удалось прочитать APK. Скачайте его заново.") }
                    Hub.main.post {
                        if (current(stamp) && inspectedKey == key) { cachedApk = inspected; showProgress() }
                    }
                }
            }
            // A successful check with no release supersedes any previous download.
            // When offline, only the matching last known release can be selected manually.
            val expected = release ?: offlineRelease
            val matches = expected != null && source.matches(act, expected)
            inspecting = matches && cachedApk == null
            offerInstall = !checking && matches && cachedApk?.newer == true
            if (!checking && (!matches || cachedApk?.newer == false)) requested = null
            when {
                checking || expected == null -> ""
                !matches && release == null -> "Подключитесь к интернету и проверьте обновления ещё раз."
                !matches -> "Скачанный файл отличается от текущего выпуска."
                else -> installMessage ?: cachedApk?.message ?: "Проверяю версию скачанного APK…"
            }
        } else {
            inspectedKey = null; cachedApk = null; installMessage = null
            when (p?.status) {
                DownloadManager.STATUS_PENDING -> "Загрузка ожидает запуска"
                DownloadManager.STATUS_RUNNING -> "Скачивание · ${p.percent}%"
                DownloadManager.STATUS_PAUSED -> "Android продолжит загрузку при доступной сети."
                DownloadManager.STATUS_FAILED -> {
                    if (!checking) requested = null
                    when (p.reason) {
                        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Освободите место на устройстве и повторите загрузку."
                        DownloadManager.ERROR_DEVICE_NOT_FOUND -> "Хранилище недоступно. Проверьте его подключение и повторите загрузку."
                        else -> "Не удалось скачать APK. Проверьте соединение и повторите загрузку."
                    }
                }
                else -> ""
            }
        }
        if (progress.text.toString() != label) progress.text = label
        progress.visibility = if (label.isEmpty()) View.GONE else View.VISIBLE
        val offerDownload = release != null && !checking && !active(p) && !offerInstall && !inspecting
        downloadButton.isEnabled = offerDownload
        downloadButton.visibility = if (offerDownload) View.VISIBLE else View.GONE
        installButton.isEnabled = offerInstall
        installButton.visibility = if (offerInstall) View.VISIBLE else View.GONE
        // A static update page needs no per-second DownloadManager queries.
        val awaitingFocus = requested != null && release == requested && offerInstall
        if (awaitingFocus && focused()) install()
        else if (active(p) || awaitingFocus) Hub.main.postDelayed(tick, 1000)
    }

    private fun install() {
        if (checking || installing || cachedApk?.newer != true || !visible || !focused()) return
        val expected = release ?: offlineRelease ?: return
        if (!source.matches(act, expected)) { showProgress(); return }
        val stamp = visit
        val key = inspectedKey ?: return
        requested = null
        if (key != source.cachedApkKey(act)) { showProgress(); return }
        installMessage = null
        installing = true
        installButton.isEnabled = false
        checkButton.isEnabled = false
        downloadButton.isEnabled = false
        progress.text = progress.context.getString(R.string.update_verify)
        Hub.work.execute {
            val result = runCatching { source.verifiedUri(act) }
            Hub.main.post {
                if (!current(stamp)) return@post
                installing = false
                installMessage = when {
                    result.isFailure -> {
                        val reason = result.exceptionOrNull()?.message ?: "Проверка APK не пройдена"
                        cachedApk = AppUpdates.CachedApk(false, reason)
                        reason
                    }
                    !focused() || key != source.cachedApkKey(act) || !source.matches(act, expected) ->
                        "Для установки ещё раз выберите проверенный APK."
                    else -> runCatching { openInstaller(result.getOrThrow()) }
                        .getOrElse { "Не удалось открыть установщик. Проверьте разрешение на установку приложений." }
                }
                showProgress()
            }
        }
    }

    override fun onShow() {
        if (visible) return
        visible = true
        check()
    }

    override fun onHide() {
        visible = false
        visit++
        requested = null
        checking = false
        installing = false
        cachedApk = null
        inspectedKey = null
        Hub.main.removeCallbacks(tick)
    }
}
