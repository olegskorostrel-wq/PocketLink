package com.pocketlink.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import org.json.JSONObject

/** Функции телефона, доступные ПК: сборка и раздача по сообщениям протокола. */
object Features {
    private var started = false
    @Volatile private var grants = emptyMap<String, Grant>()

    /** A worker can only send to the PC and sharing interval that started it. */
    class Grant internal constructor(val part:String, val connection:PcConnection, val fingerprint:String) {
        fun active() = grants[part] === this && Hub.conn === connection && Hub.state == Hub.State.ONLINE
        fun send(o:JSONObject) { if (active()) connection.sendJson(o) }
        fun send(t:String, vararg fields:Pair<String,Any?>) {
            val obj=JSONObject().put("t",t)
            for ((k,v) in fields) obj.put(k,v)
            send(obj)
        }
    }
    fun grant(part:String) = grants[part]?.takeIf { it.active() }
    private var lastBattery = ""

    private val ctx get() = Hub.app

    /** Регистрация приёмника системных рассылок (на Android 13+ нужен явный флаг). */
    fun register(r: BroadcastReceiver, f: IntentFilter) {
        androidx.core.content.ContextCompat.registerReceiver(ctx, r, f, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun granted(perm: String) = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    fun hasNotifAccess(): Boolean {
        val s = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        return s.split(':').any { it.startsWith(ctx.packageName + "/") }
    }

    fun hasSms() = granted(Manifest.permission.READ_SMS)
    fun hasCalls() = granted(Manifest.permission.READ_PHONE_STATE)
    fun hasPhotos() =
        if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.READ_MEDIA_IMAGES) || Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) else granted(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun hasVideos() = if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.READ_MEDIA_VIDEO) || Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) else granted(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun permsJson() = JSONObject()
        .put("notif", Modules.enabled(ctx,"notifications") && hasNotifAccess())
        .put("sms", Modules.enabled(ctx,"communications") && hasSms())
        .put("smsSend", Modules.enabled(ctx,"communications") && granted(Manifest.permission.SEND_SMS))
        .put("calls", Modules.enabled(ctx,"communications") && hasCalls())
        .put("callDial", Modules.enabled(ctx,"communications") && granted(Manifest.permission.CALL_PHONE))
        .put("callAnswer", Modules.enabled(ctx,"communications") && granted(Manifest.permission.ANSWER_PHONE_CALLS))
        .put("photos", Modules.enabled(ctx,"gallery") && (hasPhotos() || hasVideos()))

    fun sharingJson() = JSONObject()
        .put("notif", Modules.enabled(ctx,"notifications") && Prefs.shareNotifs)
        .put("sms", Modules.enabled(ctx,"communications") && Prefs.shareSms)
        .put("calls", Modules.enabled(ctx,"communications") && Prefs.shareCalls)
        .put("photos", Modules.enabled(ctx,"gallery") && Prefs.sharePhotos)

    // ---------- батарея ----------

    fun batteryJson(): JSONObject {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        return JSONObject().put("level", pct).put("charging", charging)
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val b = batteryJson()
            val key = "${b.optInt("level")}/${b.optBoolean("charging")}"
            if (key == lastBattery) return
            lastBattery = key
            Hub.send(b.put("t", "battery"))
        }
    }

    // ---------- жизненный цикл ----------

    fun start() {
        if (started) return
        started = true
        lastBattery = ""
        try { register(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) { }
        refresh()
    }

    fun sharingChanged() {
        if (started && Hub.state == Hub.State.ONLINE) Hub.sendCapabilities()
        refresh()
    }

    fun refresh() {
        if (!started) return
        val link = Hub.conn ?: return
        val fingerprint = Hub.connectedId ?: return
        val sharing = sharingJson()
        val perms = permsJson()
        val previous = grants
        val next = mutableMapOf<String,Grant>()
        fun include(part:String, module:String) {
            if (!sharing.optBoolean(part) || !perms.optBoolean(part) || !Hub.remoteModuleEnabled(module)) return
            next[part] = previous[part]?.takeIf { it.connection === link } ?: Grant(part,link,fingerprint)
        }
        include("notif","notifications")
        include("sms","communications")
        include("calls","communications")
        include("photos","gallery")
        grants = next
        if ("sms" in next) SmsBridge.start() else SmsBridge.stop()
        if ("calls" in next) CallBridge.start() else CallBridge.stop()
        PlNotificationListener.refresh(ctx)
        if (next["notif"] != null && previous["notif"] !== next["notif"]) NotifMirror.syncAll()
    }

    fun stop() {
        if (!started) return
        started = false
        grants = emptyMap()
        try { ctx.unregisterReceiver(batteryReceiver) } catch (_: Exception) { }
        SmsBridge.stop()
        CallBridge.stop()
        FindPhone.stop()
        PlNotificationListener.refresh(ctx)
    }

    /** Dispatch in receive order after the hello/config handlers. Slow work runs off the main thread. */
    fun handle(m: JSONObject): Boolean {
        val t = m.optString("t")
        val part = when {
            t.startsWith("notif.") -> "notif"
            t == "sms.threads.get" || t == "sms.thread.get" || t == "sms.send" -> "sms"
            t == "call.answer" || t == "call.hangup" || t == "call.dial" -> "calls"
            t == "photos.get" || t == "photo.fetch" -> "photos"
            t == "find.start" -> { FindPhone.start(); return true }
            t == "find.stop" -> { FindPhone.stop(); return true }
            t == "share.text" -> { shareText(m.optString("text")); return true }
            else -> return false
        }
        val access = grant(part)
        if (access == null) {
            // Older Windows clients still expect an explicit answer.
            if (t == "photos.get") Hub.send("photos.list","items" to org.json.JSONArray(),"more" to false,"error" to "Нет доступа к галерее телефона")
            if (t == "sms.threads.get") Hub.send("sms.threads","threads" to org.json.JSONArray(),"error" to "Нет доступа к SMS")
            if (t == "sms.send") Hub.send("sms.sent","ok" to false,"requestId" to m.optString("requestId").take(80))
            return true
        }
        Hub.work.execute {
            if (!access.active()) return@execute
            when (part) {
                "notif" -> NotifMirror.handle(t,m,access)
                "sms" -> SmsBridge.handle(t,m,access)
                "calls" -> CallBridge.handle(t,m)
                "photos" -> PhotoBridge.handle(t,m,access)
            }
        }
        return true
    }

    private fun shareText(text:String) {
        if(Hub.applyRemoteClip(text)) Notifier.info(ctx, "С ПК (скопировано в буфер)", text)
    }
}
