package com.pocketlink.app

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import java.io.File
import java.net.URL
import java.security.MessageDigest
import org.json.JSONArray

internal interface UpdateSource {
    fun check(ctx: Context): AppUpdates.Release?
    fun download(ctx: Context, release: AppUpdates.Release)
    fun progress(ctx: Context): AppUpdates.Progress?
    fun matches(ctx: Context, release: AppUpdates.Release): Boolean
    fun cachedApkKey(ctx: Context): String
    fun inspectCachedApk(ctx: Context): AppUpdates.CachedApk
    fun verifiedUri(ctx: Context): Uri
}

object AppUpdates : UpdateSource {
    const val CHANGED = "com.pocketlink.app.UPDATES_CHANGED"
    data class Release(val version: String, val tag: String, val url: String, val size: Long, val digest: String)
    private const val JOB = 14721
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun changed(ctx: Context) { ctx.sendBroadcast(Intent(CHANGED).setPackage(ctx.packageName)) }
    fun promptsEnabled(ctx: Context) = prefs(ctx).getBoolean("prompts", true)
    fun promptsEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("prompts", enabled).apply { if(enabled){remove("snooze_tag");remove("snooze_until")} }.apply()
        if (!enabled) ctx.getSystemService(NotificationManager::class.java).cancel(77)
        schedule(ctx)
        changed(ctx)
    }
    fun postpone(ctx: Context, tag: String) {
        prefs(ctx).edit().putString("snooze_tag", tag).putLong("snooze_until", System.currentTimeMillis() + 24L*60*60*1000).apply()
        ctx.getSystemService(NotificationManager::class.java).cancel(77); changed(ctx)
    }
    fun shouldPrompt(ctx: Context, release: Release, now: Long = System.currentTimeMillis()): Boolean = promptsEnabled(ctx) && newer(release.version, installed(ctx)) &&
        !(prefs(ctx).getString("snooze_tag", "") == release.tag && now < prefs(ctx).getLong("snooze_until", 0))
    fun cachedRelease(ctx: Context): Release? = runCatching {
        val raw = prefs(ctx).getString("latest", null) ?: return null
        val json = org.json.JSONObject(raw)
        val tag = json.getString("tag")
        val url = json.getString("url")
        val size = json.getLong("size")
        if (!tag.matches(Regex("v[0-9]+\\.[0-9]+\\.[0-9]+(-preview)?")) || url != "https://github.com/olegskorostrel-wq/PocketLink/releases/download/$tag/PocketLink.apk" || size !in 1..200L*1024*1024) return null
        Release(tag.removePrefix("v"), tag, url, size, digest(json.optString("digest"))).takeIf { newer(it.version, installed(ctx)) }
    }.getOrNull()
    private fun digest(raw: String) = if (raw.isBlank() || raw=="null") "" else raw.lowercase(java.util.Locale.ROOT)

    override fun matches(ctx: Context, release: Release): Boolean {
        val p = prefs(ctx)
        return p.getString("download_tag","") == release.tag &&
            p.getLong("size",0) == release.size &&
            digest(p.getString("digest","").orEmpty()) == digest(release.digest)
    }
    fun installed(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0.0.0"
    private fun version(s: String): List<Int> = s.removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    fun newer(a: String, b: String): Boolean {
        val left = version(a); val right = version(b)
        for (i in 0..2) { val delta = left.getOrElse(i) { 0 }.compareTo(right.getOrElse(i) { 0 }); if (delta != 0) return delta > 0 }
        return false
    }
    override fun check(ctx: Context): Release? {
        val conn = URL("https://api.github.com/repos/olegskorostrel-wq/PocketLink/releases?per_page=20").openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 15000; conn.readTimeout = 15000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "PocketLink-Android")
        try {
            if (conn.responseCode != 200) error("GitHub временно недоступен (${conn.responseCode})")
            val bytes = conn.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (output.size() <= 1024 * 1024) { val n = input.read(buffer); if (n < 0) break; output.write(buffer, 0, n) }
                output.toByteArray()
            }
            if (bytes.size > 1024 * 1024) error("Слишком большой ответ GitHub")
            val data = JSONArray(bytes.toString(Charsets.UTF_8))
            var found: Release? = null
            for (i in 0 until data.length()) {
                val release = data.getJSONObject(i)
                val tag = release.optString("tag_name")
                if (release.optBoolean("draft") || !tag.matches(Regex("v[0-9]+\\.[0-9]+\\.[0-9]+(-preview)?")) || !newer(tag, installed(ctx))) continue
                val assets = release.optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val asset = assets.getJSONObject(j)
                    val url = asset.optString("browser_download_url")
                    val expected = "https://github.com/olegskorostrel-wq/PocketLink/releases/download/$tag/PocketLink.apk"
                    val size = asset.optLong("size")
                    if (asset.optString("name") != "PocketLink.apk" || url != expected || size !in 1..200L*1024*1024) continue
                    if (found == null || newer(tag, found.version)) found = Release(tag.removePrefix("v"), tag, url, size, digest(asset.optString("digest")))
                }
            }
            val cached = found?.let { org.json.JSONObject().put("tag",it.tag).put("url",it.url).put("size",it.size).put("digest",it.digest).toString() }
            prefs(ctx).edit().putLong("checked", System.currentTimeMillis()).putString("latest", cached).apply()
            changed(ctx)
            return found
        } finally { conn.disconnect() }
    }
    private val activeCheck = java.util.concurrent.atomic.AtomicBoolean()
    internal fun automaticDue(ctx: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (!promptsEnabled(ctx)) return false
        val p = prefs(ctx)
        fun recent(key: String, interval: Long): Boolean {
            val value = p.getLong(key,0)
            return value > 0 && value <= now && now - value < interval
        }
        return !recent("checked", 24 * 60 * 60 * 1000L) && !recent("automatic_attempt", 30 * 60 * 1000L)
    }

    fun automaticCheck(ctx: Context) {
        if (!activeCheck.compareAndSet(false,true)) return
        try {
            if (!automaticDue(ctx)) return
            prefs(ctx).edit().putLong("automatic_attempt",System.currentTimeMillis()).apply()
            runCatching { check(ctx)?.let { notify(ctx,it) } }
        } finally { activeCheck.set(false) }
    }

    fun schedule(ctx: Context) {
        val scheduler = ctx.getSystemService(JobScheduler::class.java)
        if (!promptsEnabled(ctx)) {
            if (scheduler.getPendingJob(JOB) != null) scheduler.cancel(JOB)
            return
        }
        if (scheduler.getPendingJob(JOB) != null) return
        scheduler.schedule(JobInfo.Builder(JOB, ComponentName(ctx, UpdateJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).setPeriodic(24 * 60 * 60 * 1000L).build())
    }
    fun notify(ctx: Context, release: Release) {
        if (Hub.uiVisible) return
        if (!shouldPrompt(ctx, release)) return
        if (prefs(ctx).getString("notified", "") == release.tag) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("updates", "Обновления PocketLink", NotificationManager.IMPORTANCE_DEFAULT))
        val tap = PendingIntent.getActivity(ctx, 77, Intent(ctx, MainActivity::class.java).putExtra("open_updates", true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notice = Notification.Builder(ctx, "updates").setSmallIcon(Notifier.smallIcon(ctx)).setLargeIcon(Notifier.brandIcon(ctx))
            .setContentTitle("PocketLink ${release.version} готов к обновлению")
            .setContentText("Нажми, чтобы посмотреть и скачать новую версию с GitHub")
            .setContentIntent(tap).setAutoCancel(true).build()
        if (nm.areNotificationsEnabled()) {
            nm.notify(77, notice)
            prefs(ctx).edit().putString("notified", release.tag).apply()
        }
    }
    override fun download(ctx: Context, release: Release) {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: error("Папка загрузок недоступна")
        val file = File(dir, "PocketLink-update.apk")
        val dm = ctx.getSystemService(DownloadManager::class.java)
        val old = prefs(ctx).getLong("download", -1)
        if (old != -1L) dm.remove(old)
        if (file.exists() && !file.delete()) error("Не удалось подготовить файл обновления")
        val request = DownloadManager.Request(Uri.parse(release.url)).setTitle("PocketLink ${release.version}")
            .setDescription("Обновление с GitHub").setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_DOWNLOADS, file.name)
        val id = dm.enqueue(request)
        prefs(ctx).edit().putLong("download", id).putLong("size", release.size).putString("digest", release.digest).putString("download_tag", release.tag).apply()
    }
    data class Progress(val status: Int, val percent: Int, val reason: Int = 0)
    data class CachedApk(val newer: Boolean, val message: String)
    // Metadata only; installation always repeats the full hash/signature validation below.
    override fun cachedApkKey(ctx: Context): String {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return "unavailable"
        val file = File(dir, "PocketLink-update.apk")
        return "${prefs(ctx).getLong("download", -1)}:${file.length()}:${file.lastModified()}:${ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode}"
    }
    override fun inspectCachedApk(ctx: Context): CachedApk {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return CachedApk(false,"Хранилище недоступно. Проверьте память устройства.")
        val file = File(dir, "PocketLink-update.apk")
        if (!file.isFile || file.length() != prefs(ctx).getLong("size", 0)) return CachedApk(false, "Файл обновления недоступен или загружен не полностью. Скачайте его заново")
        val pm = ctx.packageManager
        val apk = pm.getPackageArchiveInfo(file.absolutePath, 0) ?: return CachedApk(false, "Скачанный APK повреждён")
        if (apk.packageName != ctx.packageName) return CachedApk(false, "Скачанный файл не является обновлением PocketLink")
        if (apk.longVersionCode <= pm.getPackageInfo(ctx.packageName, 0).longVersionCode) return CachedApk(false, "Скачанный APK уже установлен или устарел. Новая установка не требуется")
        return CachedApk(true, "Загрузка завершена.")
    }
    override fun progress(ctx: Context): Progress? {
        val id = prefs(ctx).getLong("download", -1)
        if (id == -1L) return null
        ctx.getSystemService(DownloadManager::class.java).query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) return null
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            return Progress(c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)), if (total > 0) (done*100/total).coerceIn(0,100).toInt() else 0,
                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)))
        }
        return null
    }
    override fun verifiedUri(ctx: Context): Uri {
        val id = prefs(ctx).getLong("download",-1)
        if (id == -1L || progress(ctx)?.status != DownloadManager.STATUS_SUCCESSFUL) error("Дождитесь окончания загрузки")
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: error("Хранилище недоступно")
        val file = File(dir, "PocketLink-update.apk")
        if (!file.isFile || file.length() != prefs(ctx).getLong("size", 0)) error("Файл загружен не полностью. Скачай его заново")
        val digest = digest(prefs(ctx).getString("digest", "").orEmpty())
        if (digest.isNotEmpty()) {
            if (!digest.matches(Regex("sha256:[a-f0-9]{64}"))) error("Не удалось прочитать контрольную сумму. Скачайте обновление заново.")
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input -> val b = ByteArray(65536); while (true) { val n = input.read(b); if (n < 0) break; md.update(b, 0, n) } }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (actual != digest.removePrefix("sha256:")) error("Контрольная сумма не совпала. Установка отменена")
        }
        val pm = ctx.packageManager
        val own = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val apk = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES) ?: error("Повреждённый APK")
        if (apk.packageName != ctx.packageName || apk.longVersionCode <= own.longVersionCode) error("Это не новое обновление PocketLink")
        val current = own.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        val incoming = apk.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        if (current.isNullOrEmpty() || current != incoming) error("Подпись обновления отличается. Установка отменена")
        if (prefs(ctx).getLong("download",-1)!=id) error("Загрузка изменилась. Выберите обновление ещё раз.")
        return ctx.getSystemService(DownloadManager::class.java).getUriForDownloadedFile(id) ?: error("Файл обновления недоступен")
    }
}

class UpdateJobService : JobService() {
    @Volatile private var running: JobParameters? = null
    override fun onStartJob(params: JobParameters): Boolean {
        if (!AppUpdates.automaticDue(this)) return false
        running = params
        Thread {
            try { AppUpdates.automaticCheck(this) }
            finally {
                if (running === params) jobFinished(params, false)
            }
        }.start()
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        if (running === params) running = null
        return false
    }
}
