package com.pocketlink.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restore only user-enabled runtimes; never starts camera/microphone or grants permissions. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if(intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED,Intent.ACTION_TIME_CHANGED,Intent.ACTION_TIMEZONE_CHANGED,android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED))return
        Prefs.init(context)
        ScenarioSchedule.cancel(context)
        if(intent.action==Intent.ACTION_BOOT_COMPLETED||intent.action==Intent.ACTION_MY_PACKAGE_REPLACED){
            if (Prefs.autoConnect && Prefs.lastPc()?.key != null) LinkService.start(context, restore = true)
            AutomationService.restore(context)
        }else if(AutomationService.storedBackgroundEnabled(context)){
            Hub.init(context);Automation.refresh()
        }
    }
}
