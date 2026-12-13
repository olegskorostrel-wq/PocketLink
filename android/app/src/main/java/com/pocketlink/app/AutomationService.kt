package com.pocketlink.app

import android.app.*
import android.content.Intent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.*

/** Only explicitly enabled rules start this visible automation runtime; no dataSync time-limit misuse. */
class AutomationService:Service(){
    override fun onCreate(){super.onCreate();getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("automation","Локальные сценарии",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,1,Intent(this,AutomationService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        val notification=Notification.Builder(this,"automation").setSmallIcon(R.drawable.ic_stat).setContentTitle("PocketLink · сценарии включены").setContentText("Локальная обработка выбранных событий").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null,"Выключить",stop).build()).build()
        if(Build.VERSION.SDK_INT>=34)startForeground(6302,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)else startForeground(6302,notification)
        running=true
        getSharedPreferences("scenario-alarm-v1",Context.MODE_PRIVATE).edit().remove("restore-error").apply()
        Hub.init(this)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action=="stop"){Automation.init(this);Modules.setEnabled(this,"automation",false);stopSelf()}
        if(!Automation.needsBackground()){stopSelf();return START_NOT_STICKY}
        return START_STICKY
    }
    override fun onBind(intent:Intent?)=null
    override fun onDestroy(){running=false;super.onDestroy()}
    companion object {
        @Volatile var running=false
            private set
        /** Check stored opt-in before loading any optional runtime, independently of PC autoConnect. */
        fun storedBackgroundEnabled(context:Context):Boolean{
            Prefs.init(context)
            if(!Modules.enabled(context,"automation"))return false
            val saved=runCatching{org.json.JSONArray(context.getSharedPreferences("scenarios-v1",Context.MODE_PRIVATE).getString("rules","[]"))}.getOrDefault(org.json.JSONArray())
            return ScenarioRules.objects(saved).any{it.optBoolean("enabled")&&ScenarioRules.objects(it.optJSONArray("when")?:org.json.JSONArray()).any{t->t.optString("type")!="manual"}}
        }
        fun restore(context:Context){
            if(!storedBackgroundEnabled(context))return
            runCatching{context.startForegroundService(Intent(context,AutomationService::class.java))}
                .onFailure{context.getSharedPreferences("scenario-alarm-v1",Context.MODE_PRIVATE).edit().putString("restore-error",it.javaClass.simpleName).apply()}
        }
    }
}
