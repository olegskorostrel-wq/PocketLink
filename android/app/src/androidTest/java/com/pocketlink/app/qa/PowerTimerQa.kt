package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Refuses to schedule anything until the isolated host proves its OS adapter is the QA fake. */
object PowerTimerQa {
    fun run(runner:Instrumentation,options:Bundle){
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic")){"Emulator only"}
        val ctx=runner.targetContext;Hub.init(ctx);val oldAuto=Prefs.autoConnect;val oldTheme=Prefs.themeMode;Prefs.autoConnect=false;Prefs.themeMode=options.getString("theme")?:"light"
        val folder=File(ctx.getExternalFilesDir(null),"power-timer-qa-${Prefs.themeMode}").apply{mkdirs()};val report=mutableListOf<String>();val messages=LinkedBlockingQueue<JSONObject>()
        val observer=object:Hub.Observer{override fun onHub(ev:String,data:Any?){if(ev=="json"&&data is JSONObject)messages.offer(data)}}
        fun ui(f:()->Unit){var fail:Throwable?=null;runner.runOnMainSync{try{f()}catch(e:Throwable){fail=e}};fail?.let{throw it}}
        fun waitFor(f:()->Boolean){val until=System.currentTimeMillis()+20000;while(!f()){check(System.currentTimeMillis()<until){"Power QA timeout"};Thread.sleep(60)}}
        fun rpc(body:JSONObject,t:String="power.timer"):JSONObject{
            val id=body.optString("requestId").ifEmpty{java.util.UUID.randomUUID().toString()};messages.clear();ui{Hub.send(JSONObject(body.toString()).put("t",t).put("requestId",id))}
            val until=System.currentTimeMillis()+15000;while(System.currentTimeMillis()<until){val value=messages.poll(1,TimeUnit.SECONDS)?:continue;if(value.optString("requestId")==id)return value};error("No isolated QA reply")
        }
        fun get()=rpc(JSONObject().put("action","get"))
        fun mutation(action:String,expected:String)=JSONObject().put("action",action).put("expectedId",expected).put("requestId",java.util.UUID.randomUUID().toString()).put("timestamp",get().getLong("now"))
        fun labels(v:View):List<TextView> = (if(v is TextView&&v.isShown)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{labels(v.getChildAt(it))}else emptyList())
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(250);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,"$name.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        fun test(name:String,f:()->Unit){try{f();report+="PASS $name"}catch(e:Throwable){report+="FAIL $name: ${e.javaClass.simpleName}";File(folder,"failure-${report.size}.txt").writeText(e.stackTraceToString())};runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})}
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var fake=false
        try{
            ui{Hub.observe(observer);Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else options.getString("pairing"))};waitFor{Hub.state==Hub.State.ONLINE&&Hub.supportsPowerTimer}
            fake=rpc(JSONObject(),"qa.power.timer.backend").optBoolean("fake");check(fake){"Real power adapter is forbidden in QA"}
            test("isolated fake OS proof and typed duration command over real TLS; no Windows task created"){
                val before=get();val set=mutation("set",before.optString("id")).put("mode","minutes").put("minutes",30);val state=rpc(set)
                check(state.optBoolean("active")&&state.optLong("remaining") in 1790..1800)
                check(rpc(set).optBoolean("duplicate"));rpc(mutation("cancel",state.getString("id")))
                check(!rpc(set).optBoolean("active"))
            }
            test("wrong timer ID and stale timestamps cannot cancel or replace the current fake task"){
                val state=rpc(mutation("set",get().optString("id")).put("mode","minutes").put("minutes",60))
                val wrong=rpc(mutation("cancel",java.util.UUID.randomUUID().toString()));check(wrong.has("error")&&wrong.optBoolean("active"))
                val expired=mutation("set",state.getString("id")).put("mode","minutes").put("minutes",5).put("timestamp",state.getLong("now")-60000)
                check(rpc(expired).has("error"));rpc(mutation("cancel",state.getString("id")))
            }
            test("actual preset confirmation, countdown and cancel buttons operate through the isolated host"){
                lateinit var page:PowerTimerPage;ui{page=PowerTimerPage(act);act.openUtility(page)}
                waitFor{var ready=false;ui{ready=labels(page.root).any{it.text.toString()=="Таймер выключен"}};ready};shot("timer-empty")
                ui{labels(page.root).first{it.text.toString()=="Через 15 мин"}.performClick()};runner.waitForIdleSync();shot("timer-confirmation")
                val button=runner.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("Установить").first{it.text?.toString()=="Установить"};check(button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                waitFor{var active=false;ui{active=labels(page.root).any{it.text.toString().startsWith("00:14:")||it.text.toString()=="00:15:00"}};active};shot("timer-active")
                ui{labels(page.root).first{it.text.toString()=="Отменить таймер"}.performClick()};waitFor{!get().optBoolean("active")};shot("timer-cancelled")
            }
            test("phone PC-clock request is bounded to the next day and the time-picker opens without a power action"){
                val state=get();val local=java.time.Instant.ofEpochMilli(state.getLong("now")).atOffset(java.time.ZoneOffset.ofTotalSeconds(state.optInt("offsetMinutes")*60)).plusHours(1)
                val clock=rpc(mutation("set",state.optString("id")).put("mode","clock").put("at","%02d:%02d".format(local.hour,local.minute)))
                check(clock.optBoolean("active")&&clock.getLong("deadline")>state.getLong("now")&&clock.getLong("deadline")<=state.getLong("now")+25*3600000L)
                rpc(mutation("cancel",clock.getString("id")))
                ui{labels(act.window.decorView).first{it.text.toString()=="В определённое время ПК"}.performClick()};runner.waitForIdleSync();shot("timer-clock-picker")
                runner.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }

            test("event selection confirmation, waiting, natural video completion and grace cancellation through Android UI and TLS"){
                val playback=java.util.UUID.randomUUID().toString()
                fun fixture(ended:Boolean){val state=JSONObject().put("videoId","abcdefghijk").put("playbackId",playback).put("title","Тестовое видео — завершение").put("duration",120.0).put("position",if(ended)120.0 else 30.0).put("ended",ended).put("adPlaying",false)
                    if(ended)state.put("finished",JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("playbackId",playback).put("videoId","abcdefghijk").put("duration",120.0).put("position",120.0))
                    rpc(JSONObject().put("state",state),"qa.youtube.fixture")
                }
                fixture(false)
                lateinit var page:PowerTimerPage;ui{page=PowerTimerPage(act);act.openUtility(page)}
                waitFor{var ready=false;ui{ready=labels(page.root).any{it.text.toString()=="После текущего видео YouTube"&&it.isEnabled}};ready}
                ui{(page.root as ScrollView).fullScroll(View.FOCUS_DOWN)};Thread.sleep(150);shot("event-options")
                ui{labels(page.root).first{it.text.toString()=="После текущего видео YouTube"}.performClick()}
                runner.waitForIdleSync()
                fun click(text:String){val nodes=runner.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText(text);check(nodes.first{it.text?.toString()==text}.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));runner.waitForIdleSync()}
                click("1 мин");shot("event-confirmation");click("Включить")
                waitFor{get().optString("phase")=="waiting"};ui{(page.root as ScrollView).fullScroll(View.FOCUS_UP)};shot("event-waiting")
                fixture(true);waitFor{val state=get();state.optString("phase")=="active"&&state.optLong("remaining") in 1..60}
                waitFor{var updated=false;ui{updated=labels(page.root).any{it.text.toString().startsWith("00:00:")||it.text.toString()=="00:01:00"}};updated};shot("event-countdown")
                ui{labels(page.root).first{it.text.toString()=="Отменить таймер"}.performClick()};waitFor{!get().optBoolean("active")}
            }
        }catch(e:Throwable){report+="FAIL setup: ${e.javaClass.simpleName}";File(folder,"setup-error.txt").writeText(e.stackTraceToString())}
        finally{
            if(fake&&Hub.state==Hub.State.ONLINE)runCatching{val state=get();if(state.optString("id").isNotEmpty())rpc(mutation("cancel",state.getString("id")))}
            ui{Hub.unobserve(observer);Hub.disconnect();Prefs.autoConnect=oldAuto;Prefs.themeMode=oldTheme;act.finish()}
            File(folder,"report.txt").writeText(report.joinToString("\n"));runner.finish(if(report.size==5&&report.none{it.startsWith("FAIL")})Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply{putString("stream",report.joinToString("\n"))})
        }
    }
}
