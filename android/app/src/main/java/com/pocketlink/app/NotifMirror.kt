package com.pocketlink.app

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/** Системная служба доступа к уведомлениям: включается пользователем вручную в настройках Android. */
class PlNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
        Hub.init(this)
        Prefs.init(this)
        refresh(this)
        if (instance === this && Hub.state == Hub.State.ONLINE) NotifMirror.syncAll()
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        Automation.notification(this,sbn)
        if (instance === this) NotifMirror.posted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (instance === this) NotifMirror.removed(sbn)
    }

    companion object {
        @Volatile var instance: PlNotificationListener? = null
        fun refresh(ctx:android.content.Context){
            if (Features.grant("notif") != null || Automation.needsNotifications()) {
                if (instance == null && Features.hasNotifAccess()) {
                    try { requestRebind(android.content.ComponentName(ctx,PlNotificationListener::class.java)) }
                    catch (_: SecurityException) { /* Access was revoked while Android was binding. */ }
                }
            } else unbind()
        }
        fun unbind() {
            val current = instance ?: return
            // Android can already have released this token before onListenerDisconnected.
            instance = null
            try { current.requestUnbind() } catch (_: SecurityException) { }
        }
    }
}

object NotifMirror {
    private val iconCache = ConcurrentHashMap<String, String>()
    private val labelCache = ConcurrentHashMap<String, String>()

    private fun skip(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        if (sbn.packageName == Hub.app.packageName) return true
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return true
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return true
        if (n.category == Notification.CATEGORY_TRANSPORT || n.category == Notification.CATEGORY_PROGRESS) return true
        return false
    }

