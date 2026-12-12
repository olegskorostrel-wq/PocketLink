package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import com.pocketlink.app.Hub
import com.pocketlink.app.MainActivity
import com.pocketlink.app.MicrophonePage
import com.pocketlink.app.PhoneMicrophoneService
import com.pocketlink.app.Prefs
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object MicrophoneUiQa {
    fun run(runner: Instrumentation, options: Bundle) {
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic"))
        val ctx=runner.targetContext
        val accessibility = runner.uiAutomation.serviceInfo
        accessibility.flags = accessibility.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        runner.uiAutomation.serviceInfo = accessibility
        Hub.init(ctx)
        val folder=File(ctx.getExternalFilesDir(null),"microphone-ui-qa").apply{mkdirs()}
        val oldAuto=Prefs.autoConnect
        Prefs.autoConnect=false
        val messages=LinkedBlockingQueue<JSONObject>()
        val observer=object: Hub.Observer {
            override fun onHub(ev:String,data:Any?){
                if(ev=="json"&&data is JSONObject&&data.optString("t")=="qa.microphone.stats")messages.offer(data)
            }
        }
        val report=mutableListOf<String>()
        val pregranted=options.getString("pregranted")=="true"
        val intent=Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val act=runner.startActivitySync(intent) as MainActivity
        fun ui(f:()->Unit){
            var failure:Throwable?=null
            runner.runOnMainSync{try{f()}catch(e:Throwable){failure=e}}
            failure?.let{throw it}
        }
        fun waitFor(label:String,f:()->Boolean) {
            val until=SystemClock.elapsedRealtime()+12000
            while(!f()){check(SystemClock.elapsedRealtime()<until){"Timed out: "+label};Thread.sleep(120)}
        }
        fun stats():JSONObject {
            messages.clear()
            ui{Hub.send("qa.microphone.stats")}
            return messages.poll(4,TimeUnit.SECONDS)?:error("Missing isolated Windows microphone stats")
        }
        fun labels(v:View):List<TextView> =
            (if(v is TextView)listOf(v)else emptyList())+
                (if(v is ViewGroup)(0 until v.childCount).flatMap{labels(v.getChildAt(it))}else emptyList())
        fun shot(name:String) {
            runner.waitForIdleSync()
            Thread.sleep(450)
            runner.uiAutomation.takeScreenshot()?.let{b->
                File(folder,name+".png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                b.recycle()
            }
        }
        fun test(name:String, f:()->Unit) {
            try { f();report+="PASS "+name } catch(e:Throwable){report+="FAIL "+name+" — "+e.message}
            runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})
        }
        fun permissionButton(id:String, vararg labels:String) {
            var button: AccessibilityNodeInfo? = null
            waitFor(id) {
                val root = runner.uiAutomation.rootInActiveWindow
                button = root?.findAccessibilityNodeInfosByViewId("com.google.android.permissioncontroller:id/" + id)?.firstOrNull()
                    ?: labels.firstNotNullOfOrNull { text ->
                        root?.findAccessibilityNodeInfosByText(text)?.firstOrNull { it.isClickable && it.text?.toString() == text }
                    }
                button != null
            }
            check(button!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            runner.waitForIdleSync()
        }
        lateinit var page:MicrophonePage
        fun open(){ui{page=MicrophonePage(act);act.openUtility(page)};runner.waitForIdleSync()}
        fun toggle(text:String){
            waitFor(text) {
                var button = false
                ui { button = labels(page.root).any { it.text.toString() == text } }
                button
            }
            ui{labels(page.root).first{it.text.toString()==text}.performClick()}
        }
        try {
            ui{
                Hub.observe(observer)
                Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else options.getString("pairing"))
            }
            waitFor("isolated PC online"){Hub.state==Hub.State.ONLINE&&Hub.can("microphone")}
            check(!stats().optBoolean("running"))
            open()
            if(!pregranted)test("Android microphone permission denial leaves Windows output closed") {
                toggle("Включить микрофон")
                permissionButton("permission_deny_button", "Don't allow", "Don’t allow", "Не разрешать")
                waitFor("denial shown on the microphone page") {
                    var visible = false
                    ui { visible = labels(page.root).any { it.text.toString().startsWith("Android не разрешил запись") } }
                    visible
                }
                check(!PhoneMicrophoneService.status.active&&!stats().optBoolean("running"))
                shot("permission-denied")
            }
            test("Start button captures real emulator PCM into Windows VB-CABLE") {
                val before=stats().getLong("bytes")
                toggle("Включить микрофон")
                if(!pregranted)permissionButton("permission_allow_foreground_only_button", "While using the app")
                waitFor("real Android capture begins"){PhoneMicrophoneService.status.level!=null&&stats().getLong("bytes")>before+9600}
                check(stats().optBoolean("running"))
                shot("microphone-recording")
            }
            test("Continuous recording survives leaving the microphone page and going to the Android home screen") {
                check(PhoneMicrophoneService.status.active)
                runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                val before=stats().getLong("bytes")
                runner.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                Thread.sleep(1800)
                val after=stats().getLong("bytes")
                check(after-before>20000){"Audio capture stopped when app went to background"}
            }
            test("Notification stops Android recording and closes the real Windows audio endpoint") {
                val manager=ctx.getSystemService(NotificationManager::class.java)
                try {
                    val notification=manager.activeNotifications.first { it.id==24&&it.notification.channelId=="phone-microphone" }.notification
                    notification.actions.first { it.title.toString()=="Остановить" }.actionIntent.send()
                    waitFor("notification stop reaches Windows"){!PhoneMicrophoneService.status.active&&!stats().optBoolean("running")}
                    waitFor("notification removed") { manager.activeNotifications.none { it.id==24&&it.notification.channelId=="phone-microphone" } }
                } finally {
                    ui { PhoneMicrophoneService.stop(act) }
                    waitFor("capture cleaned up") { !stats().optBoolean("running") }
                }
            }
            test("Hold mode transfers microphone PCM only until release") {
                ui{act.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))}
                runner.waitForIdleSync()
                open()
                val before=stats().getLong("bytes")
                fun touch(action:Int){
                    ui{
                        val v=labels(page.root).first{it.text.toString()=="Удерживай, чтобы говорить"}
                        val time=SystemClock.uptimeMillis()
                        val event=MotionEvent.obtain(time,time,action,5f,5f,0)
                        v.dispatchTouchEvent(event)
                        event.recycle()
                    }
                }
                touch(MotionEvent.ACTION_DOWN)
                waitFor("hold capture"){stats().getLong("bytes")>before+5000}
                touch(MotionEvent.ACTION_UP)
                waitFor("hold stop"){!PhoneMicrophoneService.status.active&&!stats().optBoolean("running")}
            }
            test("Disconnect stops recording and a new connection starts with the mic off") {
                val before=stats().getLong("bytes")
                toggle("Включить микрофон")
                waitFor("capture before disconnect"){stats().getLong("bytes")>before+5000}
                ui{Hub.disconnect()}
                waitFor("recording stopped on disconnect"){Hub.state==Hub.State.OFF&&!PhoneMicrophoneService.status.active}
                ui{Hub.connect("127.0.0.1",null)}
                waitFor("reconnect"){Hub.state==Hub.State.ONLINE}
                check(!stats().optBoolean("running"))
            }
        }catch(e:Throwable){report+="FAIL setup — "+e.message}
        finally{
            ui{
                PhoneMicrophoneService.stop(act)
                Hub.unobserve(observer)
                Hub.disconnect()
                Prefs.autoConnect=oldAuto
                act.finish()
            }
        }
        File(folder,"report.txt").writeText(report.joinToString("\n"))
        runner.finish(if(report.size==(if(pregranted)5 else 6)&&report.none{it.startsWith("FAIL")})Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply{putString("stream",report.joinToString("\n")+"\n")})
    }
}
