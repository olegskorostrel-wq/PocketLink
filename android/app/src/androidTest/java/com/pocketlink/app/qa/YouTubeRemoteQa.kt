package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.pocketlink.app.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Only for the isolated loopback QA host. The video clock is a browser fixture.
 * The optional CDN check uses one public YouTube sample, never the user's history.
 */
object YouTubeRemoteQa {
    fun run(runner: Instrumentation, options: Bundle) {
        val ctx = runner.targetContext
        check(ctx.packageName.endsWith(".reconnectqa") && android.os.Build.MODEL.contains("sdk",true))
        Hub.init(ctx)
        val oldAuto = Prefs.autoConnect
        val oldTheme = Prefs.themeMode
        Prefs.autoConnect = false
        options.getString("theme")?.let { Prefs.themeMode = it }
        val runName = options.getString("run")?.takeIf { it.matches(Regex("[A-Za-z0-9-]{1,60}")) } ?: "run"
        val folder = File(ctx.getExternalFilesDir(null),"youtube-remote-qa/$runName").apply { mkdirs() }
        val messages = LinkedBlockingQueue<JSONObject>()
        val report = mutableListOf<String>()
        val receivedCovers=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val observer = object: Hub.Observer {
            override fun onHub(ev:String,data:Any?) {
                if(ev=="json" && data is JSONObject) {
                    if(data.optString("t")=="youtube.thumb") receivedCovers.add(data.optString("id"))
                    messages.offer(data)
                }
            }
        }
        fun ui(f:()->Unit) {
            var fail:Throwable?=null
            runner.runOnMainSync { try{f()}catch(e:Throwable){fail=e} }
            fail?.let{throw it}
        }
        fun waitFor(ms:Long=8000, condition:()->Boolean) {
            val end = SystemClock.elapsedRealtime()+ms
            while(true){
                var done=false
                ui { done=condition() }
                if(done)return
                check(SystemClock.elapsedRealtime()<end){"Timeout waiting for UI or TLS"}
                Thread.sleep(50)
            }
        }
        fun request(t:String, data:JSONObject=JSONObject()):JSONObject {
            val id=java.util.UUID.randomUUID().toString()
            ui{Hub.send(data.put("t",t).put("requestId",id))}
            val end=SystemClock.elapsedRealtime()+6000
            while(SystemClock.elapsedRealtime()<end) {
                val m=messages.poll(200,TimeUnit.MILLISECONDS)?:continue
                if(m.optString("requestId")==id)return m
            }
            error("No reply to "+t)
        }
        fun poll():List<JSONObject>{
            val commands=request("qa.youtube.poll").getJSONArray("commands")
            return (0 until commands.length()).map{commands.getJSONObject(it)}
        }
        fun test(name:String,block:()->Unit){
            try{block();report+="PASS "+name}catch(e:Throwable){
                report+="FAIL "+name+" "+e.message
                File(folder,"failure-"+report.size+".txt").writeText(e.stackTraceToString())
            }
        }
        fun shot(name:String) {
            runner.waitForIdleSync()
            Thread.sleep(240)
            val image=checkNotNull(runner.uiAutomation.takeScreenshot())
            File(folder,"$name.png").outputStream().use{image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
            image.recycle()
        }
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var page:YouTubePage
        fun all(v:View):List<View> = listOf(v) + if(v is ViewGroup)(0 until v.childCount).flatMap{all(v.getChildAt(it))}else emptyList()
        fun views()=all(page.root).filter{it.isShown}
        fun label(text:String)=views().filterIsInstance<TextView>().first{it.text.toString()==text}
        fun slider(text:String)=views().filterIsInstance<SeekBar>().first{it.contentDescription==text}
        fun loaded()=views().filterIsInstance<ImageView>().count{it.drawable is BitmapDrawable && it.contentDescription?.startsWith("Обложка")==true}
        fun visibleCovers()=views().filterIsInstance<ImageView>().filter{ view ->
            view.contentDescription in listOf("Обложка видео","Загрузка обложки","Загрузить обложку ещё раз") &&
                view.getGlobalVisibleRect(android.graphics.Rect())
        }
        fun tap(view:View) {
            val rect=android.graphics.Rect()
            ui{check(view.getGlobalVisibleRect(rect)){"Target is outside the visible area"}}
            val time=SystemClock.uptimeMillis()
            for(action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)){
                val event=android.view.MotionEvent.obtain(time,SystemClock.uptimeMillis(),action,rect.exactCenterX(),rect.exactCenterY(),0)
                event.source=android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { runner.sendPointerSync(event) } finally { event.recycle() }
            }
        }
        fun state(value:JSONObject) = request("qa.youtube.fixture",JSONObject().put("state",value))
        val id="M7lc1UVf-VE"
        val title="YouTube Developers • Демонстрация плеера"
        val item=JSONObject().put("id",id).put("title",title).put("channel","YouTube Developers")
        val current=JSONObject().put("videoId",id).put("title",title).put("channel","YouTube Developers")
            .put("duration",180).put("position",40).put("paused",true).put("volume",58).put("muted",false)
            .put("ended",false).put("live",false).put("adPlaying",false).put("rate",1.0).put("renderedHeight",1080)
            .put("playerReady",true).put("qualitySupported",true).put("likeSupported",true).put("liked",false)
            .put("playbackId","d031a000-1111-4111-8111-888888888888").put("results",JSONArray().put(item))
        var own=false
        try{
            ui{Hub.observe(observer);Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else options.getString("pairing"))}
            waitFor(16000){Hub.state==Hub.State.ONLINE}
            check(request("youtube.get").getJSONObject("queue").getJSONArray("items").length()==0)
            if (options.getString("youtubeLive") == "true") {
                // In this mode there is no fixture and no command polling here.
                // The only permitted target is a clean browser on the public sample.
                var snapshot = request("youtube.get")
                val readyUntil = SystemClock.elapsedRealtime()+16000
                while (SystemClock.elapsedRealtime() < readyUntil &&
                    (!snapshot.optBoolean("connected") || snapshot.optString("videoId")!=id || snapshot.optDouble("duration",0.0)<=0)){
                    Thread.sleep(400)
                    snapshot=request("youtube.get")
                }
                check(snapshot.optBoolean("connected") && snapshot.optString("videoId")==id){"No sample video from isolated browser"}
                report+="METRIC browser reported live="+snapshot.optBoolean("live")+" duration="+snapshot.optDouble("duration")+
                    " ad="+snapshot.optBoolean("adPlaying")+" ready="+snapshot.optBoolean("playerReady",true)
                ui{ page=YouTubePage(act);act.openUtility(page) }
                waitFor{views().any{it.contentDescription=="Пауза" || it.contentDescription=="Воспроизвести"}}
                fun verifyTarget():JSONObject {
                    val current=request("youtube.get")
                    check(current.optBoolean("connected") && current.optString("videoId")==id &&
                        !current.optBoolean("adPlaying")){"Paused live QA because the tab or sample changed"}
                    return current
                }
                fun confirm(name:String, action:()->Unit, done:(JSONObject)->Boolean) {
                    verifyTarget()
                    messages.clear()
                    val time=SystemClock.elapsedRealtime()
                    ui(action)
                    var reason=""
                    while(SystemClock.elapsedRealtime()-time<6400){
                        val msg=messages.poll(400,TimeUnit.MILLISECONDS)?:continue
                        if(msg.optString("t")!="youtube.state" || msg.has("requestId"))continue
                        check(msg.optString("videoId")==id)
                        if (msg.optString("error").isNotBlank()) reason=msg.optString("error").take(150)
                        if(done(msg)){
                            report+="METRIC "+name+" to independent browser state ms="+(SystemClock.elapsedRealtime()-time)
                            return
                        }
                    }
                    shot("unconfirmed-"+name.substringBefore("="))
                    error("Browser did not confirm "+name+" "+reason)
                }
                fun dialogChoice(name: String): android.view.accessibility.AccessibilityNodeInfo {
                    runner.waitForIdleSync()
                    val root=checkNotNull(runner.uiAutomation.rootInActiveWindow)
                    var node=root.findAccessibilityNodeInfosByText(name).firstOrNull{ it.text.toString()==name }
                    while(node!=null && !node.isClickable)node=node.parent
                    return checkNotNull(node){"Missing dialog option "+name}
                }
                if(runName.contains("cycle",true)){
                    test("three consecutive real Firefox navigation levels, same tab") {
                        confirm("volume",{
                            slider("Громкость YouTube").performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                                Bundle().apply{putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,27f)})
                        }){it.optInt("volume")==27}
                        var previous=verifyTarget()
                        val second = "jNQXAC9IVRw"
                        for ((index,target) in listOf(second,id,second).withIndex()){
                            val started=SystemClock.elapsedRealtime()
                            ui{
                                views().filterIsInstance<EditText>().first().setText("https://youtu.be/"+target)
                                label("Открыть").performClick()
                            }
                            var next=request("youtube.get")
                            fun ready()=next.optBoolean("connected") && next.optString("videoId")==target &&
                                next.optString("playbackId").let{it.isNotEmpty() && it!=previous.optString("playbackId")} &&
                                next.optBoolean("playerReady") && !next.optBoolean("adPlaying")
                            while(!ready() && SystemClock.elapsedRealtime()-started<18000){
                                Thread.sleep(400)
                                next=request("youtube.get")
                            }
                            check(ready()){"Test video unavailable on change "+index}
                            val initial=next.optInt("volume")
                            val elapsed=SystemClock.elapsedRealtime()-started
                            Thread.sleep(2450)
                            next=request("youtube.get")
                            check(ready())
                            report+="METRIC change "+(index+1)+" ms="+elapsed+" initial="+initial+" settled="+next.optInt("volume")
                            shot("change-"+(index+1))
                            check(initial<=27 && next.optInt("volume")<=27){"Unexpected gain on navigation"}
                            previous=next
                        }
                    }
                    return
                }
                test("real Firefox sample cover on Android"){
                    waitFor(11000){loaded()>=1}
                    shot("browser-player")
                }
                test("real Firefox VOD supports seeking"){
                    val initial=verifyTarget()
                    check(initial.optDouble("duration")>0 && (!initial.optBoolean("live") || !initial.has("playerReady"))){"A VOD was marked live"}
                    ui{check(label("+10 с").isEnabled){"The Android VOD timeline is unavailable"}}
                    val target=initial.optInt("position")+10
                    confirm("seek",{label("+10 с").performClick()}){it.optInt("position") in (target-1)..(target+4)}
                }
                test("real Firefox volume confirmed in the browser") {
                    confirm("volume",{
                        slider("Громкость YouTube").performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                            Bundle().apply{putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,27f)})
                    }){it.optInt("volume")==27}
                }
                test("real Firefox mute and unmute confirmed") {
                    val original=verifyTarget().optBoolean("muted")
                    for (muted in listOf(!original, original)){
                        confirm("mute="+muted,{views().first{it.contentDescription?.endsWith("звук YouTube")==true}.performClick()}){it.optBoolean("muted")==muted}
                    }
                }
                if(runName.startsWith("blocked")) {
                    test("fresh Firefox profile explains a blocked first play") {
                        check(verifyTarget().optBoolean("paused"))
                        confirm("autoplay refusal",{views().first{it.contentDescription=="Воспроизвести"}.performClick()}){
                            it.optBoolean("paused") && it.optString("error").contains("Play")
                        }
                        waitFor{views().filterIsInstance<TextView>().any{it.text.contains("Play")} &&
                            views().any{it.contentDescription=="Воспроизвести" && it.isEnabled}}
                        shot("blocked")
                    }
                    return
                }
                test("real Firefox player state changes after tap") {
                    val paused=verifyTarget().optBoolean("paused")
                    for (expected in listOf(!paused, paused)) {
                        confirm("pause="+expected,{views().first{it.contentDescription=="Пауза"||it.contentDescription=="Воспроизвести"}.performClick()}){it.optBoolean("paused")==expected}
                    }
                }
                test("real Firefox speed follows the Android dialog and returns to 1x"){
                    for((row,expected) in listOf("1,25×" to 1.25, "1×" to 1.0)){
                        ui{views().filterIsInstance<TextView>().first{it.text.startsWith("Скорость")}.performClick()}
                        if(expected>1) shot("browser-speed")
                        val itemNode=dialogChoice(row)
                        confirm("speed="+expected,{check(itemNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))}){
                            it.optDouble("rate")==expected
                        }
                    }
                }
                if(verifyTarget().has("canTheater")) {
                    test("real Firefox theater mode on and off"){
                        check(verifyTarget().optBoolean("canTheater"))
                        val initial=verifyTarget().optBoolean("theaterOn")
                        for(expected in listOf(!initial, initial)){
                            confirm("theater="+expected,{label("Театр").performClick()}){it.optBoolean("theaterOn")==expected}
                        }
                    }
                    test("real Firefox captions on and off"){
                        check(verifyTarget().optBoolean("canCaption"))
                        val initial=verifyTarget().optBoolean("captionsOn")
                        for(expected in listOf(!initial, initial)){
                            confirm("captions="+expected,{label("Субтитры").performClick()}){it.optBoolean("captionsOn")==expected}
                        }
                    }
                    test("real Firefox quality menu changes the actual video height"){
                        confirm("quality",{label("Качество видео").performClick()}){(it.optJSONArray("qualities")?.length()?:0)>0}
                        shot("browser-quality")
                        val labels=runner.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("Качество текущего видео")
                        check(labels.isNotEmpty())
                        val startHeight=verifyTarget().optInt("renderedHeight")
                        val expected = if(startHeight==360) 240 else 360
                        val itemNode=dialogChoice("${expected}p")
                        confirm("quality select="+expected,{check(itemNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))}){
                            it.optString("qualityRequested")=="${expected}p"
                        }
                        var measured=verifyTarget().optInt("renderedHeight")
                        val until=SystemClock.elapsedRealtime()+12000
                        while(measured!=expected && SystemClock.elapsedRealtime()<until){
                            Thread.sleep(450)
                            measured=verifyTarget().optInt("renderedHeight")
                        }
                        report+="METRIC videoHeight before="+startHeight+" requested="+expected+" measured="+measured
                        check(measured==expected){"The actual player resolution never changed to "+expected}
                        ui{label("Качество видео").requestRectangleOnScreen(android.graphics.Rect(0,0,100,300),true)}
                        shot("browser-quality-applied")
                    }
                }
                test("real Firefox search, visible results and image transfer") {
                    val modern = verifyTarget().has("playerReady")
                    val started = SystemClock.elapsedRealtime()
                    var pauseMs = -1L
                    var resultsMs = -1L
                    confirm("search",{
                        views().filterIsInstance<EditText>().first().setText("YouTube Developers")
                        label("Найти").performClick()
                        if(modern)views().first{it.contentDescription=="Пауза"}.performClick()
                    }){
                        if(modern && it.optBoolean("paused") && pauseMs<0) pauseMs = SystemClock.elapsedRealtime()-started
                        if((it.optJSONArray("results")?.length()?:0)>0 && resultsMs<0) resultsMs = SystemClock.elapsedRealtime()-started
                        (!modern || pauseMs>=0) && resultsMs>=0
                    }
                    if(modern) {
                        report+="METRIC pause during search ms="+pauseMs+" results ms="+resultsMs
                        check(pauseMs<=resultsMs){"Pause waited for search"}
                        confirm("resume after search",{views().first{it.contentDescription=="Воспроизвести"}.performClick()}){!it.optBoolean("paused")}
                    }
                    val rows = verifyTarget().getJSONArray("results").length()
                    report+="METRIC search results="+rows
                    fun verifyCovers(tag:String) {
                        Thread.sleep(450)
                        try {
                            waitFor(16500){
                                val visible=visibleCovers()
                                visible.isNotEmpty() && visible.all{it.drawable is BitmapDrawable}
                            }
                        } finally {
                            ui{
                                val visible=visibleCovers()
                                report+="METRIC "+tag+" thumbnails="+visible.count{it.drawable is BitmapDrawable}+"/"+visible.size
                            }
                            shot(tag)
                        }
                    }
                    verifyCovers("browser-results")
                    if(rows>6){
                        ui{(page.root as ScrollView).fullScroll(View.FOCUS_DOWN)}
                        verifyCovers("browser-results-bottom")
                    }
                    ui {
                        report+="METRIC unique cover replies="+receivedCovers.size+" visible or reused images="+loaded()
                        check(receivedCovers.size<=10 && loaded()<=12){"Too many invisible images were prefetched"}
                    }
                }
                if (runName.contains("auto",true)) {
                    test("restore automatic quality and confirm the checked row in YouTube, not just the requested value") {
                        fun checkMenu(auto:Boolean) {
                            val revision=verifyTarget().optInt("qualityRevision")
                            confirm("quality menu after "+(if(auto)"automatic" else "manual"),{label("Качество видео").performClick()}){
                                it.optInt("qualityRevision")>revision
                            }
                            val rows=verifyTarget().getJSONArray("qualities")
                            val selected=(0 until rows.length()).map{rows.getJSONObject(it)}
                                .single{it.optString("label").endsWith(" · выбрано")}.getString("value")
                            report+="METRIC checked YouTube quality="+selected
                            check((selected=="auto")==auto)
                            shot(if(auto)"browser-automatic" else "browser-manual")
                        }
                        checkMenu(false)
                        val auto=dialogChoice("Авто")
                        confirm("return to auto",{check(auto.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))}){
                            it.optString("qualityRequested")=="auto"
                        }
                        Thread.sleep(800)
                        checkMenu(true)
                        val cancel=dialogChoice("Отмена")
                        check(cancel.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                    }
                }
                if (runName.contains("input",true)) {
                    test("touch the actual timeline, then restart a standalone video") {
                        val video=verifyTarget()
                        check(!video.optBoolean("canPrevious") && video.optDouble("duration")>0)
                        lateinit var timeline:SeekBar
                        ui{(page.root as ScrollView).scrollTo(0,0);timeline=slider("Позиция видео")}
                        runner.waitForIdleSync()
                        val midpoint=video.optInt("duration")/2
                        tap(timeline)
                        val until=SystemClock.elapsedRealtime()+8000
                        var position=verifyTarget().optInt("position")
                        while (SystemClock.elapsedRealtime()<until && position !in (midpoint-3)..(midpoint+10)) {
                            Thread.sleep(250)
                            position=verifyTarget().optInt("position")
                        }
                        report+="METRIC timeline midpoint="+midpoint+" actual="+position
                        check(position in (midpoint-3)..(midpoint+10)){"Tap on timeline did not seek"}
                        shot("browser-midpoint")
                        confirm("restart",{label("С начала").performClick()}){it.optInt("position") in 0..4}
                    }
                    test("Firefox confirms fullscreen or Android displays the refusal and the theater alternative") {
                        check(verifyTarget().optBoolean("canFullscreen") && !verifyTarget().optBoolean("fullscreenOn"))
                        confirm("fullscreen request",{label("На весь экран").performClick()}) {
                            it.optBoolean("fullscreenOn") || it.optString("error").contains("Театр")
                        }
                        val updated=verifyTarget()
                        val entered=updated.optBoolean("fullscreenOn")
                        report+="METRIC actual fullscreen="+entered+" refusal="+updated.optString("error").contains("Театр")
                        if(entered) {
                            confirm("exit fullscreen",{label("Выйти из режима").performClick()}){!it.optBoolean("fullscreenOn")}
                        }else{
                            waitFor{views().filterIsInstance<TextView>().any{it.text.contains("«Театр»")} && label("На весь экран").isEnabled}
                            shot("browser-fullscreen-refused")
                            confirm("theater after refusal",{label("Театр").performClick()}){it.optBoolean("theaterOn") && it.optString("error").isBlank()}
                            confirm("exit theater",{label("Театр").performClick()}){!it.optBoolean("theaterOn")}
                        }
                    }
                }
                if(runName.contains("open",true)) {
                    test("reselect the current video without navigation, volume loss or unexpected pause"){
                        val initial=verifyTarget()
                        val prior=initial.getString("playbackId")
                        val rows=initial.optJSONArray("results") ?: JSONArray()
                        val index=(0 until rows.length()).firstOrNull{rows.getJSONObject(it).getString("id")==id}
                        ui{
                            val actions=views().filterIsInstance<TextView>().filter{it.text.toString()=="Смотреть"}
                            if(index!=null && actions.size==rows.length()){
                                report+="METRIC reselect from exact sample card index="+index
                                actions[index].performClick()
                            } else {
                                report+="METRIC reselect from sample link"
                                views().filterIsInstance<EditText>().first().setText("https://youtu.be/"+id)
                                label("Открыть").performClick()
                            }
                        }
                        waitFor{page.root.scrollY==0}
                        Thread.sleep(2400)
                        val after=verifyTarget()
                        check(after.getString("playbackId")==prior && after.optInt("volume")==27 &&
                            !after.optBoolean("paused") && after.optDouble("position")>initial.optDouble("position"))
                        report+="METRIC reselected player unchanged, playing, volume="+after.optInt("volume")
                        shot("browser-reselected")
                    }
                    test("a direct link opens a second allowlisted public sample and confirms the new player"){
                        val second = "jNQXAC9IVRw"
                        val prior = verifyTarget().getString("playbackId")
                        val begin=SystemClock.elapsedRealtime()
                        ui{
                            views().filterIsInstance<EditText>().first().setText("https://youtu.be/"+second)
                            label("Открыть").performClick()
                            check(label("Открываю видео на ПК…").isShown)
                        }
                        shot("browser-opening")
                        var next = request("youtube.get")
                        fun ready()=next.optBoolean("connected") && next.optString("videoId")==second &&
                            next.optString("playbackId").let{it.isNotEmpty() && it!=prior} &&
                            next.optBoolean("playerReady",next.optDouble("duration",0.0)>0) && !next.optBoolean("adPlaying")
                        while(!ready() && SystemClock.elapsedRealtime()-begin<19000){
                            Thread.sleep(450)
                            next=request("youtube.get")
                        }
                        check(ready()){"A new player was not confirmed"}
                        report+="METRIC new player ms="+(SystemClock.elapsedRealtime()-begin)+" paused="+next.optBoolean("paused")
                        waitFor{views().any{(it.contentDescription=="Пауза"||it.contentDescription=="Воспроизвести") && it.isEnabled} &&
                            views().filterIsInstance<TextView>().none{it.text.contains("Открываю видео")}}
                        Thread.sleep(3200)
                        next=request("youtube.get")
                        check(ready())
                        report+="METRIC new player after delay paused="+next.optBoolean("paused")+" position="+next.optInt("position")+
                            " volume="+next.optInt("volume")
                        if(next.has("playerReady"))check(next.optInt("volume")<=27){"Volume jumped after navigation"}
                        if(next.optBoolean("paused")) {
                            ui { views().first{it.contentDescription=="Воспроизвести"}.performClick() }
                            val until=SystemClock.elapsedRealtime()+5500
                            while(ready() && next.optBoolean("paused") && next.optString("error").isBlank() && SystemClock.elapsedRealtime()<until){
                                Thread.sleep(250)
                                next=request("youtube.get")
                            }
                            check(ready())
                            report+="METRIC explicit play confirmed="+(!next.optBoolean("paused"))+
                                " autoplay denied="+next.optString("error").contains("Play")
                            check(!next.optBoolean("paused") || next.optString("error").contains("Play"))
                        }
                        waitFor{loaded()>=1}
                        shot("browser-opened")
                    }
                }
                return
            }
            own=true
            val start=SystemClock.elapsedRealtime()
            state(current)
            request("youtube.cmd",JSONObject(item.toString()).put("action","queue.add"))
            ui{ page=YouTubePage(act);act.openUtility(page) }
            waitFor{views().any{it.contentDescription=="Позиция видео"}}
            // Dedicated failure fixture: no direct CDN on the disposable AVD.
            // The test host refuses two thumbnail requests, then serves a real image.
            if (options.getString("youtubeCoverRetry") == "true") {
                test("both routes unavailable, retry by card and then refresh the page without starting playback") {
                    fun retry()=visibleCovers().firstOrNull{it.contentDescription=="Загрузить обложку ещё раз"}
                    waitFor(14000){retry()!=null}
                    shot("unavailable")
                    var retryView:View?=null
                    ui{retryView=retry()}
                    tap(checkNotNull(retryView))
                    waitFor(14000){retry()!=null}
                    check(poll().isEmpty()){"Retry started playback"}
                    var refresh:View?=null
                    ui{refresh=views().first{it.contentDescription=="Обновить состояние и обложки"}}
                    tap(checkNotNull(refresh))
                    waitFor(14000){loaded()>=3}
                    shot("recovered")
                    check(poll().isEmpty()){"Refresh triggered a playback action"}
                }
                test("a missing extension and a revoked device cannot expose the old player or search cards") {
                    ui {
                        page.onHub("json",JSONObject().put("t","youtube.state").put("connected",false).put("extensionConnected",false))
                        check(label("Проверить подключение").isEnabled)
                        check(views().none{it.contentDescription=="Позиция видео" || it.contentDescription=="Обложка видео"})
                    }
                    shot("extension")
                    ui{page.onHub("json",JSONObject().put("t","denied").put("what","youtube"))}
                    waitFor{views().filterIsInstance<TextView>().any{it.text.toString()=="ПК запретил управление YouTube"}}
                    shot("permission")
                    ui{
                        check(views().none{it is SeekBar || it is EditText || it.contentDescription=="Обложка видео"})
                        page.onHub("config",null)
                    }
                    waitFor{views().any{it.contentDescription=="Позиция видео"} && loaded()>=3}
                    shot("reconnected")
                }
                return
            }
            test("one cover displayed on the current video, queue and search"){
                try {
                    waitFor(11000){loaded()>=1}
                    report+="METRIC first Android cover ms="+(SystemClock.elapsedRealtime()-start)
                    var n=0
                    ui{n=loaded()}
                    report+="METRIC simultaneous views showing the same cover="+n
                    check(n>=3){"Only $n of 3 thumbnail positions filled"}
                } finally {
                    shot("player")
                    ui{(page.root as ScrollView).fullScroll(View.FOCUS_DOWN)}
                    Thread.sleep(550)
                    shot("queue-and-search")
                    ui{(page.root as ScrollView).scrollTo(0,0)}
                }
            }
            state(current)
            test("three consecutive +10 taps add 30 seconds; the old state cannot rewind the slider"){
                ui {repeat(3){label("+10 с").performClick()}}
                Thread.sleep(300)
                val sent=poll().filter{it.optString("action")=="seek"}.map{it.getInt("value")}
                report+="METRIC seek commands="+sent
                var progress=0
                ui{progress=slider("Позиция видео").progress}
                check(sent.lastOrNull()==70 && progress==70){"Target=$sent slider=$progress"}
            }
            state(current.put("position",70))
            test("old state cannot revert volume or trigger a duplicate toggle"){
                ui{
                    slider("Громкость YouTube").performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                        Bundle().apply{putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,27f)})
                    val button=views().first { it.contentDescription=="Воспроизвести" }
                    button.performClick()
                    if(button.isEnabled) button.performClick()
                }
                Thread.sleep(250)
                val sent=poll()
                check(sent.any{it.optString("action")=="volume" && it.optInt("value")==27})
                ui{check(slider("Громкость YouTube").progress==27){"Volume bounced to "+slider("Громкость YouTube").progress}}
                check(sent.count{it.optString("action")=="toggle"}==1){"Double toggle"}
            }
            state(current.put("paused",false).put("volume",27))
            test("an actual update settles play and volume; live cannot be seeked"){
                waitFor{views().any{it.contentDescription=="Пауза" && it.isEnabled} && slider("Громкость YouTube").progress==27}
                state(current.put("live",true))
                waitFor{!label("+10 с").isEnabled && views().none{it.contentDescription=="Позиция видео"}}
                shot("live")
            }
            test("an old hidden live badge keeps a finite timeline but never invents a duration") {
                current.remove("playerReady")
                state(current.put("duration",180))
                waitFor{label("+10 с").isEnabled && views().any{it.contentDescription=="Позиция видео"}}
                state(current.put("duration",0))
                waitFor{!label("+10 с").isEnabled && views().none{it.contentDescription=="Позиция видео"}}
            }
            state(current.put("playerReady",true).put("duration",180).put("paused",true).put("live",false))
            test("a search shows progress and the matching result, then playing it returns to the player"){
                val query="Демонстрация плеера"
                lateinit var edit: EditText
                ui{edit=views().filterIsInstance<EditText>().first()}
                tap(edit)
                ui{edit.setText(query);edit.setSelection(query.length)}
                if(android.os.Build.VERSION.SDK_INT>=30) {
                    waitFor{edit.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true}
                }
                shot("keyboard")
                ui{edit.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)}
                Thread.sleep(200)
                val search=poll().single{it.optString("action")=="search"}
                check(search.optString("query")==query)
                ui{check(views().filterIsInstance<TextView>().any{it.text.contains("Ищу")}){"No search progress"}}
                val found=JSONObject(item.toString()).put("id","jNQXAC9IVRw").put("title","Результат поиска • Видео с длинным русским названием без обрезания")
                state(current.put("results",JSONArray().put(found)))
                waitFor{label(found.getString("title")).getGlobalVisibleRect(android.graphics.Rect())}
                shot("results")
                ui{
                    var view:View=label(found.getString("title"))
                    while(!view.isClickable)view=view.parent as View
                    view.performClick()
                }
                Thread.sleep(280)
                val play=poll().single{it.optString("action")=="play"}
                check(play.optString("id")==found.getString("id"))
                waitFor{page.root.scrollY==0}
                ui{check(label("Открываю видео на ПК…").isShown)}
                state(current.put("videoId",found.getString("id")).put("playbackId",java.util.UUID.randomUUID().toString()))
                waitFor{views().any{it.contentDescription=="Воспроизвести" && it.isEnabled}}
            }
            test("a shared YouTube URL sends only the video ID and ignores tracking parameters"){
                val valid=listOf("https://youtu.be/$id?si=not_for_pc","https://www.youtube.com/watch?x=1&v=$id&t=11",
                    "https://m.youtube.com/shorts/$id","https://youtube.com/live/$id")
                val invalid=listOf("https://youtube.com.not-youtube.example/watch?v=$id",
                    "https://youtube.com@other.example/watch?v=$id","https://youtu.be/$id/other","https://youtu.be/../$id",
                    "https://youtu.be/%2F$id","https://www.youtube.com/watch?v=$id&v=$id","http://youtu.be/$id")
                for(url in valid) check(YouTubeControls.videoFromLink(url)==id){"Expected YouTube ID"}
                for(url in invalid) check(YouTubeControls.videoFromLink(url)==null){"Invalid video link was accepted"}
                ui{
                    val edit=views().filterIsInstance<EditText>().first()
                    edit.setText(valid.first())
                    label("Открыть").performClick()
                    label("Открыть").performClick()
                }
                Thread.sleep(250)
                val play=poll().single{it.optString("action")=="play"}
                check(play.optString("id")==id && !play.toString().contains("not_for_pc") && !play.has("query"))
                state(current.put("videoId",id).put("playbackId",java.util.UUID.randomUUID().toString()).put("paused",false))
                waitFor{views().any{it.contentDescription=="Пауза" && it.isEnabled}}
                shot("link")
            }
            test("a delayed player error does not cancel a different pending command"){
                state(current.put("theaterOn",false).put("captionsOn",false).put("volume",27))
                ui{
                    repeat(2){label("Театр").performClick()}
                    slider("Громкость YouTube").performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                        Bundle().apply{putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,47f)})
                }
                Thread.sleep(200)
                val commands = poll()
                val theater = commands.single{it.optString("action")=="theater"}
                check(commands.count{it.optString("action")=="volume"}==1)
                state(current.put("failedRequestId",theater.getString("requestId")).put("error","Тестовая ошибка плеера"))
                waitFor{label("Театр").isEnabled && !label("Театр").isSelected && slider("Громкость YouTube").progress==47}
                state(current.put("volume",47).put("failedRequestId","").put("error",""))
            }
            test("long queue collapses, expands without losing order and clears without stale actions"){
                for(i in 2..12) request("youtube.cmd",JSONObject(item.toString()).put("title","Ролик $i").put("action","queue.add"))
                fun rows()=views().count{it.contentDescription?.startsWith("Действия с видео:")==true}
                waitFor{rows()==3 && views().filterIsInstance<TextView>().any{it.text.toString()=="Вся очередь · 12"}}
                ui {
                    val header=label("Очередь YouTube")
                    (page.root as ScrollView).scrollTo(0,(header.parent as View).top)
                }
                shot("collapsed")
                ui { label("Вся очередь · 12").performClick() }
                waitFor {rows()==12}
                ui{
                    check(label("12. Ролик 12").isShown)
                    label("Свернуть очередь").performClick()
                }
                waitFor { rows()==3 }
                request("youtube.cmd",JSONObject().put("action","queue.clear"))
                waitFor{rows()==0 && views().filterIsInstance<TextView>().none{it.text.toString() in listOf("Запустить очередь","Очистить очередь","Вся очередь · 12")}}
                shot("cleared")
            }
        } catch(e:Throwable) {
            report+="FAIL setup "+e.message
            File(folder,"setup.txt").writeText(e.stackTraceToString())
        } finally{
            if(own && Hub.state==Hub.State.ONLINE)runCatching{request("youtube.cmd",JSONObject().put("action","queue.clear"))}
            ui{Hub.unobserve(observer);Hub.disconnect();Prefs.autoConnect=oldAuto;Prefs.themeMode=oldTheme;act.finish()}
            File(folder,"report.txt").writeText(report.joinToString("\n"))
            runner.finish(if(report.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
                Bundle().apply { putString("stream",report.joinToString("\n")) })
        }
    }
}
