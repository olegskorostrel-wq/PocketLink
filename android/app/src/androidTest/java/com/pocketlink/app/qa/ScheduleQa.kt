package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import com.pocketlink.app.*
import org.json.*
import java.io.File
import java.util.*

/** Local variables only; no real PC, device control, network changes or user notifications. */
object ScheduleQa {
    fun run(runner:Instrumentation,options:Bundle){
        val ctx=runner.targetContext;Prefs.init(ctx)
        val folder=File(ctx.getExternalFilesDir(null),"schedule-qa").apply{mkdirs()}
        val reports=mutableListOf<String>()
        fun test(name:String,action:()->Unit){try{action();reports+="PASS $name"}catch(e:Throwable){reports+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",reports.last()+"\n")})}
        fun finish(){File(folder,"report-${options.getString("phase","checks")}.txt").writeText(reports.joinToString("\n"));runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",reports.joinToString("\n"))})}
        val saved=ctx.getSharedPreferences("scenarios-v1",Context.MODE_PRIVATE)
        val alarms=ctx.getSharedPreferences("scenario-alarm-v1",Context.MODE_PRIVATE)
        fun snapshot(p:android.content.SharedPreferences)=JSONObject().also{j->p.all.forEach{(key,value)->j.put(key,value)}}
        fun restore(p:android.content.SharedPreferences,data:JSONObject){val edit=p.edit().clear();data.keys().forEach{k->when(val v=data.get(k)){is String->edit.putString(k,v);is Boolean->edit.putBoolean(k,v);is Number->edit.putLong(k,v.toLong())}};check(edit.commit())}
        fun rule(at:String,days:String="1,2,3,4,5,6,7")=JSONObject().put("id","qa-os-schedule").put("name","Проверка системного расписания").put("enabled",true).put("cooldown",5)
            .put("when",JSONArray().put(JSONObject().put("type","time").put("at",at).put("days",days)))
            .put("then",JSONArray().put(JSONObject().put("type","variable").put("key","qa_alarm").put("value","delivered"))).put("else",JSONArray())
        fun utc(value:String)=java.time.Instant.parse(value).toEpochMilli()
        val bootFile=File(folder,"boot-backup.json")
        if(options.getString("phase")=="verifyBoot"){
            test("BOOT_COMPLETED restores opted-in automation with PC autoConnect disabled"){
                check(bootFile.isFile);check(!Prefs.autoConnect)
                // Starting instrumentation restarts the target process: the shell must observe the
                // restored foreground service BEFORE instrumentation, not after it has killed it.
                check(options.getString("bootObserved")=="true"){"External pre-instrumentation service observation is required; run qa/check-schedule-boot.ps1"}
            }
            if(bootFile.isFile){val backup=JSONObject(bootFile.readText());restore(saved,backup.getJSONObject("rules"));restore(alarms,backup.getJSONObject("alarms"));Prefs.autoConnect=backup.getBoolean("autoConnect");ctx.getSharedPreferences("modules",Context.MODE_PRIVATE).edit().putBoolean("enabled_automation",backup.getBoolean("module")).commit();Hub.init(ctx);Automation.refresh();bootFile.delete()}
            finish();return
        }
        Hub.init(ctx)
        val backup=snapshot(saved);val alarmBackup=snapshot(alarms);val enabled=Modules.enabled(ctx,"automation");val autoConnect=Prefs.autoConnect
        if(options.getString("phase")=="prepareBoot"){
            check(!bootFile.exists()){"Previous boot fixture needs restoration"}
            bootFile.writeText(JSONObject().put("rules",backup).put("alarms",alarmBackup).put("module",enabled).put("autoConnect",autoConnect).toString())
            val r=rule("23:00").put("when",JSONArray().put(JSONObject().put("type","battery")))
            Prefs.autoConnect=false;Modules.setEnabled(ctx,"automation",true);Automation.save(listOf(r));runner.waitForIdleSync()
            test("boot fixture persists opt-in independently of autoConnect"){check(AutomationService.storedBackgroundEnabled(ctx)&&!Prefs.autoConnect)}
            finish();return
        }
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try{
            test("calendar selects enabled weekly times and skips nonexistent DST wall time"){
                val zone=TimeZone.getTimeZone("UTC")
                check(ScenarioSchedule.next(listOf(rule("23:00","1")),utc("2026-12-11T12:00:00Z"),zone)==utc("2026-12-14T23:00:00Z"))
                check(ScenarioSchedule.next(listOf(rule("23:00").put("enabled",false)),System.currentTimeMillis(),zone)==null)
                check(ScenarioSchedule.next(listOf(rule("02:30")),utc("2027-03-14T05:00:00Z"),TimeZone.getTimeZone("America/New_York"))==utc("2027-03-15T06:30:00Z"))
            }
            test("persisted receipts reject duplicate schedule execution"){
                val at=System.currentTimeMillis();val id=UUID.randomUUID().toString();check(ScenarioSchedule.claim(ctx,id,at));check(!ScenarioSchedule.claim(ctx,id,at))
            }
            test("disabled module cancels its OS alarm without deleting rules"){
                runner.runOnMainSync{Modules.setEnabled(ctx,"automation",true);Automation.save(listOf(rule("23:00")))};runner.waitForIdleSync();check(alarms.getLong("at",0)>System.currentTimeMillis())
                runner.runOnMainSync{Modules.setEnabled(ctx,"automation",false)};runner.waitForIdleSync();check(alarms.getLong("at",0)==0L);check(Automation.rules().isNotEmpty());check(!AutomationService.storedBackgroundEnabled(ctx))
            }
            test("late schedule is explained and never executed"){
                runner.runOnMainSync{Modules.setEnabled(ctx,"automation",true);Automation.save(listOf(rule("23:00")))};runner.waitForIdleSync()
                Automation.scheduled(System.currentTimeMillis()-360000);check(Automation.history().first().optString("message").contains("5 минут"))
            }
            test(if(options.getString("phase")=="denied")"denied exact-alarm permission registers inexact alarm and explains limitation"else"OS AlarmManager delivers enabled scenario while activity is backgrounded"){
                val denied=options.getString("phase")=="denied"
                check(ScenarioSchedule.exactAllowed(ctx)!=denied){"Set the exact-alarm app-op only on the dedicated QA emulator to match this test phase"}
                val at=((System.currentTimeMillis()+5000)/60000+1)*60000
                val cal=Calendar.getInstance().apply{timeInMillis=at};val time=String.format(Locale.ROOT,"%02d:%02d",cal.get(Calendar.HOUR_OF_DAY),cal.get(Calendar.MINUTE))
                saved.edit().putString("variables","{}").commit()
                runner.runOnMainSync{Automation.save(listOf(rule(time)))};runner.waitForIdleSync()
                lateinit var page:ScenarioPage
                runner.runOnMainSync{page=ScenarioPage(act);act.openUtility(page)};runner.waitForIdleSync();Thread.sleep(350)
                runner.runOnMainSync{(page.root as android.widget.ScrollView).scrollTo(0,600)};Thread.sleep(200)
                check((page.root as android.widget.ScrollView).scrollY>0){"Schedule warning must be visible in the screenshot"}
                runner.uiAutomation.takeScreenshot()?.let{b->File(folder,if(denied)"schedule-inexact.png"else"schedule-exact.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}
                check(alarms.getLong("at",0)==at&&alarms.getBoolean("exact",false)!=denied)
                if(denied){
                    val root=runner.uiAutomation.rootInActiveWindow;check(root?.packageName?.toString()==ctx.packageName){"Unexpected system permission dialog"}
                    fun text(node:android.view.accessibility.AccessibilityNodeInfo):String=node.text?.toString().orEmpty()+(0 until node.childCount).joinToString(""){index->node.getChild(index)?.let(::text).orEmpty()}
                    check(text(root).contains("Без разрешения Android может задерживать события"))
                    return@test
                }
                runner.uiAutomation.executeShellCommand("input keyevent 3").close()
                val doze=options.getString("doze")=="true"
                if(doze){
                    runner.uiAutomation.executeShellCommand("dumpsys battery unplug").close()
                    runner.uiAutomation.executeShellCommand("input keyevent 223").close()
                    val parcel=runner.uiAutomation.executeShellCommand("dumpsys deviceidle force-idle")
                    val state=android.os.ParcelFileDescriptor.AutoCloseInputStream(parcel).bufferedReader().use{it.readText()}
                    check(state.contains("forced",true)&&state.contains("idle",true)){"Device did not enter forced idle: $state"}
                    File(folder,"doze-state.txt").writeText(state)
                }
                val deadline=at+12000;while(!JSONObject(saved.getString("variables","{}")?:"{}").has("qa_alarm")&&System.currentTimeMillis()<deadline)Thread.sleep(150)
                check(JSONObject(saved.getString("variables","{}")?:"{}").optString("qa_alarm")=="delivered"){"OS alarm did not execute local variable action"}
                check(alarms.getLong("at",0)>at);check(Automation.history().count{it.optString("rule")=="Проверка системного расписания"&&it.optBoolean("ok")}==1)
            }
        }finally{
            if(options.getString("doze")=="true"){
                runner.uiAutomation.executeShellCommand("dumpsys deviceidle unforce").close()
                runner.uiAutomation.executeShellCommand("dumpsys battery reset").close()
                runner.uiAutomation.executeShellCommand("input keyevent 224").close()
            }
            runner.runOnMainSync{Automation.save(emptyList())};runner.waitForIdleSync();ScenarioSchedule.cancel(ctx);restore(saved,backup);restore(alarms,alarmBackup)
            Prefs.autoConnect=autoConnect;ctx.getSharedPreferences("modules",Context.MODE_PRIVATE).edit().putBoolean("enabled_automation",enabled).commit();Automation.refresh();runner.runOnMainSync{act.finish()}
        }
        finish()
    }
}
