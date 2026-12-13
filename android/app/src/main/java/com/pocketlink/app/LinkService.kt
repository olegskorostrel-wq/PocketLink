package com.pocketlink.app

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Держит процесс живым, пока есть связь с ПК (или идёт переподключение). Вся логика в [Hub]. */
class LinkService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        pending = false
        // Honour every accepted foreground start before doing any application work,
        // including a request cancelled while Android was still creating the service.
        try {
            Notifier.createChannels(this)
            val notification = Notifier.linkNotification(this)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(Notifier.ID_LINK, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else startForeground(Notifier.ID_LINK, notification)
        } catch (e: RuntimeException) {
            android.util.Log.w("PocketLink", "LinkService foreground: " + e.javaClass.simpleName)
            Hub.serviceAlive = false
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (cancelPending) {
            cancelPending = false
            stopSelf(startId)
            return START_NOT_STICKY
        }
        Hub.serviceAlive = true
        Prefs.init(this)
        Hub.init(this)
        if (intent == null || intent.getBooleanExtra(RESTORE, false)) {
            if (Prefs.autoConnect && Prefs.lastPc()?.key != null) Hub.autoConnectIfNeeded()
            else {
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Hub.serviceAlive = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val RESTORE = "restore"
        // Called only on the main thread, including boot and package broadcasts.
        private var pending = false
        private var cancelPending = false

        fun start(ctx: Context, restore: Boolean = false) {
            cancelPending = false
            if (pending || Hub.serviceAlive) return
            pending = true
            try {
                ctx.startForegroundService(Intent(ctx, LinkService::class.java).putExtra(RESTORE, restore))
            } catch (e: RuntimeException) {
                pending = false
                android.util.Log.w("PocketLink", "LinkService start: " + e.javaClass.simpleName)
            }
        }

        fun stop(ctx: Context) {
            if (pending) {
                cancelPending = true
                return
            }
            Hub.serviceAlive = false
            ctx.stopService(Intent(ctx, LinkService::class.java))
        }
    }
}
