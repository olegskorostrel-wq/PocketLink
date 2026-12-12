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

/** Real TLS to the isolated QA server; browser states are explicit fixtures, not a live tab. */
object YouTubeQueueQa {
    fun run(runner:Instrumentation,options:Bundle){
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic")){"Emulator only"}
        val ctx=runner.targetContext;Hub.init(ctx);val oldAuto=Prefs.autoConnect;val oldTheme=Prefs.themeMode
        Prefs.autoConnect=false;options.getString("theme")?.let{Prefs.themeMode=it}
        val folder=File(ctx.getExternalFilesDir(null),"youtube-queue-qa"+(if(Prefs.themeMode=="dark")"-dark"else"")).apply{mkdirs()}
        val messages=LinkedBlockingQueue<JSONObject>();val report=mutableListOf<String>()
        val observer=object:Hub.Observer{override fun onHub(ev:String,data:Any?){if(ev=="json"&&data is JSONObject)messages.offer(data)}}
        fun ui(f:()->Unit){var fail:Throwable?=null;runner.runOnMainSync{try{f()}catch(e:Throwable){fail=e}};fail?.let{throw it}}
        fun waitFor(condition:()->Boolean){val until=System.currentTimeMillis()+20000;while(!condition()){check(System.currentTimeMillis()<until){"Timeout: ${Hub.lastError}"};Thread.sleep(60)}}
        fun request(message:JSONObject,predicate:(JSONObject)->Boolean):JSONObject{
            val id=java.util.UUID.randomUUID().toString();message.put("requestId",id)
            messages.clear();ui{Hub.send(message)};val end=System.currentTimeMillis()+15000
            while(System.currentTimeMillis()<end){val msg=messages.poll(1,TimeUnit.SECONDS)?:continue;if(msg.optString("requestId")==id&&predicate(msg))return msg};error("No response: ${message.optString("t")}")
        }
        fun state():JSONObject=request(JSONObject().put("t","youtube.get")){it.optString("t")=="youtube.state"&&it.has("queue")}
        fun queue(action:String,extra:JSONObject=JSONObject()):JSONObject=request(extra.put("t","youtube.cmd").put("action","queue.$action")){it.optString("t")=="youtube.state"&&it.has("queue")}
        fun fixture(id:String,ended:Boolean=false):JSONObject {
            val result=JSONObject().put("id","abcdefghijk").put("title","Длинное русское название ролика для проверки очереди и переноса подписей без обрезания").put("channel","Тестовый канал")
            val state=JSONObject().put("videoId",id).put("title","Видео QA").put("duration",120).put("position",if(ended)120 else 10).put("ended",ended).put("adPlaying",false).put("results",JSONArray().put(result))
            return request(JSONObject().put("t","qa.youtube.fixture").put("state",state)){it.optString("t")=="youtube.state"&&it.has("queue")}
        }
        fun poll():JSONObject=request(JSONObject().put("t","qa.youtube.poll")){it.optString("t")=="qa.youtube.poll"}
        fun labels(v:View):List<TextView> = (if(v is TextView&&v.isShown)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{labels(v.getChildAt(it))}else emptyList())
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(300);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,"$name.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        fun test(name:String,block:()->Unit){try{block();report+="PASS $name"}catch(e:Throwable){report+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})}
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var owned=false
        try{
            ui{Hub.observe(observer);Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else options.getString("pairing"))};waitFor{Hub.state==Hub.State.ONLINE}
            check(state().getJSONObject("queue").getJSONArray("items").length()==0){"QA queue must be empty; do not clear someone else's list"};owned=true
            test("offline extension queue add and Unicode title over real TLS"){
                val s=queue("add",JSONObject().put("id","abcdefghijk").put("title","Первый ролик · фото и видео"));check(s.getJSONObject("queue").getJSONArray("items").getJSONObject(0).getString("title")=="Первый ролик · фото и видео")
            }
            test("reorder and remove by stable key over TLS"){
                var s=queue("add",JSONObject().put("id","12345678901").put("title","Второй ролик"));val key=s.getJSONObject("queue").getJSONArray("items").getJSONObject(1).getString("key")
                s=queue("move",JSONObject().put("key",key).put("direction",-1));check(s.getJSONObject("queue").getJSONArray("items").getJSONObject(0).getString("id")=="12345678901")
                s=queue("remove",JSONObject().put("key",key));check(s.getJSONObject("queue").getJSONArray("items").length()==1)
            }
            test("autoplay capability, start, completion and stale-ended guard with explicit browser fixture"){
                fixture("abcdefghijk");queue("add",JSONObject().put("id","12345678901").put("title","Следом"));queue("auto",JSONObject().put("enabled",true));queue("start")
                check(poll().getJSONArray("commands").getJSONObject(0).getString("id")=="abcdefghijk"){"First typed play"}
                fixture("abcdefghijk");val s=fixture("abcdefghijk",true);check(s.getJSONObject("queue").getJSONArray("items").length()==1){"Completed video removed once"}
                check(poll().getJSONArray("commands").getJSONObject(0).getString("id")=="12345678901"){"Next typed play"}
                fixture("abcdefghijk",true);check(poll().getJSONArray("commands").length()==0){"Stale ended state ignored"}
                queue("stop");queue("clear")
            }
            test("actual Android queue controls and long Russian search title render"){
                queue("clear");fixture("abcdefghijk")
                lateinit var page:YouTubePage
                ui{page=YouTubePage(act);act.openUtility(page)};runner.waitForIdleSync();Thread.sleep(300)
                val snapshot=state();ui{page.onHub("json",snapshot)}
                ui{labels(page.root).first{it.text.toString()=="В очередь"}.performClick()}
                waitFor{messages.any{it.optJSONObject("queue")?.optJSONArray("items")?.length()==1}}
                val updated=state();ui{page.onHub("json",updated)}
                check(updated.getJSONObject("queue").getJSONArray("items").length()==1)
                ui{val header=labels(page.root).first{it.text.toString()=="Очередь YouTube"};(page.root as ScrollView).scrollTo(0,(header.parent as View).top)};shot("queue-panel")
                ui{(page.root as ScrollView).fullScroll(View.FOCUS_DOWN)};shot("queue-and-results")
                ui{(page.root as ScrollView).smoothScrollTo(0,0)};shot("player-and-search")
                check(labels(page.root).any{it.text.toString()=="Очередь YouTube"})
                ui{for(name in listOf("Субтитры","Театр","Далее")){val label=labels(page.root).first{it.text.toString()==name};check(label.layout!=null&&label.layout.lineCount==1){"Button wraps: $name"}}}
            }
            test("player Next button follows own queue with autoplay disabled over TLS"){
                queue("clear");fixture("abcdefghijk");queue("add",JSONObject().put("id","abcdefghijk").put("title","Первый"));queue("add",JSONObject().put("id","12345678901").put("title","Второй"));queue("auto",JSONObject().put("enabled",false));queue("start");poll()
                lateinit var page:YouTubePage
                val snapshot=state();ui{page=YouTubePage(act);act.openUtility(page);page.onHub("json",snapshot)}
                ui{labels(page.root).first{it.text.toString()=="Далее"}.performClick()}
                waitFor{messages.any{it.optJSONObject("queue")?.optJSONArray("items")?.length()==1}}
                check(poll().getJSONArray("commands").getJSONObject(0).getString("id")=="12345678901"){"Own queue, not browser recommendations"}
                queue("clear")
            }
            test("legacy PC hides unsupported queue without breaking player"){
                lateinit var page:YouTubePage
                ui{page=YouTubePage(act);act.openUtility(page);page.onHub("json",JSONObject().put("t","youtube.state").put("connected",true).put("title","Прежний ПК").put("results",JSONArray()))}
                check(labels(page.root).none{it.text.toString()=="Очередь YouTube"});shot("legacy-pc-player")
                check(labels(page.root).first{it.text.toString()=="Качество видео"}.isEnabled.not())
            }
            test("actual quality dialog and explicit like/unlike buttons send current-video typed commands over TLS"){
                val fixtureState=JSONObject().put("videoId","abcdefghijk").put("title","Качество и оценки · тестовые данные").put("duration",120).put("position",10)
                    .put("qualitySupported",true).put("likeSupported",true).put("liked",false).put("qualityRevision",1).put("renderedHeight",720)
                    .put("qualities",JSONArray().put(JSONObject().put("value","1080p60").put("label","1080p60")).put(JSONObject().put("value","auto").put("label","Авто")))
                fun applyFixture():JSONObject=request(JSONObject().put("t","qa.youtube.fixture").put("state",fixtureState)){it.optString("t")=="youtube.state"}
                applyFixture();poll();lateinit var page:YouTubePage
                val snapshot=state();ui{page=YouTubePage(act);act.openUtility(page);page.onHub("json",snapshot)}
                ui{labels(page.root).first{it.text.toString()=="Качество видео"}.performClick()}
                Thread.sleep(150);val query=poll().getJSONArray("commands").getJSONObject(0);check(query.getString("action")=="quality.get")
                fixtureState.put("qualityRevision",2).put("qualityToken",query.getString("queryToken"));val choices=applyFixture();ui{page.onHub("json",choices)};runner.waitForIdleSync();shot("quality-menu")
                val node=runner.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("1080p60").first{it.text?.toString()=="1080p60"}
                check(node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));Thread.sleep(150)
                var command=poll().getJSONArray("commands").getJSONObject(0);check(command.getString("action")=="quality.set"&&command.getString("value")=="1080p60"&&command.getString("videoId")=="abcdefghijk")
                ui{labels(page.root).first{it.text.toString()=="Поставить лайк"}.performClick()};Thread.sleep(150)
                command=poll().getJSONArray("commands").getJSONObject(0);check(command.getString("action")=="like.set"&&command.getBoolean("enabled"))
                fixtureState.put("liked",true);val liked=applyFixture();ui{page.onHub("json",liked);(page.root as ScrollView).scrollTo(0,0)};shot("quality-player")
                ui{labels(page.root).first{it.text.toString()=="Убрать лайк"}.performClick()};Thread.sleep(150)
                command=poll().getJSONArray("commands").getJSONObject(0);check(command.getString("action")=="like.set"&&!command.getBoolean("enabled"))
            }
        }catch(e:Throwable){report+="FAIL setup or cleanup: ${e.javaClass.simpleName}: ${e.message}";File(folder,"error.txt").writeText(e.stackTraceToString())}finally{
            if(owned&&Hub.state==Hub.State.ONLINE)runCatching{queue("clear")}
            ui{Hub.unobserve(observer);Hub.disconnect();Prefs.autoConnect=oldAuto;Prefs.themeMode=oldTheme;act.finish()}
            File(folder,"report.txt").writeText(report.joinToString("\n"))
            runner.finish(if(report.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",report.joinToString("\n"))})
        }
    }
}
