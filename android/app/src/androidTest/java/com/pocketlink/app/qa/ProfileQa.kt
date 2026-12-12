package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.*
import java.io.File
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Definitions are created by the real isolated Windows UI; all effects use QA adapters. */
object ProfileQa {
    fun run(runner:Instrumentation){
        val ctx=runner.targetContext;Hub.init(ctx);val store=ctx.getSharedPreferences("scenarios-v1",Context.MODE_PRIVATE);val original=store.all
        val modules=ctx.getSharedPreferences("modules",Context.MODE_PRIVATE);val originalModules=modules.all
        val replies=LinkedBlockingQueue<JSONObject>();val report=mutableListOf<String>();val folder=File(ctx.getExternalFilesDir(null),"profiles-qa").apply{mkdirs()}
        val observer=object:Hub.Observer{override fun onHub(ev:String,data:Any?){if(ev=="json"&&data is JSONObject&&data.optString("t") in listOf("profiles.result","qa.audio.state"))replies.offer(data)}}
        fun ui(action:()->Unit)=runner.runOnMainSync(action)
        fun waitFor(predicate:()->Boolean){val until=System.currentTimeMillis()+18000;while(!predicate()){check(System.currentTimeMillis()<until){"Timeout: ${Hub.lastError}"};Thread.sleep(100)}}
        fun test(name:String,action:()->Unit){try{action();report+="PASS $name"}catch(e:Throwable){report+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})}
        fun audio(reset:Boolean=false):Int{ui{Hub.send(if(reset)"qa.audio.reset"else"qa.audio.state")};val until=System.currentTimeMillis()+10000;while(System.currentTimeMillis()<until){val message=replies.poll(1,TimeUnit.SECONDS)?:continue;if(message.optString("t")=="qa.audio.state"){check(message.optBoolean("fake"));return message.getInt("percent")}};error("No fake QA audio response")}
        fun restore(p:SharedPreferences,snapshot:Map<String,*>){val edit=p.edit().clear();snapshot.forEach{(k,v)->when(v){is String->edit.putString(k,v);is Long->edit.putLong(k,v);is Int->edit.putInt(k,v);is Boolean->edit.putBoolean(k,v);is Set<*>->edit.putStringSet(k,v.filterIsInstance<String>().toSet())}};check(edit.commit())}
        fun labels(v:View):List<TextView> = (if(v is TextView&&v.isShown)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{labels(v.getChildAt(it))}else emptyList())
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(350);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,name+".png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        fun dialogClick(text:String){val root=runner.uiAutomation.rootInActiveWindow?:error("No active dialog");val node=root.findAccessibilityNodeInfosByText(text).first{it.text?.toString()==text};if(!node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)){val rect=android.graphics.Rect();node.getBoundsInScreen(rect);val now=android.os.SystemClock.uptimeMillis();for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){val e=MotionEvent.obtain(now,now+30,action,rect.exactCenterX(),rect.exactCenterY(),0);check(runner.uiAutomation.injectInputEvent(e,true));e.recycle()}};runner.waitForIdleSync()}
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var fixture:JSONObject?=null
        fun rule(id:String="qa-profile",pc:String=Prefs.pcByHost("127.0.0.1")?.fingerprint?:"0".repeat(64))=JSONObject().put("id",id).put("name",id).put("enabled",true).put("cooldown",5)
            .put("when",JSONArray().put(JSONObject().put("type","manual"))).put("then",JSONArray().put(JSONObject().put("type","pc.profile").put("id",fixture!!.getString("id")).put("pc",pc).put("requiresApps",false))).put("else",JSONArray())
        try{
            ui{Hub.observe(observer);Modules.setEnabled(ctx,"profiles",true);Hub.connect("127.0.0.1",null)}
            test("TLS supplies owner-created profile without exposing command values"){
                waitFor{Hub.state==Hub.State.ONLINE&&Hub.supportsProfiles&&Hub.pcProfiles.has("items")};fixture=ScenarioRules.objects(Hub.pcProfiles.getJSONArray("items")).first{it.optString("name")=="QA · Ночной"}
                check(fixture!!.isNull("commands")&&fixture!!.optBoolean("automationAllowed")&&fixture!!.optInt("volume")==25);check(audio(true)==80)
            }
            test("native profile page confirms and applies profile to fake Windows audio"){
                ui{Modules.setEnabled(ctx,"automation",false);act.openUtility(ProfilesPage(act))};runner.waitForIdleSync();Thread.sleep(500);shot("01-profiles-list")
                ui{labels(act.window.decorView).first{it.text.toString()=="Применить"}.performClick()};runner.waitForIdleSync();shot("02-manual-confirmation");dialogClick("Применить")
                waitFor{audio()==25};Thread.sleep(350);shot("03-manual-result");runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }
            test("scenario applies allowed profile over TLS using only its ID"){
                check(audio(true)==80);ui{Modules.setEnabled(ctx,"automation",true);Automation.save(listOf(rule()))};runner.waitForIdleSync();Automation.manual("qa-profile",false)
                waitFor{Automation.history().any{it.optString("rule")=="qa-profile"&&it.optString("message").contains("Профиль «QA · Ночной» применён")}};check(audio()==25)
            }
            test("disabling profile module pauses dependent rule without deleting it"){
                ui{Modules.setEnabled(ctx,"profiles",false)};runner.waitForIdleSync();check(Automation.rules().first{it.optString("id")=="qa-profile"}.optBoolean("enabled")==false)
                check(Destinations.available(act).none{it.id=="profiles"});ui{Modules.setEnabled(ctx,"profiles",true)};runner.waitForIdleSync();check(!Automation.rules().first{it.optString("id")=="qa-profile"}.optBoolean("enabled"))
            }
            test("profile action bound to another PC is refused before dispatch"){
                check(audio(true)==80);ui{Automation.save(listOf(rule("qa-wrong-profile","0".repeat(64))))};runner.waitForIdleSync();Automation.manual("qa-wrong-profile",false)
                waitFor{Automation.history().any{it.optString("rule")=="qa-wrong-profile"&&!it.optBoolean("ok")}};check(audio()==80)
            }
        }finally{ui{Hub.disconnect();Automation.save(emptyList())};runner.waitForIdleSync();restore(store,original);restore(modules,originalModules);Automation.refresh();ui{Hub.unobserve(observer);act.finish()}}
        File(folder,"report.txt").writeText(report.joinToString("\n")+"\nActual Android/TLS/Windows logic; fake volume and no-op QA input. No real programs or physical audio tested.")
        runner.finish(if(report.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",report.joinToString("\n"))})
    }
}
