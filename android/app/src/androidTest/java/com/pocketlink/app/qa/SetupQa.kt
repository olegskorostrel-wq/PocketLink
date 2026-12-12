package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.*
import java.io.File

object SetupQa {
    fun run(runner:Instrumentation,options:Bundle){
        val ctx=runner.targetContext;Hub.init(ctx);val folder=File(ctx.getExternalFilesDir(null),"setup-qa").apply{mkdirs()};val reports=mutableListOf<String>()
        val names=listOf("modules","setup-v1","scenarios-v1");val backup=names.associateWith{ctx.getSharedPreferences(it,Context.MODE_PRIVATE).all.toMap()}
        fun ui(action:()->Unit)=runner.runOnMainSync(action)
        fun test(name:String,action:()->Unit){try{action();reports+="PASS $name"}catch(e:Throwable){reports+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",reports.last()+"\n")})}
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(150);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,name+".png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        fun texts(v:View):List<TextView> = (if(v is TextView)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{texts(v.getChildAt(it))}else emptyList())
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        options.getString("configure")?.let{profile->
            ui{Hub.disconnect();Prefs.autoConnect=false;SetupState.apply(ctx,if(profile=="full")Modules.all.filter{!it.core}.map{it.id}.toSet()else emptySet());SetupState.finish(ctx);act.finish()}
            runner.waitForIdleSync();runner.finish(Activity.RESULT_OK,Bundle().apply{putString("stream","Configured dedicated emulator profile: $profile; no active rules or hardware sessions")});return
        }
        fun click(prefix:String){ui{val label=texts(act.window.decorView).first{it.text.toString().startsWith(prefix)};var target:View=label;while(!target.isClickable&&target.parent is View)target=target.parent as View;check(target.performClick())};runner.waitForIdleSync()}
        val pcBefore=Prefs.pcs().map{listOf(it.name,it.key,it.fingerprint)}
        try{
            test("Russian wizard welcome, preset, custom choice and connection steps"){
                SetupState.step(ctx,0);ui{act.openUtility(SetupPage(act))};shot("01-welcome");click("Настроить под себя");shot("02-presets");click("Минимальный");click("Продолжить");shot("03-module-choice");click("Сохранить выбор");shot("04-connect")
                check(Modules.all.filter{!it.core}.none{Modules.enabled(ctx,it.id)});check(Modules.all.filter{it.core}.all{Modules.enabled(ctx,it.id)})
            }
            test("minimal profile removes optional destinations, permissions and scenarios navigation"){
                ui{act.openUtility(ControlPage(act))};shot("minimal-control");check(Destinations.available(act).none{it.module in setOf("youtube","camera","microphone","automation","apps")})
                ui{act.openUtility(DevicePage(act,"Разрешения Android"))};val labels=texts(act.window.decorView).map{it.text.toString()};check("SMS и контакты" !in labels&&"Доступ к уведомлениям" !in labels);shot("minimal-permissions")
                check(!Automation.active());check(!Features.permsJson().optBoolean("sms"))
            }
            test("all implemented modules can be enabled and disabled; base cannot be disabled"){
                for(spec in Modules.all.filter{!it.core}){ui{Modules.setEnabled(ctx,spec.id,true)};check(Modules.enabled(ctx,spec.id));ui{Modules.setEnabled(ctx,spec.id,false)};check(!Modules.enabled(ctx,spec.id))}
                check(runCatching{Modules.setEnabled(ctx,"remote",false)}.isFailure)
                ui{SetupState.apply(ctx,Modules.all.filter{!it.core}.map{it.id}.toSet());act.openUtility(ModuleHubPage(act))};shot("full-modules")
            }
            test("disabling a dependency pauses its scenario without deleting or resuming it"){
                val rule=JSONObject().put("id","qa-dependent").put("name","Зависимый сценарий").put("enabled",true).put("cooldown",60).put("when",JSONArray().put(JSONObject().put("type","manual")))
                    .put("then",JSONArray().put(JSONObject().put("type","module").put("id","camera").put("enabled",true))).put("else",JSONArray())
                Automation.save(listOf(rule));ui{Modules.setEnabled(ctx,"camera",false)};check(Automation.rules().single().optString("pausedBy")=="camera");check(!Automation.rules().single().optBoolean("enabled"));ui{Modules.setEnabled(ctx,"camera",true)};check(!Automation.rules().single().optBoolean("enabled"));Automation.save(emptyList())
            }
            test("custom profile and wizard skip preserve keys and pairing"){
                ui{SetupState.apply(ctx,setOf("youtube"));SetupState.finish(ctx);act.openUtility(HomePage(act))};check(SetupState.complete(ctx));check(Modules.enabled(ctx,"youtube")&&!Modules.enabled(ctx,"camera"));check(pcBefore==Prefs.pcs().map{listOf(it.name,it.key,it.fingerprint)});shot("custom-home")
            }
            val profile=options.getString("profile")
            if(profile!=null){ui{SetupState.apply(ctx,if(profile=="full")Modules.all.filter{!it.core}.map{it.id}.toSet()else emptySet());SetupState.finish(ctx)};reports+="PROFILE left as $profile for external measurement"}
        }finally{
            if(options.getString("profile")==null){for((name,values)in backup){val edit=ctx.getSharedPreferences(name,Context.MODE_PRIVATE).edit().clear();values.forEach{(k,v)->when(v){is String->edit.putString(k,v);is Boolean->edit.putBoolean(k,v);is Long->edit.putLong(k,v);is Int->edit.putInt(k,v);is Set<*>->edit.putStringSet(k,v.filterIsInstance<String>().toSet())}};edit.commit()};Automation.refresh()}
            ui{act.finish()}
        }
        File(folder,"report.txt").writeText(reports.joinToString("\n"));runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",reports.joinToString("\n"))})
    }
}
