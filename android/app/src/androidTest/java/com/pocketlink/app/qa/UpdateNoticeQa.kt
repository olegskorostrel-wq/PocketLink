package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File

object UpdateNoticeQa {
    fun run(runner:Instrumentation,options:Bundle){
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic")){"Emulator only"}
        val ctx=runner.targetContext;Hub.init(ctx)
        val prefs=ctx.getSharedPreferences("updates",Context.MODE_PRIVATE);val saved=prefs.all.toMap()
        val oldAuto=Prefs.autoConnect;val oldTheme=Prefs.themeMode;Prefs.autoConnect=false;Prefs.themeMode=if(options.getString("theme")=="dark")"dark"else"light"
        fun seed(tag:String){prefs.edit().putString("latest",JSONObject().put("tag",tag).put("url","https://github.com/olegskorostrel-wq/PocketLink/releases/download/$tag/PocketLink.apk").put("size",10000000).put("digest","").toString()).putLong("checked",System.currentTimeMillis()).commit()}
        prefs.edit().remove("snooze_tag").remove("snooze_until").putBoolean("prompts",true).commit();seed("v99.0.0")
        val dir=File(ctx.getExternalFilesDir(null),"update-notice-qa-"+Prefs.themeMode).apply{mkdirs()};val report=mutableListOf<String>()
        fun ui(f:()->Unit){var error:Throwable?=null;runner.runOnMainSync{try{f()}catch(e:Throwable){error=e}};error?.let{throw it}}
        fun test(name:String,f:()->Unit){try{f();report+="PASS $name"}catch(e:Throwable){report+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})}
        fun views(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{views(v.getChildAt(it))}else emptyList())
        fun labels(v:View)=views(v).filterIsInstance<TextView>()
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(350);runner.uiAutomation.takeScreenshot()?.let{b->File(dir,name+".png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try{
            lateinit var banner:UpdateBanner
            ui{banner=views(act.window.decorView).filterIsInstance<UpdateBanner>().single();banner.refresh()}
            test("release banner is visible with all three choices and no automatic download"){
                val before=prefs.getLong("download",-1);ui{check(banner.isShown);check(labels(banner).map{it.text.toString()}.containsAll(listOf("Установить","Не сейчас","Больше не показывать")))}
                Thread.sleep(250);check(prefs.getLong("download",-1)==before)
                ui{for(name in listOf("Установить","Не сейчас")){
                    val button=labels(banner).first{it.text.toString()==name}
                    check(button.layout!=null&&button.layout.lineCount==1){"Action caption wrapped: $name"}
                }}
                shot("new-release")
            }
            test("Install dispatches only the displayed release after an explicit click"){
                var accepted:AppUpdates.Release?=null
                ui{val isolated=UpdateBanner(act){accepted=it};isolated.refresh();check(accepted==null);labels(isolated).first{it.text.toString()=="Установить"}.performClick();check(accepted?.tag=="v99.0.0")}
            }
            test("Not now snoozes this version for a day while a different version remains visible"){
                ui{labels(banner).first{it.text.toString()=="Не сейчас"}.performClick();check(!AppUpdates.shouldPrompt(ctx,AppUpdates.cachedRelease(ctx)!!))}
                check(AppUpdates.shouldPrompt(ctx,AppUpdates.cachedRelease(ctx)!!,System.currentTimeMillis()+25L*60*60*1000))
                seed("v100.0.0");ui{banner.refresh();check(banner.isShown)}
            }
            test("Hide is persistent and preferences can enable notices again"){
                ui{labels(banner).first{it.text.toString()=="Больше не показывать"}.performClick();check(!AppUpdates.promptsEnabled(ctx));banner.refresh();check(banner.visibility==View.GONE)}
                check(!AppUpdates.shouldPrompt(ctx,AppUpdates.cachedRelease(ctx)!!));ui{AppUpdates.promptsEnabled(ctx,true);banner.refresh();check(banner.isShown)}
            }
            test("immersive PC screen hides the banner without discarding the release"){
                ui{act.setScreenImmersive(true);check(banner.visibility==View.GONE);act.setScreenImmersive(false);check(banner.isShown)}
            }
        }finally{
            ui{act.finish();Prefs.autoConnect=oldAuto;Prefs.themeMode=oldTheme}
            val editor=prefs.edit().clear();saved.forEach{(key,value)->when(value){is String->editor.putString(key,value);is Long->editor.putLong(key,value);is Int->editor.putInt(key,value);is Boolean->editor.putBoolean(key,value);is Float->editor.putFloat(key,value)}};editor.commit()
        }
        File(dir,"report.txt").writeText(report.joinToString("\n"));runner.finish(if(report.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",report.joinToString("\n"))})
    }
}
