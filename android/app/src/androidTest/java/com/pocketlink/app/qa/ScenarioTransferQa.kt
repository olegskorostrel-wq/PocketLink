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

object ScenarioTransferQa {
    fun run(runner:Instrumentation,options:Bundle){
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic")){"Emulator only"}
        val ctx=runner.targetContext;Hub.init(ctx);val oldAuto=Prefs.autoConnect;val oldTheme=Prefs.themeMode;val original=Automation.rules().map{JSONObject(it.toString())}
        Prefs.autoConnect=false;Prefs.themeMode=options.getString("theme")?:"light"
        val folder=File(ctx.getExternalFilesDir(null),"scenario-transfer-qa-${Prefs.themeMode}").apply{mkdirs()};val report=mutableListOf<String>();val messages=LinkedBlockingQueue<JSONObject>()
        val observer=object:Hub.Observer{override fun onHub(ev:String,data:Any?){if(ev=="json"&&data is JSONObject)messages.offer(data)}}
        fun ui(f:()->Unit){var fail:Throwable?=null;runner.runOnMainSync{try{f()}catch(e:Throwable){fail=e}};fail?.let{throw it}}
        fun waitFor(f:()->Boolean){val until=System.currentTimeMillis()+20000;while(!f()){check(System.currentTimeMillis()<until){"Transfer QA timeout"};Thread.sleep(60)}}
        fun request(t:String,body:JSONObject=JSONObject()):JSONObject{
            val id=java.util.UUID.randomUUID().toString();messages.clear();ui{Hub.send(body.put("t",t).put("requestId",id))};val until=System.currentTimeMillis()+15000
            while(System.currentTimeMillis()<until){val msg=messages.poll(1,TimeUnit.SECONDS)?:continue;if(msg.optString("requestId")==id)return msg};error("No QA reply: $t")
        }
        fun labels(v:View):List<TextView> = (if(v is TextView&&v.isShown)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{labels(v.getChildAt(it))}else emptyList())
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(250);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,"$name.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        fun test(name:String,f:()->Unit){try{f();report+="PASS $name"}catch(e:Throwable){report+="FAIL $name: ${e.javaClass.simpleName}";File(folder,"failure-${report.size}.txt").writeText(e.stackTraceToString())};runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})}
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var fixture=false
        try{
            ui{Hub.observe(observer);Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else options.getString("pairing"))};waitFor{Hub.state==Hub.State.ONLINE}
            waitFor{Hub.supportsScenarioTransfer&&Hub.can("scenarioTransfer")};val pc=Prefs.pcByHost(Hub.pcHost)!!.fingerprint
            val local=JSONObject().put("id","qa_transfer_"+java.util.UUID.randomUUID().toString().replace("-","")).put("name","Проверка переноса · длинное русское название").put("enabled",false).put("cooldown",60)
                .put("when",JSONArray().put(JSONObject().put("type","manual"))).put("if",JSONObject().put("op","all").put("items",JSONArray()))
                .put("then",JSONArray().put(JSONObject().put("type","notify").put("text","Тестовое действие — не запускать"))).put("else",JSONArray())
            lateinit var document:JSONObject
            test("common scenario conversion preserves typed actions, forces disabled copies and binds the selected PC"){
                document=ScenarioTransferFormat.toWindows(local,pc);val restored=ScenarioTransferFormat.fromWindows(document.getJSONArray("rules").getJSONObject(0),pc)
                check(!restored.getBoolean("enabled")&&restored.getJSONArray("then").getJSONObject(0).getString("type")=="notify")
                val wrong=JSONObject(local.toString()).put("then",JSONArray().put(JSONObject().put("type","pc.action").put("pc","b".repeat(64)).put("id","approved")))
                check(runCatching{ScenarioTransferFormat.toWindows(wrong,pc)}.isFailure)
            }
            test("phone-only notification triggers and different variable scopes are rejected without changing sources"){
                val notification=JSONObject(local.toString()).put("when",JSONArray().put(JSONObject().put("type","notification")))
                check(runCatching{ScenarioTransferFormat.toWindows(notification,pc)}.isFailure)
                val variable=JSONObject(local.toString()).put("then",JSONArray().put(JSONObject().put("type","variable").put("key","value").put("value","x")))
                check(runCatching{ScenarioTransferFormat.toWindows(variable,pc)}.isFailure);check(!local.getBoolean("enabled"))
            }
            test("paired TLS exports only definitions and stores a duplicate-safe disabled proposal scoped to this phone"){
                val before=request("scenarios.transfer.get");check(before.getString("fingerprint")==pc)
                val offer=request("scenarios.transfer.offer",JSONObject().put("document",document));check(!offer.has("error"));val id=offer.getJSONObject("proposal").getString("id")
                val duplicate=request("scenarios.transfer.offer",JSONObject().put("document",document));check(duplicate.getJSONObject("proposal").getString("id")==id)
                val after=request("scenarios.transfer.get");check(before.getJSONObject("document").toString()==after.getJSONObject("document").toString())
            }
            test("actual phone transfer page renders pending owner review and PC definitions; no scenario runs"){
                fixture=true;request("qa.scenarios.fixture",JSONObject().put("document",document));ui{Automation.save(listOf(local))}
                lateinit var page:ScenarioTransferPage;ui{page=ScenarioTransferPage(act);act.openUtility(page)}
                waitFor{var ready=false;ui{ready=labels(page.root).any{it.text.toString()=="Список обновлён"}};ready};shot("transfer-overview")
                ui{(page.root as ScrollView).fullScroll(View.FOCUS_DOWN)};shot("transfer-pc-and-status")
                check(labels(page.root).any{it.text.toString().contains("Ожидает просмотра")})
            }
            test("actual import confirmation saves a disabled phone copy while keeping the source rule"){
                ui{
                    val text=labels(act.window.decorView).first{it.text.toString()=="Создать выключенную копию на телефоне"}
                    var parent=text.parent;while(parent !is ScrollView&&parent is View)parent=parent.parent
                    val scroll=parent as ScrollView;val location=IntArray(2);text.getLocationOnScreen(location);scroll.scrollBy(0,location[1]-act.resources.displayMetrics.heightPixels/2)
                };runner.waitForIdleSync()
                val root=runner.uiAutomation.rootInActiveWindow
                val label=root.findAccessibilityNodeInfosByText("Создать выключенную копию на телефоне").first()
                var button=label;while(!button.isClickable&&button.parent!=null)button=button.parent
                check(button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));runner.waitForIdleSync();shot("transfer-import-confirmation")
                val positive=runner.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("Импортировать").first{it.text?.toString()=="Импортировать"}
                check(positive.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));waitFor{Automation.rules().size==2};check(Automation.rules().none{it.optBoolean("enabled")});shot("transfer-imported")
            }
        }catch(e:Throwable){report+="FAIL setup: ${e.javaClass.simpleName}";File(folder,"setup-error.txt").writeText(e.stackTraceToString())}
        finally{
            if(fixture&&Hub.state==Hub.State.ONLINE)runCatching{request("qa.scenarios.fixture",JSONObject().put("restore",true))}
            if(Hub.state==Hub.State.ONLINE)runCatching{request("qa.scenarios.cleanup")}
            ui{Automation.save(original);Hub.unobserve(observer);Hub.disconnect();Prefs.autoConnect=oldAuto;Prefs.themeMode=oldTheme;act.finish()}
            File(folder,"report.txt").writeText(report.joinToString("\n"));runner.finish(if(report.size==5&&report.none{it.startsWith("FAIL")})Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply{putString("stream",report.joinToString("\n"))})
        }
    }
}
