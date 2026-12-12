package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.*
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Synthetic call events → actual phone engine/TLS/Windows logic; the Windows audio adapter is fake. */
object AudioScenarioQa {
    fun run(runner:Instrumentation){
        val ctx=runner.targetContext;Hub.init(ctx);val prefs=ctx.getSharedPreferences("scenarios-v1",Context.MODE_PRIVATE);val original=prefs.all
        val modulePrefs=ctx.getSharedPreferences("modules",Context.MODE_PRIVATE);val moduleOriginal=modulePrefs.all
        val scratch=ctx.getSharedPreferences("scenario-draft",Context.MODE_PRIVATE);val scratchOriginal=scratch.all
        val folder=File(ctx.getExternalFilesDir(null),"audio-scenario-qa").apply{mkdirs()};val reports=mutableListOf<String>()
        val received=LinkedBlockingQueue<JSONObject>();val observer=object:Hub.Observer{override fun onHub(ev:String,data:Any?){if(ev=="json"&&data is JSONObject&&data.optString("t")=="qa.audio.state")received.offer(data)}}
        fun ui(action:()->Unit)=runner.runOnMainSync(action)
        fun waitFor(predicate:()->Boolean){val until=System.currentTimeMillis()+18000;while(!predicate()){check(System.currentTimeMillis()<until){"Timeout: ${Hub.lastError}"};Thread.sleep(100)}}
        fun test(name:String,action:()->Unit){try{action();reports+="PASS $name"}catch(e:Throwable){reports+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",reports.last()+"\n")})}
        fun audio(command:String="qa.audio.state"):Int{received.clear();ui{Hub.send(command)};val r=received.poll(10,TimeUnit.SECONDS)?:error("No isolated audio response");check(r.optBoolean("fake")){"Only a fake QA audio endpoint may be tested"};return r.getInt("percent")}
        fun rule(id:String,operation:String,state:String)=JSONObject().put("id",id).put("name",id).put("enabled",true).put("cooldown",5)
            .put("when",JSONArray().put(JSONObject().put("type","call").put("state",state)))
            .put("then",JSONArray().put(JSONObject().put("type","pc.audio").put("pc",Prefs.pcByHost("127.0.0.1")?.fingerprint?:"0".repeat(64)).put("operation",operation).put("slot","qa_call").put("percent",20))).put("else",JSONArray())
        fun restore(p:SharedPreferences,snapshot:Map<String,*>){val edit=p.edit().clear();snapshot.forEach{(k,v)->when(v){is String->edit.putString(k,v);is Long->edit.putLong(k,v);is Int->edit.putInt(k,v);is Boolean->edit.putBoolean(k,v);is Set<*>->edit.putStringSet(k,v.filterIsInstance<String>().toSet())}};check(edit.commit())}
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try{
            ui{Hub.observe(observer);Modules.setEnabled(ctx,"automation",true);Modules.setEnabled(ctx,"communications",true);Hub.connect("127.0.0.1",null)}
            test("TLS advertises typed audio and separate per-device consent"){
                waitFor{Hub.state==Hub.State.ONLINE&&Hub.supportsAutomationAudio&&Hub.can("automationAudio")&&Hub.can("automation")};check(audio("qa.audio.reset")==80)
            }
            test("synthetic call ring and end run scoped duck and restore over TLS"){
                ui{Automation.save(listOf(rule("qa-call-start","duck","ring"),rule("qa-call-end","restore","ended")))};runner.waitForIdleSync()
                Automation.event(JSONObject().put("type","call").put("state","ring"));waitFor{audio()==20}
                Automation.event(JSONObject().put("type","call").put("state","ended"));waitFor{audio()==80}
                check(Automation.history().any{it.optString("message").contains("Предыдущая громкость восстановлена")})
            }
            test("disconnect removes unchanged duck; new session does not inherit stale ownership"){
                ui{Automation.save(listOf(rule("qa-disconnect","duck","ring")))};runner.waitForIdleSync();Automation.event(JSONObject().put("type","call").put("state","ring"));waitFor{audio()==20}
                ui{Hub.disconnect()};Thread.sleep(500);ui{Hub.connect("127.0.0.1",null)};waitFor{Hub.state==Hub.State.ONLINE};check(audio()==80)
            }
            test("typed action bound to another PC cannot reach Windows"){
                val wrong=rule("qa-wrong-pc","duck","ring");wrong.getJSONArray("then").getJSONObject(0).put("pc","0".repeat(64))
                ui{Automation.save(listOf(wrong))};runner.waitForIdleSync();Automation.manual("qa-wrong-pc",false)
                waitFor{Automation.history().any{it.optString("rule")=="qa-wrong-pc"&&!it.optBoolean("ok")}};check(audio()==80)
            }
            test("Russian editor exposes audio actions without requesting phone permissions"){
                fun labels(v:View):List<TextView> = (if(v is TextView&&v.isShown)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{labels(v.getChildAt(it))}else emptyList())
                fun click(text:String){ui{val label=labels(act.window.decorView).first{it.text.toString()==text};var target:View=label;while(!target.isClickable&&target.parent is View)target=target.parent as View;check(target.performClick())};runner.waitForIdleSync()}
                ui{act.openUtility(ScenarioPage(act))};click("Создать сценарий");click("Добавить действие");Thread.sleep(350)
                fun shot(name:String){runner.waitForIdleSync();Thread.sleep(250);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,name+".png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
                fun dialogClick(text:String){val root=runner.uiAutomation.rootInActiveWindow?:error("No active dialog");val node=root.findAccessibilityNodeInfosByText(text).firstOrNull{it.text?.toString()==text}?:error("Dialog choice missing: $text")
                    if(!node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)){val rect=android.graphics.Rect();node.getBoundsInScreen(rect);check(!rect.isEmpty){"Dialog choice has no bounds: $text"};val at=android.os.SystemClock.uptimeMillis();for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){val event=MotionEvent.obtain(at,at+30,action,rect.exactCenterX(),rect.exactCenterY(),0);check(runner.uiAutomation.injectInputEvent(event,true)){"Cannot tap dialog choice: $text"};event.recycle()}}
                    runner.waitForIdleSync();Thread.sleep(300)
                }
                shot("audio-action-picker");dialogClick("Приглушить / восстановить звук ПК");dialogClick("Приглушить и сохранить прежнюю громкость");shot("audio-action-form");dialogClick("Готово")
                check(JSONObject(scratch.getString("draft","{}")?:"{}").getJSONArray("then").getJSONObject(0).optString("type")=="pc.audio"){"Audio action was not saved to the visible editor draft"};shot("audio-action-editor")
            }
        }finally{
            ui{Hub.disconnect();Automation.save(emptyList())};runner.waitForIdleSync();restore(prefs,original);restore(modulePrefs,moduleOriginal);restore(scratch,scratchOriginal);Automation.refresh();ui{Hub.unobserve(observer);act.finish()}
        }
        File(folder,"report.txt").writeText(reports.joinToString("\n")+"\nSynthetic call source; fake Windows audio adapter. No physical call or PC volume tested.")
        runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",reports.joinToString("\n"))})
    }
}
