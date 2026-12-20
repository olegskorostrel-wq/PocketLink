package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.service.notification.StatusBarNotification
import com.pocketlink.app.*
import org.json.*
import java.io.File

object AutomationQa {
    fun run(runner:Instrumentation,options:Bundle){
        val ctx=runner.targetContext;Hub.init(ctx);val prefs=ctx.getSharedPreferences("scenarios-v1",Context.MODE_PRIVATE);val original=prefs.all
        val reports=mutableListOf<String>();val folder=File(ctx.getExternalFilesDir(null),"automation-qa").apply{mkdirs()}
        fun ui(action:()->Unit)=runner.runOnMainSync(action)
        fun waitFor(predicate:()->Boolean){val until=System.currentTimeMillis()+18000;while(!predicate()){check(System.currentTimeMillis()<until){"Timeout state=${Hub.state}, error=${Hub.lastError}, automation=${Hub.can("automation")}, commands=${Hub.commands.length()}"};Thread.sleep(100)}}
        fun test(name:String,action:()->Unit){try{action();reports+="PASS $name"}catch(e:Throwable){reports+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",reports.last()+"\n")})}
        val runId="qa-"+java.util.UUID.randomUUID().toString().take(12)
        fun rule(id:String=runId)=JSONObject().put("id",id).put("name","Проверка уведомления").put("enabled",false).put("cooldown",5)
            .put("when",JSONArray().put(JSONObject().put("type","notification").put("pkg","qa.chat").put("title","Тестовый контакт "+runId).put("text","Проверочное сообщение")))
            .put("then",JSONArray().put(JSONObject().put("type","pc.action").put("id","qa-auto").put("pc",Prefs.pcByHost("127.0.0.1")?.fingerprint?:"0".repeat(64)))).put("else",JSONArray())
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try{
            test("nested AND OR NOT and numeric conditions"){
                val leaf=JSONObject().put("op","gte").put("key","battery").put("value","20")
                val not=JSONObject().put("op","not").put("item",JSONObject().put("op","eq").put("key","online").put("value","false"))
                val all=JSONObject().put("op","all").put("items",JSONArray().put(leaf).put(not));val r=rule().put("if",all);ScenarioRules.validate(r)
                check(ScenarioRules.condition(all,JSONObject().put("battery",60).put("online",true)))
                check(!ScenarioRules.condition(all,JSONObject().put("battery",10).put("online",true)))
                val malformed=JSONObject(all.toString()).put("items",JSONArray().put("bad"));check(runCatching{ScenarioRules.validate(rule().put("if",malformed))}.isFailure)
            }
            test("bounded data rejects arbitrary actions and invalid schedules"){
                check(runCatching{ScenarioRules.validate(rule().put("then",JSONArray().put(JSONObject().put("type","shell").put("value","never"))))}.isFailure)
                check(runCatching{ScenarioRules.validate(rule().put("when",JSONArray().put(JSONObject().put("type","time").put("at","25:72"))))}.isFailure)
                check(!ScenarioRules.matches(rule().getJSONArray("when").getJSONObject(0),JSONObject().put("type","notification").put("pkg","spoof.chat").put("title","Тестовый контакт "+runId).put("text","Проверочное сообщение")))
            }
            test("dry run does not execute Windows or modify cooldown"){
                Automation.save(listOf(rule()));ui{Automation.manual(runId,true)};waitFor{Automation.history().firstOrNull()?.optString("message")?.contains("без действий")==true};check(!prefs.contains("last_"+runId));check(Automation.history().first().optString("message").contains("без действий"))
            }
            test("scenario editor and draft render on the real activity"){
                ui{act.openUtility(ScenarioPage(act))};runner.waitForIdleSync();runner.uiAutomation.takeScreenshot()?.let{b->File(folder,"scenario-list.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}
            }
            test("isolated TLS host exposes only approved automation IDs"){
                ui{Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else options.getString("pairing")?:error("No QA pairing"))};waitFor{Hub.state==Hub.State.ONLINE&&Hub.connectedId!=null&&Prefs.pcByHost("127.0.0.1")?.fingerprint==Hub.connectedId&&Hub.can("automation")&&ScenarioRules.objects(Hub.commands).any{it.optString("id")=="qa-auto"&&it.optBoolean("automationAllowed")}}
            }
            test("fresh notification hook reaches approved Windows action and suppresses duplicate/history"){
                val r=rule().put("enabled",true);Automation.save(listOf(r));Thread.sleep(500)
                val notification=Notification.Builder(ctx,"qa").setContentTitle("Тестовый контакт "+runId).setContentText("Проверочное сообщение").setSmallIcon(R.drawable.ic_stat).build()
                fun sbn(time:Long)=StatusBarNotification("qa.chat","qa.chat",6,runId,10000,0,0,notification,android.os.Process.myUserHandle(),time)
                val now=System.currentTimeMillis();Automation.notification(ctx,sbn(now));waitFor{Automation.history().any{it.optString("message")=="Выполнено шагов: 1"}}
                val count=Automation.history().size;Automation.notification(ctx,sbn(now));Automation.notification(ctx,sbn(now-120000));Thread.sleep(500);check(Automation.history().size==count)
            }
            test("module disable stops rules and removes foreground monitoring"){
                ui{Modules.setEnabled(ctx,"automation",false)};runner.waitForIdleSync();check(!Automation.active());val count=Automation.history().size;Automation.event(JSONObject().put("type","notification"));Thread.sleep(300);check(Automation.history().size==count)
                ui{Modules.setEnabled(ctx,"automation",true)}
            }
            test("Windows event requires exact target fingerprint and executable"){
                val fingerprint=Prefs.pcByHost(Hub.pcHost)?.fingerprint?:"0".repeat(64)
                val trigger=JSONObject().put("type","pc.program.started").put("process","Discord.exe").put("pc",fingerprint)
                ScenarioRules.validate(rule().put("when",JSONArray().put(trigger)))
                check(ScenarioRules.matches(trigger,JSONObject().put("type","pc.program.started").put("process","discord").put("pc",fingerprint)))
                check(!ScenarioRules.matches(trigger,JSONObject().put("type","pc.program.started").put("process","discordhelper").put("pc",fingerprint)))
                check(!ScenarioRules.matches(trigger,JSONObject().put("type","pc.program.started").put("process","discord").put("pc","1".repeat(64))))
            }
            test("real Windows child-process event crosses TLS and executes only approved action"){
                val captured=java.util.concurrent.atomic.AtomicReference<JSONObject?>();val observer=object:Hub.Observer{override fun onHub(ev:String,data:Any?){if(ev=="json"&&data is JSONObject&&data.optString("t")=="automation.event")captured.set(JSONObject(data.toString()))}}
                ui{Hub.observe(observer);Modules.setEnabled(ctx,"apps",true)}
                try{
                    val fingerprint=Prefs.pcByHost(Hub.pcHost)?.fingerprint?:error("No test PC")
                    val r=rule("qa-windows-event").put("name","Проверка Windows EXE").put("enabled",true).put("when",JSONArray().put(JSONObject().put("type","pc.program.started").put("pc",fingerprint).put("process","pocketlink.qaeventfixture")))
                    Automation.save(listOf(r));runner.waitForIdleSync();Thread.sleep(700);ui{Hub.send("qa.process.fixture")}
                    waitFor{Automation.history().any{it.optString("rule")=="Проверка Windows EXE"&&it.optString("message")=="Выполнено шагов: 1"}}
                    check(captured.get()!=null);val count=Automation.history().count{it.optString("rule")=="Проверка Windows EXE"&&it.optBoolean("ok")}
                    val method=Automation.javaClass.getDeclaredMethod("windowsEvent",JSONObject::class.java).apply{isAccessible=true};method.invoke(Automation,captured.get());Thread.sleep(300)
                    check(Automation.history().count{it.optString("rule")=="Проверка Windows EXE"&&it.optBoolean("ok")}==count)
                }finally{ui{Hub.unobserve(observer)}}
            }
            test("Russian visual editor exposes Windows event sources"){
                fun labels(v:android.view.View):List<android.widget.TextView> = (if(v is android.widget.TextView)listOf(v)else emptyList())+(if(v is android.view.ViewGroup)(0 until v.childCount).flatMap{labels(v.getChildAt(it))}else emptyList())
                fun click(text:String){ui{val label=labels(act.window.decorView).first{it.text.toString()==text};var target:android.view.View=label;while(!target.isClickable&&target.parent is android.view.View)target=target.parent as android.view.View;check(target.performClick())};runner.waitForIdleSync()}
                ui{act.openUtility(ScenarioPage(act))};click("Создать сценарий");click("Добавить событие");Thread.sleep(350)
                runner.uiAutomation.takeScreenshot()?.let{b->File(folder,"windows-sources-editor.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}
                runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            }
        }finally{
            ui{Automation.save(emptyList())};runner.waitForIdleSync();val edit=prefs.edit().clear();original.forEach{(k,v)->when(v){is String->edit.putString(k,v);is Long->edit.putLong(k,v);is Int->edit.putInt(k,v);is Boolean->edit.putBoolean(k,v);is Set<*>->edit.putStringSet(k,v.filterIsInstance<String>().toSet())}};edit.commit();Automation.refresh();ui{act.finish()}
        }
        File(folder,"report.txt").writeText(reports.joinToString("\n")+"\nNotification input is synthetic; listener permissions and physical background delivery remain unverified.")
        runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",reports.joinToString("\n"))})
    }
}