    private fun label(pkg: String): String = labelCache.getOrPut(pkg) {
        try {
            val pm = Hub.app.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { pkg }
    }

    private fun icon(pkg: String): String = iconCache.getOrPut(pkg) {
        try {
            val d: Drawable = Hub.app.packageManager.getApplicationIcon(pkg)
            val size = 48
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            d.setBounds(0, 0, size, size)
            d.draw(c)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) { "" }
    }

    private fun replyAction(n: Notification): Notification.Action? =
        n.actions?.firstOrNull { a -> a.actionIntent != null && a.remoteInputs?.any { it.allowFreeFormInput } == true }

    private fun plainActions(n: Notification): List<Notification.Action> =
        n.actions?.filter { it.remoteInputs.isNullOrEmpty() && it.actionIntent != null && !it.title.isNullOrEmpty() } ?: emptyList()

    private fun describe(sbn: StatusBarNotification): JSONObject? {
        if (skip(sbn)) return null
        val n = sbn.notification
        val ex: Bundle = n.extras ?: Bundle()
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return null
        val acts = JSONArray()
        plainActions(n).take(3).forEach { acts.put(it.title.toString()) }
        val o = JSONObject()
            .put("t", "notif.post")
            .put("key", sbn.key)
            .put("pkg", sbn.packageName)
            .put("title", title.take(1000))
            .put("text", text.take(2000))
            .put("time", sbn.postTime / 1000)
            .put("reply", replyAction(n) != null)
            .put("actions", acts)
        // A notification key is reused when its content or actions change.
        val revision = java.security.MessageDigest.getInstance("SHA-256")
            .digest((sbn.postTime.toString() + "|" + o.toString()).toByteArray(Charsets.UTF_8))
        return o.put("revision", Base64.encodeToString(revision, Base64.NO_WRAP))
    }

    private fun sharing() = Modules.enabled(Hub.app,"notifications") && Hub.remoteModuleEnabled("notifications") && Prefs.shareNotifs

    fun build(sbn: StatusBarNotification): JSONObject? {
        if (!sharing()) return null
        val o = describe(sbn) ?: return null
        o.put("app", label(sbn.packageName))
        val ic = icon(sbn.packageName)
        if (ic.isNotEmpty()) o.put("icon", ic)
        return o
    }

    // Keep an initial snapshot and subsequent events ordered. No worker remains alive while idle.
    private val delivery = java.util.concurrent.ThreadPoolExecutor(0,1,15,java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue())
    fun posted(sbn: StatusBarNotification) {
        val grant = Features.grant("notif") ?: return
        delivery.execute {
            if (grant.active()) build(sbn)?.let { grant.send(it) }
        }
    }

    fun removed(sbn: StatusBarNotification) {
        val grant = Features.grant("notif") ?: return
        delivery.execute { grant.send("notif.remove", "key" to sbn.key) }
    }

    fun syncAll() {
        val listener = PlNotificationListener.instance ?: return
        val grant = Features.grant("notif") ?: return
        delivery.execute {
            if (!grant.active() || listener !== PlNotificationListener.instance) return@execute
            try {
                val syncId = java.util.UUID.randomUUID().toString()
                var part = JSONArray()
                var bytes = 0
                var append = false
                fun flush() {
                    grant.send("notif.sync", "list" to part, "syncId" to syncId, "append" to append)
                    part = JSONArray()
                    bytes = 0
                    append = true
                }
                for (sbn in listener.activeNotifications ?: emptyArray()) {
                    if (!grant.active()) return@execute
                    val item = build(sbn) ?: continue
                    val size = item.toString().toByteArray(Charsets.UTF_8).size + 1
                    if (bytes > 0 && bytes + size > 500_000) flush()
                    part.put(item)
                    bytes += size
                }
                flush()
            } catch (_: SecurityException) { /* Listener access revoked. */ }
              catch (_: IllegalStateException) { /* Listener disconnected. */ }
        }
    }

    fun handle(t: String, m: JSONObject, access: Features.Grant) {
        if (!access.active() || !sharing()) return
        val listener = PlNotificationListener.instance
        val key = m.optString("key")
        val item = try {
            if (key.isEmpty()) null else listener?.getActiveNotifications(arrayOf(key))?.firstOrNull { it.key == key }
        } catch (_: Exception) { null }
        val current = try { item?.let(::describe) } catch (_: Exception) { null }
        val result = NotificationCommand.run(t, m, current, {
            access.active() && sharing() && listener != null && listener === PlNotificationListener.instance
        }) { op ->
            val n = checkNotNull(item).notification
            when (op) {
                "notif.dismiss" -> checkNotNull(listener).cancelNotification(key)
                "notif.reply" -> {
                    val action = checkNotNull(replyAction(n))
                    val inputs = checkNotNull(action.remoteInputs).filter { it.allowFreeFormInput }.toTypedArray()
                    check(inputs.isNotEmpty())
                    val intent = Intent()
                    val results = Bundle()
                    for (input in inputs) results.putCharSequence(input.resultKey, m.getString("text"))
                    RemoteInput.addResultsToIntent(inputs, intent, results)
                    action.actionIntent.send(Hub.app, 0, intent)
                }
                "notif.action" -> plainActions(n)[m.getInt("idx")].actionIntent.send()
            }
        }
        // A successful PendingIntent means that Android handed the operation to
        // the application. It cannot say whether a remote recipient got a reply.
        if (result != null) access.send(result)
    }
}

internal object NotificationCommand {
    fun run(type: String, request: JSONObject, current: JSONObject?, allowed: () -> Boolean,
            perform: (String) -> Unit): JSONObject? {
        if (type != "notif.reply" && type != "notif.action" && type != "notif.dismiss") return null
        val key = request.optString("key")
        val index = request.optInt("idx", -1)
        val revision = request.optString("revision")
        val error = when {
            current == null || key.isBlank() || current.optString("key") != key -> "unavailable"
            request.has("revision") && (revision.isEmpty() || revision != current.optString("revision")) -> "stale"
            type == "notif.reply" && (!current.optBoolean("reply") || request.optString("text").isBlank()) -> "unavailable"
            type == "notif.action" && (index !in 0..2 || index >= (current.optJSONArray("actions")?.length() ?: 0)) -> "unavailable"
            !allowed() -> "denied"
            else -> try { perform(type); "" } catch (_: Exception) { "unavailable" }
        }
        val id = request.optString("requestId")
        if (id.isEmpty() || id.length > 80) return null // Unversioned PCs do not wait for a response.
        return JSONObject().put("t","notif.result").put("key",key).put("op",type)
            .put("requestId",id).put("ok",error.isEmpty()).put("reason",error)
    }
}
