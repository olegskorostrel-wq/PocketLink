package com.pocketlink.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.*
import android.os.Build
import org.json.*
import java.util.*

/** One OS wake-up for the next enabled civil-time event; no minute polling or downloaded code. */
internal object ScenarioSchedule {
    private const val ACTION="com.pocketlink.app.SCENARIO_ALARM"
    private fun store(ctx:Context)=ctx.getSharedPreferences("scenario-alarm-v1",Context.MODE_PRIVATE)
    private fun manager(ctx:Context)=ctx.getSystemService(AlarmManager::class.java)
    fun exactAllowed(ctx:Context)=Build.VERSION.SDK_INT<31||manager(ctx).canScheduleExactAlarms()
    fun hasSchedules(ctx:Context)=Modules.enabled(ctx,"automation")&&Automation.rules().any{r->r.optBoolean("enabled")&&ScenarioRules.objects(r.getJSONArray("when")).any{it.optString("type")=="time"}}
    fun next(rules:List<JSONObject>,after:Long,zone:TimeZone=TimeZone.getDefault()):Long? {
        val times=rules.filter{it.optBoolean("enabled")}.flatMap{ScenarioRules.objects(it.getJSONArray("when"))}.filter{it.optString("type")=="time"}
        var result:Long?=null
        for(trigger in times){val parts=trigger.optString("at").split(':');if(parts.size!=2)continue
            val hour=parts[0].toIntOrNull()?:continue;val minute=parts[1].toIntOrNull()?:continue
            if(hour !in 0..23||minute !in 0..59)continue
            val days=trigger.optString("days","1,2,3,4,5,6,7").split(',').mapNotNull{it.toIntOrNull()}.toSet()
            for(offset in 0..7){val c=Calendar.getInstance(zone).apply{timeInMillis=after;add(Calendar.DATE,offset);set(Calendar.HOUR_OF_DAY,hour);set(Calendar.MINUTE,minute);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)}
                // A nonexistent DST time is skipped rather than silently moved to another hour.
                if(c.get(Calendar.HOUR_OF_DAY)!=hour||c.get(Calendar.MINUTE)!=minute)continue
                if((c.get(Calendar.DAY_OF_WEEK)+5)%7+1 !in days||c.timeInMillis<=after)continue
                val value=c.timeInMillis;if(result==null||value<result)result=value;break
            }
        };return result
    }
    private fun pending(ctx:Context,at:Long=0,id:String="")=PendingIntent.getBroadcast(ctx,6303,Intent(ctx,ScenarioAlarmReceiver::class.java).setAction(ACTION).putExtra("at",at).putExtra("id",id),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    @Synchronized fun cancel(ctx:Context){manager(ctx).cancel(pending(ctx));store(ctx).edit().remove("at").remove("id").remove("exact").commit()}
    @Synchronized fun reconcile(ctx:Context,force:Boolean=false){
        val at=if(hasSchedules(ctx))next(Automation.rules(),System.currentTimeMillis())else null
        if(at==null){cancel(ctx);return}
        val prefs=store(ctx);val exact=exactAllowed(ctx)
        if(!force&&prefs.getLong("at",0)==at&&prefs.getBoolean("exact",false)==exact)return
        val id=UUID.randomUUID().toString();manager(ctx).cancel(pending(ctx))
        check(prefs.edit().putLong("at",at).putString("id",id).putBoolean("exact",exact).commit()){"Не удалось сохранить расписание"}
        val operation=pending(ctx,at,id)
        try{
            try{if(exact)manager(ctx).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,operation)else manager(ctx).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,operation)}
            catch(_:SecurityException){prefs.edit().putBoolean("exact",false).commit();manager(ctx).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,operation)}
        }catch(error:Exception){prefs.edit().remove("at").remove("id").commit();throw error}
    }
    @Synchronized fun consume(ctx:Context,intent:Intent):Long? {
        if(intent.action!=ACTION)return null
        val prefs=store(ctx);val at=prefs.getLong("at",0)
        if(at==0L||intent.getLongExtra("at",0)!=at||intent.getStringExtra("id")!=prefs.getString("id",null))return null
        // Consume before executing. A repeated PendingIntent or process restart cannot run it twice.
        if(!prefs.edit().remove("at").remove("id").commit())return null
        return at
    }
    @Synchronized fun claim(ctx:Context,rule:String,at:Long):Boolean {
        val prefs=store(ctx);val receipts=runCatching{JSONObject(prefs.getString("receipts","{}"))}.getOrDefault(JSONObject())
        val c=Calendar.getInstance().apply{timeInMillis=at}
        val key=rule+":"+listOf(Calendar.YEAR,Calendar.DAY_OF_YEAR,Calendar.HOUR_OF_DAY,Calendar.MINUTE).joinToString(":"){c.get(it).toString()}
        if(receipts.has(key))return false
        val now=System.currentTimeMillis();receipts.keys().asSequence().toList().filter{receipts.optLong(it)<now-8*86400000L}.forEach{receipts.remove(it)}
        if(receipts.length()>=4096)return false
        return prefs.edit().putString("receipts",receipts.put(key,now).toString()).commit()
    }
}

/** Not exported: only our immutable AlarmManager PendingIntent can request scheduled execution. */
class ScenarioAlarmReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        val at=ScenarioSchedule.consume(context,intent)?:return
        val pending=goAsync()
        Hub.init(context)
        android.os.Handler(android.os.Looper.getMainLooper()).post{
            try{
                Automation.scheduled(at)
                runCatching{ScenarioSchedule.reconcile(context)}.onFailure{Automation.scheduleError(it)}
            }finally{pending.finish()}
        }
    }
}
