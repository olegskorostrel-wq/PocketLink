package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Runs only on a dedicated SDK image against a loopback host with inert hardware adapters. */
object ModuleBehaviorQa {
    fun run(runner: Instrumentation, options: Bundle) {
        val ctx = runner.targetContext
        check(ctx.packageName.endsWith(".reconnectqa") && android.os.Build.MODEL.contains("sdk",true))
        Hub.init(ctx)
        check(Prefs.pcs().all { it.host == "127.0.0.1" })
        val originalAuto=Prefs.autoConnect
        val theme=Prefs.themeMode
        val cameraQuality=Prefs.cameraQuality
        val before=listOf(Prefs.shareNotifs,Prefs.shareSms,Prefs.shareCalls,Prefs.sharePhotos)
        val stores=listOf("modules","scenarios-v1").map { ctx.getSharedPreferences(it,Context.MODE_PRIVATE) }.associateWith { it.all }
        val reports=mutableListOf<String>()
        val folder=File(ctx.getExternalFilesDir(null),"moduleBehavior-qa-"+(options.getString("focus")?:"all")).apply { mkdirs() }
        val received=LinkedBlockingQueue<JSONObject>()
        val feedback=LinkedBlockingQueue<String>()
        val observer=object: Hub.Observer {
            override fun onHub(ev:String,data:Any?) {
                if(ev=="json" && data is JSONObject) received.offer(data)
                if(ev=="toast" && data is String) feedback.offer(data)
            }
        }
        fun ui(action:()->Unit) {
            var failure:Throwable?=null
            runner.runOnMainSync { try { action() } catch(e:Throwable) { failure=e } }
            failure?.let { throw it }
        }
        fun test(name:String,block:()->Unit) {
            val result=try { block(); "PASS $name" } catch(e:Throwable) {
                val at=e.stackTrace.firstOrNull { it.fileName=="ModuleBehaviorQa.kt" }?.lineNumber
                "FAIL $name ($at): "+(e.message?:e.javaClass.simpleName).take(100)
            }
            reports+=result
            runner.sendStatus(0,Bundle().apply { putString("stream",result+"\n") })
        }
        fun waitFor(label:String,timeout:Long=8000,condition:()->Boolean) {
            val deadline=SystemClock.elapsedRealtime()+timeout
            while(!condition()) { check(SystemClock.elapsedRealtime()<deadline){"Timeout: $label"};Thread.sleep(70) }
        }
        fun read(type:String,requestId:String?=null): JSONObject {
            val deadline=SystemClock.elapsedRealtime()+8000
            while(SystemClock.elapsedRealtime()<deadline){
                val obj=received.poll(200,TimeUnit.MILLISECONDS)?:continue
                if(obj.optString("t")==type && (requestId==null || obj.optString("requestId")==requestId)) return obj
            }
            error("No reply: $type")
        }
        fun state():JSONObject {
            val tag=UUID.randomUUID().toString()
            Hub.send("qa.modules.state","requestId" to tag)
            return read("qa.modules.state",tag)
        }
        fun toggle(id:String, enabled:Boolean) {
            Hub.send("qa.modules.toggle","module" to id,"enabled" to enabled)
            waitFor("$id=$enabled") { Hub.remoteModuleEnabled(id)==enabled }
            runner.waitForIdleSync()
        }
        fun texts(v:View):List<TextView> =
            (if(v is TextView)listOf(v)else emptyList())+
            (if(v is ViewGroup)(0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else emptyList())
        fun shot(name:String) {
            runner.waitForIdleSync()
            Thread.sleep(260)
            val b=checkNotNull(runner.uiAutomation.takeScreenshot())
            File(folder,"$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG,100,it) }
            b.recycle()
        }
        Prefs.autoConnect=false
        options.getString("theme")?.let { Prefs.themeMode=it }
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val optional=Modules.all.filterNot { it.core }.map { it.id }
        val pcModules=optional.filterNot { it=="bluetooth" }.toMutableList()
        var host=false
        try {
            ui {
                Hub.observe(observer)
                Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else options.getString("pairing")?:error("Missing fixture"))
            }
            waitFor("fixture",18000) { Hub.state==Hub.State.ONLINE && Hub.can("automation") &&
                Hub.connectedId!=null && Prefs.pcByHost("127.0.0.1")?.fingerprint==Hub.connectedId &&
                ScenarioRules.objects(Hub.commands).any { it.optString("id")=="qa-auto" } }
            check(state().has("notifs"))
            if(!Hub.supportsTablet)pcModules.remove("tablet")
            host=true
            val pc=checkNotNull(Hub.connectedId)
            ui {
                Automation.save(emptyList())
                optional.forEach { if(!Modules.enabled(ctx,it))Modules.setEnabled(ctx,it,true) }
            }
            for(id in pcModules) if(!Hub.remoteModuleEnabled(id))toggle(id,true)
            if(options.getString("focus") in listOf(null,"sharing")) {
                for(id in optional) test("Android $id: local off, capability and core availability, restore") {
                    try {
                        ui { Modules.setEnabled(ctx,id,false) }
                        waitFor("local $id closed") { !state().getJSONObject("modules").getBoolean(id) }
                        ui {
                            check(Destinations.available(act).none { it.module==id })
                            check(Modules.all.filter { it.core }.all { Modules.enabled(ctx,it.id) })
                        }
                    } finally { ui { Modules.setEnabled(ctx,id,true) } }
                    waitFor("local $id restored") { state().getJSONObject("modules").getBoolean(id) }
                }
                test("minimal configuration omits unrelated settings and search entries") {
                    try {
                        ui {
                            optional.forEach { Modules.setEnabled(ctx,it,false) }
                            act.openUtility(DevicePage(act,"Обмен с телефоном"))
                        }
                        shot("minimal")
                        ui {
                            val labels=texts(act.window.decorView).map { it.text.toString() }
                            check(labels.none { it.contains("SMS") || it.contains("YouTube") }) { "Disabled features remain in settings" }
                            check(labels.any { it.contains("Буфер обмена") })
                        }
                    } finally { ui { optional.forEach { Modules.setEnabled(ctx,it,true) } } }
                }
                val titles=mapOf("apps" to "Программы на ПК","youtube" to "YouTube — поиск и пульт","profiles" to "Профили ПК",
                    "desktop" to "Окна и состояние ПК","camera" to "Телефон как веб-камера","mirror" to "Экран телефона на компьютере",
                    "microphone" to "Телефон как микрофон")
                lateinit var directory:FunctionDirectoryPage
                ui { directory=FunctionDirectoryPage(act);act.openUtility(directory) }
                for(id in pcModules) test("Windows $id: live opt-out and opt-in for connected phone") {
                    try {
                        toggle(id,false)
                        ui {
                            check(Modules.enabled(ctx,id))
                            if(id=="tablet")check(Destinations.available(act).any { it.module==id }) // local setup explains the missing grant
                            else if(id!="automation")check(Destinations.available(act).none { it.module==id })
                            titles[id]?.let { title -> check(texts(directory.root).none{it.text.toString()==title}){"Disabled item remains in search"} }
                            check(Destinations.available(act).any { it.id=="files" })
                        }
                    } finally { toggle(id,true) }
                    ui { titles[id]?.let { title -> check(texts(directory.root).any{it.text.toString()==title}){"Not restored"} } }
                }
                test("disabling profiles keeps independent program triggers; disabling apps pauses them") {
                    val trigger=JSONObject().put("type","pc.program.started").put("pc",pc).put("process","testfixture")
                    val action=JSONObject().put("type","pc.action").put("pc",pc).put("id","qa-auto")
                    val rule=JSONObject().put("id","qa-trigger").put("name","Fixture").put("enabled",true).put("cooldown",5)
                        .put("when",JSONArray().put(trigger)).put("then",JSONArray().put(action)).put("else",JSONArray())
                    try {
                        ui { Automation.save(listOf(rule)) }
                        toggle("profiles",false)
                        check(Automation.rules().single().getBoolean("enabled")){"Unrelated trigger paused"}
                        toggle("apps",false)
                        waitFor("dependent trigger paused") { Automation.rules().single().optString("pausedBy")=="windows.apps" }
                    } finally { ui { Automation.save(emptyList()) };toggle("profiles",true);toggle("apps",true) }
                }
                test("SMS, calls, gallery and notifications expose independent sharing flags") {
                    ui {
                        Prefs.shareSms=false;Prefs.shareCalls=true;Prefs.sharePhotos=false;Prefs.shareNotifs=true
                        Features.sharingChanged()
                    }
                    val share=state().getJSONObject("sharing")
                    check(!share.getBoolean("sms") && share.getBoolean("calls") && !share.getBoolean("photos") && share.getBoolean("notif"))
                }
                test("Android notification batches survive synchronization; unsharing clears the PC") {
                    check(Features.hasNotifAccess()){"Grant listener access on the QA emulator"}
                    ui { Prefs.shareNotifs=true;Features.sharingChanged() }
                    waitFor("listener") { PlNotificationListener.instance!=null }
                    Thread.sleep(500)
                    val token=UUID.randomUUID().toString()
                    for(i in 0..1) Hub.send("notif.sync","syncId" to token,"append" to (i>0),"list" to
                        JSONArray().put(JSONObject().put("key","fixture-$i").put("title","Test")))
                    check(state().getInt("notifs")==2){"Second notification batch replaced the first"}
                    ui { Prefs.shareNotifs=false;Features.sharingChanged() }
                    check(state().getInt("notifs")==0){"Shared notifications remained after revoke"}
                }
                test("MediaStore returns a real thumbnail over TLS; disabling gallery prevents another read") {
                    check(Features.hasPhotos()){"Image permission is required in the fixture"}
                    val resolver=ctx.contentResolver
                    val values=ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME,"pocketlink-qa-"+UUID.randomUUID()+".jpg")
                        put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg")
                        put(MediaStore.Images.Media.IS_PENDING,1)
                    }
                    val uri=checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values))
                    try {
                        val b=Bitmap.createBitmap(320,180,Bitmap.Config.ARGB_8888)
                        b.eraseColor(0xff5151cb.toInt())
                        checkNotNull(resolver.openOutputStream(uri)).use { b.compress(Bitmap.CompressFormat.JPEG,90,it) }
                        b.recycle()
                        resolver.update(uri,ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING,0) },null,null)
                        ui { Prefs.sharePhotos=true;Features.sharingChanged() }
                        val old=state().getInt("photoRequests")
                        Hub.send("qa.modules.fetch")
                        waitFor("thumbnail",12000){ val result=state(); result.getInt("photoRequests")>old && result.getInt("thumbs")>0 }
                        ui { Prefs.sharePhotos=false;Features.sharingChanged() }
                        Hub.send("qa.modules.fetch");Thread.sleep(500)
                        check(state().getInt("photoRequests")==old+1){"Unwanted gallery read"}
                    } finally { resolver.delete(uri,null,null) }
                }
                test("camera restart suppresses stale completion and revocation stops input") {
                    try {
                        Hub.send("camera.prepare");Thread.sleep(160);Hub.send("camera.prepare")
                        check(read("webcam.state").getBoolean("ready"))
                        Thread.sleep(900)
                        check(state().getBoolean("camera")){"Old preparation stopped newer session"}
                        toggle("camera",false)
                        check(!state().getBoolean("camera"))
                    } finally { toggle("camera",true);Hub.send("camera.stop") }
                }
            }
            if (options.getString("focus") in listOf(null,"controls")) {
                fun perm(key:String, enabled:Boolean) {
                    Hub.send("qa.perm","key" to key,"enabled" to enabled)
                    waitFor("access $key") { Hub.can(key.lowercase())==enabled }
                    runner.waitForIdleSync()
                }
                test("commands omit disabled YouTube and desktop tools; Back skips a disabled module") {
                    try {
                        lateinit var youtube:YouTubePage
                        lateinit var tools:ToolsPage
                        ui {
                            youtube=YouTubePage(act)
                            act.openUtility(youtube)
                            tools=ToolsPage(act)
                            act.openUtility(tools)
                        }
                        toggle("desktop",false);toggle("youtube",false)
                        shot("tools-disabled")
                        val labels=mutableListOf<String>()
                        ui {
                            labels+=texts(tools.root).filter { it.isShown }.map { it.text.toString() }
                            act.navigateBack()
                        }
                        runner.waitForIdleSync()
                        ui { check(!youtube.root.isAttachedToWindow){"Back reopened a disabled page"} }
                        check("YouTube" !in labels && "Окна ПК" !in labels){"Disabled tool remains visible"}
                    } finally { toggle("desktop",true);toggle("youtube",true) }
                }
                for(section in listOf(1,2)) {
                    val counter=if(section==1)"appsCount" else "procCount"
                    val title=if(section==1)"programs" else "processes"
                    val permission=if(section==1)"Commands" else "Processes"
                    val marker=if(section==1)"Telegram" else "Процесс 0"
                    val initial=state().getInt(counter)
                    lateinit var page:ToolsPage
                    test("$title loads once at entry and shows complete long names") {
                        ui { page=ToolsPage(act).apply { openSection(section) };act.openUtility(page) }
                        waitFor("list") {
                            var loaded=false
                            ui { loaded=texts(page.root).any{it.text.toString()==marker && it.isShown} }
                            loaded
                        }
                        shot(title)
                        val reads=state().getInt(counter)-initial
                        check(reads==1){"$reads requests on first open"}
                        if (section==1) ui {
                            val row=texts(page.root).first { it.text.startsWith("Программа №2 ") }
                            check(row.layout!=null && (0 until row.lineCount).all { row.layout.getEllipsisCount(it)==0 }){"Truncated label"}
                        }
                    }
                    test("$title permission revoked: no background query or stale row, then single refresh") {
                        try {
                            val count=state().getInt(counter)
                            perm(permission,false)
                            shot("$title-denied")
                            ui {
                                check(texts(page.root).none{it.text.toString()==marker && it.isShown})
                                check(texts(page.root).any{it.text.contains("Запрещено на ПК") && it.isShown})
                            }
                            check(state().getInt(counter)==count){"Query sent after denial"}
                            perm(permission,true)
                            waitFor("restore") { state().getInt(counter)==count+1 }
                            waitFor("reloaded") {
                                var loaded=false
                                ui { loaded=texts(page.root).any{it.text.toString()==marker && it.isShown} }
                                loaded
                            }
                        } finally { if(!Hub.can(permission.lowercase()))perm(permission,true) }
                    }
                }
            }
            if (options.getString("focus") in listOf(null,"controls","bluetooth")) {
                test("Bluetooth Nearby Devices denial leaves an actionable hint, with no HID registration") {
                    check(!Features.granted(android.Manifest.permission.BLUETOOTH_CONNECT))
                    lateinit var page:BluetoothPage
                    ui { page=BluetoothPage(act);act.openUtility(page) }
                    runner.waitForIdleSync()
                    ui { texts(page.root).first { it.text.toString()=="Включить Bluetooth-пульт" }.performClick() }
                    val automation=runner.uiAutomation
                    val originalFlags=automation.serviceInfo.flags
                    automation.serviceInfo=automation.serviceInfo.apply {
                        flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    }
                    var clicked=false
                    var hint=false
                    try {
                    shot("bluetooth-request")
                    waitFor("Bluetooth denial",6000) {
                        val tree=runner.uiAutomation.rootInActiveWindow
                        if (!clicked && tree?.packageName?.toString()?.endsWith("permissioncontroller")==true) {
                            val deny=tree.findAccessibilityNodeInfosByViewId("com.android.permissioncontroller:id/permission_deny_button").firstOrNull()
                                ?: (tree.findAccessibilityNodeInfosByText("allow") + tree.findAccessibilityNodeInfosByText("разрешать"))
                                    .firstOrNull { it.isClickable && it.text?.toString()?.lowercase()?.replace("’","'") in listOf("don't allow","не разрешать") }
                            if (deny!=null) clicked=deny.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                        }
                        ui { hint=texts(page.root).any { it.text.contains("Устройства поблизости") } }
                        hint
                    }
                    } finally {
                        automation.serviceInfo=automation.serviceInfo.apply { flags = originalFlags }
                        shot("bluetooth-denied")
                    }
                    check(hint && !Features.granted(android.Manifest.permission.BLUETOOTH_CONNECT))
                }
            }
            if (options.getString("focus")=="hid") {
                val store=ctx.getSharedPreferences("pocketlink",Context.MODE_PRIVATE)
                val saved=(0..1).associateWith { index -> store.all["gamepad_button_$index"] as? Int }
                lateinit var page:BluetoothPage
                fun all(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap { all(v.getChildAt(it)) }else emptyList())
                fun dispatch(target:View,action:Int,x:Float=0.5f,y:Float=0.5f) {
                    val now=SystemClock.uptimeMillis()
                    val event=android.view.MotionEvent.obtain(now,now,action,target.width*x,target.height*y,0)
                    try { check(target.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                fun press(label:String,action:Int) {
                    val target=texts(page.root).first{it.text.toString()==label}
                    dispatch(target,action)
                }
                val down=android.view.MotionEvent.ACTION_DOWN
                val up=android.view.MotionEvent.ACTION_UP
                val cancel=android.view.MotionEvent.ACTION_CANCEL
                fun axes(x:Int,y:Int) {
                    val msg=page.gamepadReport()
                    check(msg.size==8 && msg[2].toInt()==x && msg[3].toInt()==y){"axes "+msg[2]+","+msg[3]+" instead of $x,$y"}
                }
                try {
                    ui {page=BluetoothPage(act);act.openUtility(page)}
                    runner.waitForIdleSync()
                    test("HID diagonals and releasing one direction retains the other") {
                        ui {
                            try {
                                press("↑",down);press("→",down);axes(127,-127)
                                press("→",up);axes(0,-127)
                            }finally{press("→",cancel);press("↑",cancel);axes(0,0)}
                        }
                    }
                    test("HID opposite directions cancel and recover on release") {
                        ui {
                            try {
                                press("←",down);press("→",down);axes(0,0)
                                press("←",cancel);axes(127,0)
                            }finally{press("→",cancel);press("←",cancel)}
                        }
                    }
                    test("Two remapped controls can hold the same HID button without false release") {
                        ui {
                            Prefs.setGamepadButton(0,15);Prefs.setGamepadButton(1,15)
                            try {
                                press("A",down);press("B",down);press("A",up)
                                check(page.gamepadReport()[1].toInt()==-128)
                            }finally{press("A",cancel);press("B",cancel);check(page.gamepadReport()[1].toInt()==0)}
                        }
                    }
                    test("HID sticks are independent and an arrow release restores the held stick") {
                        ui {
                            val sticks=all(page.root).filterIsInstance<JoystickView>()
                            try {
                                dispatch(sticks[0],down,0.99f,0.5f);dispatch(sticks[1],down,0.5f,0.01f)
                                axes(127,0);check(page.gamepadReport()[5].toInt()==-127)
                                press("←",down);axes(-127,0)
                                press("←",up);axes(127,0)
                            }finally {press("←",cancel);sticks.forEach{dispatch(it,cancel)}}
                        }
                    }
                    test("HID controls have an accessible click and a distinct held state") {
                        ui {
                            val control=texts(page.root).first{it.text.toString()=="A"}
                            try { press("A",down);check(control.isPressed) }finally{press("A",cancel)}
                            check(!control.isPressed && control.performClick())
                            check(page.gamepadReport()[1].toInt()==0)
                        }
                    }
                    test("HID release resets pressed controls, sticks and both triggers on exit") {
                        ui {
                            val triggers=all(page.root).filterIsInstance<android.widget.SeekBar>()
                            triggers.forEach{it.progress=254}
                            press("X",down);press("↓",down)
                            (page.root as android.widget.ScrollView).fullScroll(View.FOCUS_DOWN)
                        }
                        shot("gamepad")
                        ui {
                            page.onHide();page.onShow()
                            check(page.gamepadReport().contentEquals(byteArrayOf(0,0,0,0,0,0,-127,-127)))
                            check(all(page.root).filterIsInstance<android.widget.SeekBar>().all { it.progress==0 })
                            check(texts(page.root).none{it.isPressed})
                        }
                    }
                    shot("gamepad-neutral")
                } finally {
                    val edit=store.edit()
                    for((index,old) in saved) if(old==null)edit.remove("gamepad_button_$index") else edit.putInt("gamepad_button_$index",old)
                    edit.commit()
                }
            }
            if(options.getString("focus")=="clipboard") {
                val automatic=Prefs.clipAuto
                val access=Hub.can("clipboard")
                val cm=act.getSystemService(android.content.ClipboardManager::class.java)
                lateinit var page:FilesPage
                fun fixture(action:String="read",name:String="",fail:Boolean=false):JSONObject {
                    val id=UUID.randomUUID().toString()
                    Hub.send("qa.clip","action" to action,"requestId" to id,"name" to name,"fail" to fail)
                    return read("qa.clip",id)
                }
                fun permit(enabled:Boolean) {
                    Hub.send("qa.perm","key" to "Clipboard","enabled" to enabled)
                    waitFor("clipboard grant"){Hub.can("clipboard")==enabled}
                }
                fun value():String {
                    var current=""
                    ui { current=cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty() }
                    return current
                }
                fun label(part:String):Boolean {
                    var found=false
                    ui { found=texts(page.root).any{it.isShown && it.text.contains(part,true)} }
                    return found
                }
                fun copy(name:String,sensitive:Boolean=false) {
                    ui {
                        val item=android.content.ClipData.newPlainText("PocketLink QA","PLFixture-"+name)
                        if (sensitive) item.description.extras=android.os.PersistableBundle().apply {
                            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE,true)
                        }
                        cm.setPrimaryClip(item)
                    }
                    waitFor("AVD clipboard"){value()=="PLFixture-"+name}
                }
                try {
                    permit(true)
                    ui { Prefs.clipAuto=false;page=FilesPage(act);page.openClipboard();act.openUtility(page) }
                    waitFor("focus"){act.hasWindowFocus()}
                    test("Bidirectional clipboard: Android manual Unicode text reaches a mock Windows clipboard exactly once") {
                        val name="Тест №1 · текст 🙂"
                        copy(name)
                        val count=fixture().getInt("writes")
                        ui { texts(page.root).first{it.text.contains("Отправить буфер")}.performClick() }
                        waitFor("clipboard written"){fixture(name=name).getBoolean("matches")}
                        check(fixture().getInt("writes")==count+1)
                    }
                    test("Actions in Files let the phone request the PC clipboard and confirm Android applied it") {
                        val response=fixture("set","запрос")
                        var clicked=false
                        ui { clicked=texts(page.root).firstOrNull{it.text.contains("Получить буфер") && it.isShown}?.performClick()==true }
                        if(!clicked)Hub.send("clip.pc.request")
                        waitFor("ACK"){fixture().getInt("ack")>response.getInt("ack")}
                        check(value()=="PLFixture-запрос" && label("PLFixture-запрос"))
                        Thread.sleep(6100);shot("clipboard")
                        check(clicked){"Receive button missing"}
                    }
                    test("Stale Windows session cannot replace the current clipboard; a matching session can") {
                        val input=value()
                        val n=fixture("stale","предыдущий").getInt("ack")
                        Thread.sleep(500);check(input==value() && fixture().getInt("ack")==n)
                        fixture("current","текущий")
                        waitFor("correct recipient"){value()=="PLFixture-текущий" && fixture().getInt("ack")==n+1}
                    }
                    test("Android reports a failed Windows write instead of claiming success") {
                        copy("авария")
                        fixture("fail",fail=true)
                        feedback.clear()
                        try {
                            ui { Hub.sendCurrentClipboard() }
                            waitFor("failure feedback"){feedback.any{it.contains("Не удалось записать в буфер ПК")}}
                            check(!fixture(name="авария").getBoolean("matches"))
                        } finally {fixture("fail",fail=false)}
                    }
                    test("Auto clipboard transmits a new value but never reflects incoming data") {
                        ui { Prefs.clipAuto=true }
                        val n=fixture().getInt("writes")
                        copy("проверка")
                        waitFor("automatic send"){fixture(name="проверка").getBoolean("matches")}
                        fixture("auto","ответ");waitFor("automatic read"){value()=="PLFixture-ответ"}
                        Thread.sleep(390);check(fixture().getInt("writes")==n+1)
                    }
                    test("Android does not auto-send a clipboard item marked sensitive") {
                        val n=fixture().getInt("writes")
                        copy("protected",true); Thread.sleep(520)
                        check(fixture().getInt("writes")==n){"Sensitive data was forwarded"}
                    }
                    test("Manual actions also respect a sensitive marker and never open URI data as text") {
                        val count=fixture().getInt("writes")
                        copy("protected-manual",true)
                        ui { Hub.sendCurrentClipboard() }
                        Thread.sleep(400)
                        check(fixture().getInt("writes")==count)
                        ui { cm.setPrimaryClip(android.content.ClipData.newRawUri("QA",android.net.Uri.parse("content://invalid.fixture/not-text"))) }
                        Thread.sleep(500)
                        check(fixture().getInt("writes")==count)
                    }
                    test("Revocation clears visible text and disables both clipboard actions") {
                        fixture("auto","последнее")
                        waitFor("visible"){label("PLFixture-последнее")}
                        permit(false);runner.waitForIdleSync()
                        Thread.sleep(6100);shot("clipboard-blocked")
                        check(!label("PLFixture-") && !label("Отправить буфер") && label("запрещ"))
                    }
                    test("An in-flight legacy clipboard frame after revocation is ignored") {
                        permit(false)
                        val beforeText=value()
                        fixture("legacy","задержка")
                        Thread.sleep(490)
                        check(value()==beforeText){"Late clipboard frame applied"}
                        ui { check(!Hub.sendClipboard("PLFixture-no-permission")) }
                    }
                    test("Regrant restores controls without returning stale content") {
                        permit(true);runner.waitForIdleSync()
                        check(!label("PLFixture-") && label("Отправить буфер"))
                    }
                } finally {
                    ui { Prefs.clipAuto=false;cm.clearPrimaryClip() }
                    if(Hub.can("clipboard")!=access)permit(access)
                    ui { Prefs.clipAuto=automatic }
                }
            }
            if(options.getString("focus")=="gallery") {
                val resolver=ctx.contentResolver
                val photos=linkedMapOf<String,android.net.Uri>()
                val hashes=mutableMapOf<String,String>()
                fun page():JSONObject {
                    val id=UUID.randomUUID().toString()
                    Hub.send("qa.gallery","requestId" to id)
                    return read("qa.gallery",id)
                }
                fun listPage(last:JSONObject?=null):Pair<String,JSONObject> {
                    val seq=page().getInt("counter")
                    val id=UUID.randomUUID().toString()
                    Hub.send("qa.gallery","action" to "list","requestId" to id,"before" to (last?.optLong("time")?:0L),"beforeId" to (last?.optString("id")?:""))
                    waitFor("gallery page",15000){page().getInt("counter")>seq}
                    return id to page()
                }
                fun fetch(row:JSONObject) {
                    check(row.getString("name") in photos)
                    Hub.send("qa.gallery","action" to "get","requestId" to UUID.randomUUID().toString(),"id" to row.getString("id"))
                }
                fun fileGrant(enabled:Boolean){
                    Hub.send("qa.perm","key" to "Files","enabled" to enabled)
                    waitFor("files grant"){Hub.can("files")==enabled}
                }
                val prev=Hub.can("files")
                try {
                    check(Features.hasPhotos() && Features.hasSms() && !Features.granted(android.Manifest.permission.SEND_SMS))
                    ui { Prefs.sharePhotos=true;Features.sharingChanged() }
                    repeat(5) { number ->
                        val name="pocketlink-qa-"+UUID.randomUUID()+".jpg"
                        val values=ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME,name)
                            put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg")
                            put(MediaStore.Images.Media.IS_PENDING,1)
                        }
                        val uri=checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values))
                        photos[name]=uri
                        val b=Bitmap.createBitmap(640,320,Bitmap.Config.ARGB_8888)
                        b.eraseColor(0xff3366ee.toInt()+number*0x00060702)
                        checkNotNull(resolver.openOutputStream(uri)).use { check(b.compress(Bitmap.CompressFormat.JPEG,93,it)) }
                        b.recycle()
                        resolver.update(uri,ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING,0) },null,null)
                        hashes[name]=checkNotNull(resolver.openInputStream(uri)).use {
                            java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString(""){b->"%02x".format(b.toInt() and 255)}
                        }
                    }
                    val (firstId,first)=listPage()
                    val rows=ScenarioRules.objects(first.getJSONArray("page"))
                    test("Gallery replies carry the same request ID through Windows and Android") {
                        check(first.getString("listId")==firstId)
                    }
                    test("Gallery cursor keeps adjacent files with equal timestamps and no duplicates") {
                        check(rows.size==2 && first.getBoolean("more"))
                        val next=ScenarioRules.objects(listPage(rows.last()).second.getJSONArray("page"))
                        check(next.size==2 && (rows+next).map { it.getString("id") }.distinct().size==4)
                        check((rows+next).all { it.getBoolean("thumb") && it.getString("name") in photos })
                        check(rows.last().getLong("time")==next.first().getLong("time"))
                    }
                    val available=ScenarioRules.objects(page().getJSONArray("page"))
                    test("A gallery original reaches the inbox under its own name with no recompression") {
                        fileGrant(true)
                        val row=available.first()
                        val name=row.getString("name")
                        fetch(row)
                        waitFor("original",12000){Hub.transfers().any{it.name==name && it.state=="done"}}
                        File(folder,"original.txt").writeText(name+" "+hashes.getValue(name))
                    }
                    test("Files disabled on PC still permits previews but never queues the original") {
                        fileGrant(false)
                        val row=ScenarioRules.objects(listPage().second.getJSONArray("page")).last()
                        val name=row.getString("name")
                        check(row.getBoolean("thumb"))
                        fetch(row);Thread.sleep(960)
                        val queued=Hub.transfers().firstOrNull{it.name==name}
                        if(queued!=null)ui { Hub.cancelUpload(queued.id) }
                        check(queued==null){"Unwanted transfer: "+queued?.state}
                    }
                    test("Partial SMS grant explains read-only access on the Android permissions page") {
                        var visible=false
                        ui {
                            val device=DevicePage(act,"Разрешения Android")
                            act.openUtility(device)
                            visible=texts(device.root).any{it.text.contains("только чтение",true)}
                        }
                        shot("permissions-partial")
                        check(visible)
                    }
                } finally {
                    if(Hub.can("files")!=prev)fileGrant(prev)
                    photos.values.forEach { resolver.delete(it,null,null) }
                }
            }
            if(options.getString("focus")=="av") {
                fun perm(key:String,enabled:Boolean) {
                    Hub.send("qa.perm","key" to key,"enabled" to enabled)
                    waitFor("$key permission"){Hub.can(key.lowercase())==enabled}
                    runner.waitForIdleSync()
                }
                fun has(view:View,part:String):Boolean {
                    var found=false
                    ui { found=texts(view).any { it.isShown && it.text.contains(part,true) } }
                    return found
                }
                fun push(view:View,part:String) {
                    ui { check(texts(view).first { it.text.contains(part) }.performClick()) }
                    runner.waitForIdleSync()
                }
                fun avReset(fail:Boolean=false) {Hub.send("qa.av.reset","fail" to fail);state()}
                fun openMixer():MixerPage {
                    lateinit var page:MixerPage
                    ui { page=MixerPage(act);act.openUtility(page) }
                    runner.waitForIdleSync()
                    return page
                }
                fun desktop():DesktopPage {
                    lateinit var page:DesktopPage
                    ui { page=DesktopPage(act);act.openUtility(page) }
                    waitFor("desktop state"){has(page.root,"Ядро")}
                    return page
                }
                fun children(view:View):List<View> = listOf(view)+if(view is ViewGroup) (0 until view.childCount).flatMap { children(view.getChildAt(it)) } else emptyList()
                test("mixer denies access immediately and resumes after grant") {
                    try {
                        perm("Audio",false);val count=state().getInt("avGets")
                        val mixer=openMixer()
                        shot("mixer-denied")
                        check(!has(mixer.root,"Загружаю") && has(mixer.root,"разреш") && count==state().getInt("avGets")){"Endless mixer loading"}
                        perm("Audio",true)
                        waitFor("mixer after grant"){has(mixer.root,"Firefox на стенде")}
                    } finally { perm("Audio",true) }
                }
                test("moving volume preserves mute, changing output selects only one endpoint") {
                    avReset()
                    val mixer=openMixer()
                    waitFor("mixer content"){has(mixer.root,"Firefox на стенде")}
                    val before=state().getInt("avWrites")
                    lateinit var bar:android.widget.SeekBar
                    ui {
                        bar=children(mixer.root).filterIsInstance<android.widget.SeekBar>().single()
                        bar.requestRectangleOnScreen(android.graphics.Rect(0,0,bar.width,bar.height),true)
                    }
                    val loc=IntArray(2)
                    ui {bar.getLocationOnScreen(loc)}
                    val stamp=SystemClock.uptimeMillis()
                    for(action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)){
                        val touch=android.view.MotionEvent.obtain(stamp,SystemClock.uptimeMillis(),action,loc[0]+bar.width*.76f,loc[1]+bar.height*.5f,0)
                        try {runner.sendPointerSync(touch)} finally {touch.recycle()}
                    }
                    waitFor("volume change"){state().getInt("avWrites")>before}
                    val changed=state()
                    shot("mixer-muted")
                    check(changed.getBoolean("avMuted") && changed.getInt("avVolume")>50){"Volume gesture removed mute"}
                    push(mixer.root,"Выход звука")
                    val button=runner.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("Телевизор на стенде").first()
                    check(button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                    waitFor("output changed"){state().getString("avOut")=="audio2"}
                    waitFor("new output label"){has(mixer.root,"Телевизор на стенде")}
                    shot("mixer-output")
                }
                test("revoking audio clears device list and discards late results") {
                    val mixer=openMixer()
                    waitFor("device"){has(mixer.root,"Firefox на стенде")}
                    try {
                        perm("Audio",false)
                        ui { mixer.onHub("json",JSONObject().put("t","mixer.list").put("items",JSONArray().put(JSONObject().put("name","OLD MIXER")))) }
                        check(!has(mixer.root,"Firefox на стенде") && !has(mixer.root,"OLD MIXER") && has(mixer.root,"разреш")){"Old devices remain visible"}
                    } finally {perm("Audio",true)}
                }
                test("failed enumeration explains mixer error, provides retry") {
                    avReset(true)
                    try {
                        val mixer=openMixer()
                        Thread.sleep(700);shot("mixer-error")
                        check(has(mixer.root,"не удалось") && has(mixer.root,"повтор")){"Blank list disguises error"}
                        avReset()
                        push(mixer.root,"Повтор")
                        waitFor("retried"){has(mixer.root,"Firefox на стенде")}
                    } finally { avReset() }
                }
                test("desktop read-only mode hides commands requiring keyboard, files or screen") {
                    try {
                        perm("Keyboard",false);perm("Files",false)
                        val page=desktop();shot("desktop-read")
                        check(!has(page.root,"Яркость") && !has(page.root,"Скриншот") && !has(page.root,"Записать экран")){"Unauthorized commands offered"}
                        ui { check(!texts(page.root).any{it.text.contains("Тестовая программа")&&it.isClickable}) }
                    } finally { perm("Keyboard",true);perm("Files",true) }
                }
                test("desktop ignores a late response and stops polling after revocation") {
                    val page=desktop()
                    try {
                        perm("Processes",false)
                        ui { page.onHub("json",JSONObject().put("t","desktop.state").put("windows",JSONArray().put(JSONObject().put("title","OLD DESKTOP")))) }
                        val old=has(page.root,"OLD DESKTOP")
                        val count=state().getInt("desktop")
                        Thread.sleep(3250)
                        check(!old && !has(page.root,"Ядро") && count==state().getInt("desktop")){"Old PC state or polling after revoke"}
                    } finally {perm("Processes",true)}
                }
                test("test screen starts, receives decodable frames and clears after revoke") {
                    lateinit var page:ScreenPage
                    ui {page=ScreenPage(act);act.openUtility(page)}
                    runner.waitForIdleSync()
                    if(!state().getBoolean("screen")) push(page.root,"Старт")
                    try {
                        waitFor("frames") {state().getBoolean("screen") && ScreenPage::class.java.getDeclaredField("lastFrame").apply{isAccessible=true}.getLong(page)>0}
                        shot("screen-active")
                        perm("Screen",false)
                        waitFor("screen stops after revoke"){!state().getBoolean("screen")}
                        shot("screen-denied")
                        check(has(page.root,"отключён") || has(page.root,"запрещ")){"Missing screen explanation"}
                    } finally { perm("Screen",true) }
                }
                test("test screenshot and AVI recording reach Android with a verified file header") {
                    val page=desktop()
                    fun receive(extension:String,initial:Set<String>) {
                        waitFor(extension,20000){ Hub.transfers().any{it.incoming && it.id !in initial && it.state=="done" && it.name.endsWith(extension)} }
                        val file=Hub.transfers().first{it.incoming && it.id !in initial && it.name.endsWith(extension)}
                        check(file.size>512 && file.size==file.done)
                        val resolver=ctx.contentResolver
                        val base=MediaStore.Downloads.EXTERNAL_CONTENT_URI
                        val bytes=resolver.query(base,arrayOf("_id"),"_display_name = ?",arrayOf(file.name),null)!!.use { cursor ->
                            check(cursor.moveToNext()){"No saved download"}
                            val uri=android.content.ContentUris.withAppendedId(base,cursor.getLong(0))
                            resolver.openInputStream(uri)!!.use { input -> ByteArray(12).also { check(input.read(it)==12) } }
                        }
                        if(extension==".jpg") check(bytes[0].toInt()==-1 && bytes[1].toInt()==-40)
                        else check(String(bytes,0,4)=="RIFF" && String(bytes,8,4)=="AVI ")
                    }
                    val initial=Hub.transfers().map { it.id }.toSet()
                    shot("desktop")
                    push(page.root,"Скриншот ПК");receive(".jpg",initial)
                    try {
                        push(page.root,"Записать экран ПК")
                        waitFor("recording started"){state().getBoolean("recording")}
                        Thread.sleep(1250);shot("desktop-recording")
                        val recordingUi=has(page.root,"Завершить запись") && !has(page.root,"Записать экран ПК")
                        push(page.root,"Завершить запись");receive(".avi",initial)
                        check(recordingUi){"No recording state feedback"}
                    } finally { Hub.send("screen.record.stop") }
                }
            }
            if(options.getString("focus")=="phone") {
                val marker=File(folder,"ready.txt")
                val run=options.getString("fixtureId")?.takeIf{it.matches(Regex("[a-z0-9]{8}"))} ?: error("Need AVD fixture id")
                fun signal(stage:String) { marker.writeText("$run-$stage") }
                fun count(field:String)=state().getInt(field)
                fun sharing(sms:Boolean,calls:Boolean,notif:Boolean) {
                    ui {
                        Prefs.shareSms=sms;Prefs.shareCalls=calls;Prefs.shareNotifs=notif
                        Features.sharingChanged()
                    }
                    waitFor("capabilities") {
                        val current=state().getJSONObject("sharing")
                        current.getBoolean("sms")==sms && current.getBoolean("calls")==calls && current.getBoolean("notif")==notif
                    }
                }
                try {
                    sharing(true,true,true)
                    test("read-only phone advertises receiving separately from sending, dialing and answering") {
                        val perms=state().getJSONObject("perms")
                        check(perms.getBoolean("sms") && perms.getBoolean("calls"))
                        check(!perms.getBoolean("smsSend") && !perms.getBoolean("callDial") && !perms.getBoolean("callAnswer"))
                    }
                    test("notification from Android reaches Windows and PC dismisses it on the phone") {
                        waitFor("listener") { PlNotificationListener.instance!=null }
                        val shown=count("qaNotif")
                        val removed=count("qaRemoved")
                        signal("notify")
                        waitFor("notification post") { count("qaNotif")>shown }
                        Hub.send("qa.phone.read","what" to "dismiss")
                        waitFor("notification removed") { count("qaRemoved")>removed }
                    }
                    test("incoming emulator SMS appears exactly once, Windows opens thread and reads body") {
                        check(Features.grant("sms")!=null)
                        val beforeNew=count("smsNew")
                        val beforeList=count("smsList")
                        val beforeRead=count("smsRead")
                        signal("sms")
                        waitFor("new SMS",12000){ count("smsNew")>beforeNew }
                        Hub.send("qa.phone.read","what" to "messages")
                        waitFor("thread list"){ count("smsList")>beforeList }
                        Hub.send("qa.phone.read","what" to "thread")
                        waitFor("thread body"){ count("smsRead")>beforeRead }
                        check(count("smsNew")==beforeNew+1)
                    }
                    test("incoming call and hangup reach Windows with SMS disabled") {
                        sharing(false,true,false)
                        check(Features.grant("calls")!=null && Features.grant("sms")==null)
                        val ring=count("ring")
                        val idle=count("idle")
                        signal("call")
                        waitFor("call ringing"){count("ring")>ring}
                        waitFor("call ended"){count("idle")>idle}
                        check(count("ring")==ring+1 && count("idle")==idle+1){"Duplicate call events"}
                    }
                    test("disabled sharing blocks further notifications, SMS and calls") {
                        sharing(false,false,false)
                        waitFor("stop listener") { PlNotificationListener.instance==null }
                        val fields=listOf("qaNotif","smsNew","smsList","ring","idle")
                        val initial=state()
                        signal("off")
                        Hub.send("qa.phone.read","what" to "messages")
                        waitFor("fixture complete",15000){File(folder,"finished.txt").let { it.exists() && it.readText().trim()==run }}
                        Thread.sleep(800)
                        val final=state()
                        for(field in fields)check(final.getInt(field)==initial.getInt(field)){"Unexpected $field after revoke"}
                    }
                } finally { signal("end") }
            }
            if (options.getString("focus")=="camera") {
                lateinit var page: WebcamPage
                fun reopen() {
                    ui { Prefs.cameraQuality="balanced";page=WebcamPage(act);act.openUtility(page) }
                    runner.waitForIdleSync()
                }
                fun press(label:String) { ui { check(texts(page.root).first { it.text.toString()==label }.performClick()) } }
                fun visible(text:String):Boolean {
                    var found=false
                    ui { found=texts(page.root).any{it.isShown && it.text.contains(text)} }
                    return found
                }
                fun frames():Long { Hub.send("qa.camera.stats"); return read("qa.camera.stats").getLong("frames") }
                fun start() {
                    val previous=frames()
                    press("Использовать как веб-камеру")
                    waitFor("camera sending frames",15000) { PhoneCameraService.active && frames()>previous }
                }
                fun stop() {
                    ui { PhoneCameraService.stop(ctx);Hub.send("camera.stop") }
                    waitFor("camera stopped") { !PhoneCameraService.active && !state().getBoolean("camera") }
                    Thread.sleep(250)
                }
                fun access(allowed:Boolean) {
                    Hub.send("qa.perm","key" to "Camera","enabled" to allowed)
                    waitFor("camera permission") { Hub.can("camera")==allowed }
                    runner.waitForIdleSync()
                }
                test("camera idle hides stop and running state survives re-opening the page") {
                    reopen();shot("idle")
                    val idleStop=visible("Остановить веб-камеру")
                    try {
                        start();reopen();shot("active")
                        check(!idleStop && !visible("Использовать как веб-камеру") && visible("Остановить веб-камеру") && visible("1280")){"Camera controls and actual size are stale"}
                    } finally { stop() }
                }
                test("a late ready reply for an old request cannot start the camera") {
                    reopen()
                    ui {
                        texts(page.root).first { it.text.toString()=="Использовать как веб-камеру" }.performClick()
                        page.onHub("json",JSONObject().put("t","webcam.state").put("requestId","earlier-request").put("ready",true).put("message","OLD-REPLY"))
                        page.onHide()
                    }
                    Thread.sleep(1100)
                    try {
                        check(!PhoneCameraService.active && !state().getBoolean("camera")){"Camera remained prepared after leaving page"}
                    } finally { stop() }
                }
                test("revoking camera permission during capture closes the service and explains why") {
                    reopen()
                    try {
                        start();access(false);waitFor("revocation") { !PhoneCameraService.active }
                        shot("revoked")
                        check(!state().getBoolean("camera") && visible("ПК") && !visible("Остановить веб-камеру")){"Revoked UI stale"}
                    } finally { access(true);stop() }
                }
                test("disconnect stops video and reconnect requires another tap") {
                    reopen();start()
                    Hub.disconnect()
                    waitFor("disconnected") { Hub.state!=Hub.State.ONLINE && !PhoneCameraService.active }
                    ui { Hub.connect("127.0.0.1",null) }
                    waitFor("reconnected",15000) { Hub.state==Hub.State.ONLINE && Hub.can("camera") }
                    val count=frames()
                    Thread.sleep(1200)
                    check(!PhoneCameraService.active && !state().getBoolean("camera") && frames()==count)
                    shot("reconnect")
                }
            }
            if(options.getString("capture")=="true") test("emulated Camera2 video reaches Windows and stops when permission is revoked") {
                lateinit var page:WebcamPage
                try {
                    ui { Prefs.cameraQuality="balanced";page=WebcamPage(act);act.openUtility(page) }
                    runner.waitForIdleSync()
                    ui { texts(page.root).first { it.text.toString()=="Использовать как веб-камеру" }.performClick() }
                    waitFor("camera capture",15000){PhoneCameraService.active}
                    Thread.sleep(2600)
                    fun stats():JSONObject { Hub.send("qa.camera.stats");return read("qa.camera.stats") }
                    val first=stats()
                    val time=SystemClock.elapsedRealtime()
                    Thread.sleep(5000)
                    val last=stats()
                    val elapsed=SystemClock.elapsedRealtime()-time
                    val frames=last.getLong("frames")-first.getLong("frames")
                    check(frames>0){"No frames reached Windows"}
                    test("Camera2 measurement: $frames frames in $elapsed ms at "+last.optInt("width")+"x"+last.optInt("height")){}
                    shot("camera-stream")
                    toggle("camera",false)
                    waitFor("capture stopped"){!PhoneCameraService.active && !state().getBoolean("camera")}
                } finally { ui { PhoneCameraService.stop(ctx) };toggle("camera",true) }
            }
        } catch(e:Throwable) { test("isolated module fixture"){ throw e } }
        finally {
            if(host && Hub.state==Hub.State.ONLINE) for(id in pcModules) if(!Hub.remoteModuleEnabled(id))runCatching { toggle(id,true) }
            ui {
                Hub.unobserve(observer);Hub.disconnect()
                Automation.save(emptyList())
                Prefs.shareNotifs=before[0];Prefs.shareSms=before[1];Prefs.shareCalls=before[2];Prefs.sharePhotos=before[3]
                Prefs.cameraQuality=cameraQuality;Prefs.themeMode=theme;Prefs.autoConnect=originalAuto
                act.finish()
            }
            runner.waitForIdleSync()
            for((store,snapshot) in stores) {
                val edit=store.edit().clear()
                for((key,value) in snapshot) when(value){
                    is String->edit.putString(key,value)
                    is Boolean->edit.putBoolean(key,value)
                    is Int->edit.putInt(key,value)
                    is Float->edit.putFloat(key,value)
                    is Long->edit.putLong(key,value)
                    is Set<*>->edit.putStringSet(key,value.filterIsInstance<String>().toSet())
                }
                edit.commit()
            }
            ui { Automation.refresh() }
            runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
                Bundle().apply { putString("stream",reports.joinToString("\n")) })
        }
    }
}
