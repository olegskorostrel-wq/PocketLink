package com.pocketlink.app

import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.widget.ScrollView

class UpdatesPage(act: MainActivity, private var requestedTag: String? = null) : Page(act) {
    private val body = vbox(act, 16)
    private val message = tv(act, "Проверить новые версии на GitHub", 16f)
    private val progress = muted(act, "")
    private var release: AppUpdates.Release? = null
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
            Hub.main.postDelayed(this, 1000)
        }
    }
    override val root: View = ScrollView(act).apply {
        addView(body)
        body.addView(tv(act, "Обновления PocketLink", 23f, T.text, true))
        body.addView(muted(act, "Установлена версия ${AppUpdates.installed(act)}"), lp(t = 6, b = 16, ctx = act))
        val info = card(act)
        info.addView(message)
        info.addView(muted(act, "Проверка при открытии и примерно раз в сутки в фоне. Android может откладывать фоновые задания. Предварительные версии тоже включены."), lp(t = 8, ctx = act))
        body.addView(info)
        body.addView(switchRow(act,"Сообщать о новых версиях","Плашка и уведомления. Проверка вручную остаётся доступна",AppUpdates.promptsEnabled(act)){AppUpdates.promptsEnabled(act,it)},lp(t=8,ctx=act))
        body.addView(btn(act, "Проверить сейчас", 1) { check() }, lp(t = 12, ctx = act))
        downloadButton = btn(act, "Скачать обновление") {
            val r = release
            if (r == null) { Hub.toast("Сначала проверь наличие обновления"); return@btn }
            val existing = AppUpdates.progress(act)
            if (existing != null && existing.status in listOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED)) {
                Hub.toast("Обновление уже скачивается"); return@btn
            }
            runCatching { AppUpdates.download(act, r); showProgress() }.onFailure { Hub.toast(it.message ?: "Не удалось скачать") }
        }.apply { isEnabled = false; alpha = .5f }
        body.addView(downloadButton, lp(t = 8, ctx = act))
        body.addView(progress, lp(t = 12, b = 8, ctx = act))
        installButton = btn(act, "Установить скачанное", 1) { install() }.apply { isEnabled = false; visibility = View.GONE }
        body.addView(installButton)
        body.addView(muted(act, "APK проверяется по подписи установленного приложения и контрольной сумме GitHub, если она доступна. Установка подтверждается в системном окне Android. Настройки и сопряжённые ПК сохраняются."), lp(t = 16, ctx = act))
        body.addView(btn(act, "Открыть релизы на GitHub") {
            act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/olegskorostrel-wq/PocketLink/releases")))
        }, lp(t = 16, ctx = act))
    }
    private fun check() {
        if (checking) return
        checking = true; release = null; downloadButton.isEnabled = false; downloadButton.alpha = .5f
        message.text = message.context.getString(R.string.update_check)
        Hub.work.execute {
            val result = runCatching { AppUpdates.check(act) }
            Hub.main.post {
                checking = false
                result.onSuccess { r -> release = r; message.text = if (r == null) "Установлена актуальная версия" else "Доступна версия ${r.version} · ${fmtSize(r.size)}" }
                    .onFailure { message.text = message.context.getString(R.string.update_failed, it.message ?: message.context.getString(R.string.check_connection)) }
                val wanted=requestedTag
                if(wanted!=null){
                    if(!visible||result.isFailure||release?.tag!=wanted)requestedTag=null
                    else{
                        val existing=AppUpdates.progress(act)
                        val active=existing?.status in listOf(DownloadManager.STATUS_PENDING,DownloadManager.STATUS_RUNNING,DownloadManager.STATUS_PAUSED)
                        if(active&&AppUpdates.downloadTag(act)!=wanted){requestedTag=null;message.text="Сначала дождитесь текущей загрузки обновления"}
                        else if(!active&&(existing?.status!=DownloadManager.STATUS_SUCCESSFUL||AppUpdates.downloadTag(act)!=wanted)){
                            runCatching{AppUpdates.download(act,release!!)}.onFailure{requestedTag=null;message.text=it.message?:"Не удалось начать загрузку"}
                        }
                    }
                }
                showProgress()
            }
        }
    }
    private fun showProgress() {
        val p = AppUpdates.progress(act)
        val downloading = p?.status in listOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED)
        downloadButton.isEnabled = release != null && !checking && !downloading
        downloadButton.alpha = if (downloadButton.isEnabled) 1f else .5f
        if (installing) return
        installButton.visibility = View.GONE; installButton.isEnabled = false
        if (p?.status == DownloadManager.STATUS_SUCCESSFUL) {
            val key = AppUpdates.cachedApkKey(act)
            if (inspectedKey != key) {
                inspectedKey = key; cachedApk = null; installMessage = null
                Hub.work.execute {
                    val inspected = runCatching { AppUpdates.inspectCachedApk(act) }
                        .getOrElse { AppUpdates.CachedApk(false, "Не удалось прочитать скачанный APK. Скачай его заново") }
                    Hub.main.post { if (inspectedKey == key) { cachedApk = inspected; if (visible) showProgress() } }
                }
            }
            progress.text = installMessage ?: cachedApk?.message ?: "Проверяю версию скачанного APK…"
            installButton.isEnabled = cachedApk?.newer == true
            installButton.visibility = if (installButton.isEnabled) View.VISIBLE else View.GONE
            if(requestedTag!=null&&requestedTag==AppUpdates.downloadTag(act)&&installButton.isEnabled&&visible&&Hub.uiVisible&&act.hasWindowFocus()){
                requestedTag=null;install()
            }
            return
        }
        inspectedKey = null; cachedApk = null
        progress.text = when (p?.status) {
            DownloadManager.STATUS_PENDING -> "Загрузка ожидает запуска"
            DownloadManager.STATUS_RUNNING -> "Скачивание: ${p.percent}%"
            DownloadManager.STATUS_PAUSED -> "Загрузка приостановлена — Android продолжит её при доступной сети"
            DownloadManager.STATUS_SUCCESSFUL -> "APK скачан. Нажми «Установить скачанное»"
            DownloadManager.STATUS_FAILED -> { requestedTag=null; "Не удалось скачать APK. Повтори загрузку" }
            else -> "Обновление ещё не скачано"
        }
    }
    private fun install() {
        if (installing || cachedApk?.newer != true) return
        installMessage = null
        installing = true; installButton.isEnabled = false
        progress.text = progress.context.getString(R.string.update_verify)
        Hub.work.execute {
            val result = runCatching { AppUpdates.verifiedUri(act) }
            Hub.main.post {
                installing = false
                result.onSuccess { uri ->
                    if (!act.packageManager.canRequestPackageInstalls()) {
                        installMessage = "Разреши обновления из PocketLink, затем снова нажми «Установить скачанное»"
                        progress.text = installMessage
                        act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
                    } else {
                        runCatching { act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                            .onSuccess { installMessage = "Установщик Android открыт. Подтверди обновление в его окне"; progress.text = installMessage }
                            .onFailure { installMessage = "Не удалось открыть установщик Android: ${it.message}"; progress.text = installMessage }
                    }
                }.onFailure { installMessage = it.message ?: "Проверка APK не пройдена"; progress.text = installMessage }
                installButton.isEnabled = cachedApk?.newer == true
            }
        }
    }
    override fun onShow() { visible = true; Hub.main.removeCallbacks(tick); tick.run(); check() }
    override fun onHide() { visible = false; requestedTag=null; Hub.main.removeCallbacks(tick) }
}
