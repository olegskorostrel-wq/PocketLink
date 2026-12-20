package com.pocketlink.app

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*

/** Visible, explicitly started transfer session; never restarts a receiver silently after a reboot. */
class NearbyService: Service() {
    private var discovery:NearbyDiscovery?=null
    private val refresh:()->Unit={ notifyState() }
    override fun onCreate(){
        super.onCreate();NearbyTransfer.init(this)
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("nearby", "Передача между телефонами",NotificationManager.IMPORTANCE_LOW))
        val notification=notification()
        startForeground(6301,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        NearbyTransfer.observe(refresh)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action=="stop"){NearbyTransfer.stop();stopSelf();return START_NOT_STICKY}
        notifyState();return START_NOT_STICKY
    }
    private fun stopAdvertising() {
        val session = discovery
        discovery = null
        session?.stop()
    }
    private var lastNotification=0L
    private fun notifyState(){
        val allowed=Build.VERSION.SDK_INT<31 || checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE)==android.content.pm.PackageManager.PERMISSION_GRANTED
        if (NearbyTransfer.invitation == null || !allowed) {
            stopAdvertising()
        } else if (discovery == null) {
            lateinit var session: NearbyDiscovery
            session = NearbyDiscovery(this, { _, _ -> }, { text ->
                if (discovery === session && NearbyTransfer.invitation != null) NearbyTransfer.discoveryNotice(text)
            })
            discovery = session
            session.advertise()
        }
        val now=SystemClock.elapsedRealtime()
        if(now-lastNotification>=750){lastNotification=now;getSystemService(NotificationManager::class.java).notify(6301,notification())}
    }
    private fun notification():Notification {
        val open=PendingIntent.getActivity(this,0,Intent(this,NearbyActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,1,Intent(this,NearbyService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,"nearby").setSmallIcon(R.drawable.ic_stat).setContentTitle("PocketLink · телефон ↔ телефон")
            .setContentText(NearbyTransfer.status).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null,"Остановить",stop).build()).build()
    }
    override fun onTimeout(startId:Int,fgsType:Int){NearbyTransfer.stop("Android ограничил время фоновой передачи. Откройте сеанс заново");stopSelf()}
    override fun onDestroy(){NearbyTransfer.unobserve(refresh);stopAdvertising();super.onDestroy()}
    override fun onBind(intent:Intent?)=null
}
