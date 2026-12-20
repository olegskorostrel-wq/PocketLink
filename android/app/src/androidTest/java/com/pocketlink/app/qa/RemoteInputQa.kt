package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Synthetic link on emulator only. Typed data never leaves the test process. */
object RemoteInputQa {
    fun run(runner: Instrumentation) {
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic"))
        val ctx=runner.targetContext
        Hub.init(ctx)
        val out=File(ctx.getExternalFilesDir(null),"input-qa").apply{mkdirs()}
        val report=mutableListOf<String>()
        fun assertThat(pass:Boolean, label:String){check(pass){label};report+="PASS $label"}
        fun ui(f:()->Unit){
            var error:Throwable?=null
            runner.runOnMainSync{try{f()}catch(e:Throwable){error=e}}
            error?.let{throw it}
        }
        fun views(v:View):List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap{views(v.getChildAt(it))}else emptyList()
        fun shot(name:String) {
            runner.waitForIdleSync()
            Thread.sleep(1800)
            runner.uiAutomation.takeScreenshot()?.let { b->File(out,"$name.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle() }
        }
        val auto=Prefs.autoConnect
        val control=Prefs.screenControl
        val automatic=Prefs.screenAutoKeyboard
        Prefs.autoConnect=false
        val wire=ByteArrayOutputStream()
        val pc=PcConnection(object:PcConnection.Listener{
            override fun onConnected(host:String){}
            override fun onDisconnected(reason:String){}
            override fun onAuthFailed(reason:Int){}
            override fun onClipboard(text:String){}
            override fun onJson(msg:JSONObject){}
            override fun onScreen(jpeg:ByteArray){}
            override fun onTransfer(t:Transfer){}
            override fun openIncomingFile(name:String,size:Long):IncomingTarget?=null
        })
        fun traffic()=wire.toString("UTF-8")
        try {
            val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            runner.waitForIdleSync()
            lateinit var page:ScreenPage
            lateinit var screen:PcScreenView
            lateinit var keyboard:ScreenKeyboard
            fun reply(id:Long)=page.onHub("json",JSONObject().put("t","screen.editor").put("focusId",id))
            fun click()=screen.onTap!!.invoke(.45f,.52f,0)
            fun ticket()=page.javaClass.getDeclaredField("tapId").apply{isAccessible=true}.getLong(page)
            val allow=Hub.allow
            try {
                ui{
                    check(Hub.conn==null)
                    pc.javaClass.getDeclaredField("out").apply{isAccessible=true}.set(pc,wire)
                pc.javaClass.getDeclaredField("isConnected").apply{isAccessible=true}.setBoolean(pc,true)
                    pc.javaClass.getDeclaredField("viaRelay").apply{isAccessible=true}.setBoolean(pc,true)
                    Hub.conn=pc; Hub.state=Hub.State.ONLINE
                    act.onHub("state",null)
                    Hub.allow=JSONObject().put("screen",true).put("keyboard",true)
                    Prefs.screenControl=true;Prefs.screenAutoKeyboard=true
                    page=ScreenPage(act); act.openUtility(page)
                    val children=views(page.root)
                    screen=children.filterIsInstance<PcScreenView>().first()
                    keyboard=children.filterIsInstance<ScreenKeyboard>().first()
                    children.filterIsInstance<TextView>().first{it.text.toString()=="Старт"}.performClick()
                    val bitmap=android.graphics.Bitmap.createBitmap(1280,720,android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas=android.graphics.Canvas(bitmap)
                    val paint=android.graphics.Paint().apply{color=0xff252735.toInt()}
                    canvas.drawColor(0xff14151e.toInt());canvas.drawRoundRect(230f,305f,1050f,425f,18f,18f,paint)
                    paint.textSize=36f;paint.color=0xffdfd9fb.toInt()
                    canvas.drawText("Тестовое поле ввода",265f,378f,paint)
                    val frame=ByteArrayOutputStream()
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,80,frame);bitmap.recycle()
                    val bytes=frame.toByteArray()
                    page.onHub("screen",bytes)
                    val repeat=object:Runnable{
                        var remaining=14
                        override fun run(){if(screen.isAttachedToWindow && remaining-->0){page.onHub("screen",bytes);screen.postDelayed(this,800)}}
                    }
                    screen.postDelayed(repeat,800)
                }
                runner.waitForIdleSync()
                Thread.sleep(700)
                runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Got it")
                    ?.firstOrNull{it.packageName=="com.android.systemui" || it.packageName=="android"}
                    ?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                shot("Screen")
                assertThat(traffic().contains("budgetKiB"),"relay budget negotiated")
                ui{
                    check(act.hasWindowFocus()){"System overlay has focus"}
                    click();val first=ticket();click();val second=ticket()
                    reply(first)
                    assertThat(first>0 && second!=first && !keyboard.isShown,"stale reply ignored")
                    reply(second)
                }
                shot("Keyboard")
                runner.waitForIdleSync()
                ui {
                    assertThat(keyboard.isShown&&keyboard.hasFocus(),"keyboard strip after matching hint")
                    assertThat(act.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime()),"system keyboard visible")
                    val input=keyboard.javaClass.getDeclaredField("current").apply{isAccessible=true}.get(keyboard) as android.view.inputmethod.InputConnection
                    check(input.setComposingText("черновик",1)){"composing failed"}
                    check(input.setComposingText("Привет🌍",1))
                    check(input.deleteSurroundingTextInCodePoints(1,0))
                    assertThat(keyboard.text.toString()=="Привет","backspace in Russian draft preserves Unicode characters")
                    check(input.setComposingText("Привет🌍",1))
                    check(input.deleteSurroundingText(2,0))
                    assertThat(keyboard.text.toString()=="Привет","UTF-16 deletion preserves the preceding letter")
                    assertThat(!input.commitText("т".repeat(4097),1) && keyboard.text.toString()=="Привет","oversize paste keeps active composition")
                val online=pc.javaClass.getDeclaredField("isConnected").apply{isAccessible=true}
                online.setBoolean(pc,false)
                try {
                    assertThat(!input.performEditorAction(EditorInfo.IME_ACTION_DONE) && keyboard.text.toString()=="Привет","failed commit preserves composition and blocks Enter")
                } finally { online.setBoolean(pc,true) }
                check(input.commitText("Привет",1)){"commit failed"}
                    check(input.deleteSurroundingText(1,0)){"delete failed"}
                    input.performEditorAction(EditorInfo.IME_ACTION_DONE)
                    page.hideKeyboard()
                    assertThat(!input.commitText("запоздалый",1),"dismissed IME rejects late text")
                    Prefs.screenAutoKeyboard=false;click()
                    assertThat(ticket()==0L,"auto keyboard can be disabled")
                    views(page.root).first{it.contentDescription=="Показать клавиатуру ПК"}.performClick()
                    assertThat(keyboard.isShown,"manual fallback")
                    Hub.allow.put("keyboard",false);page.onHub("status",null)
                    assertThat(!keyboard.isShown,"permission revoked")
                    Prefs.screenControl=false;click()
                    assertThat(ticket()==0L && !keyboard.isShown,"view only")
                }
                Thread.sleep(400)
                val sent=traffic()
                assertThat(InternetPolicy.choices.map{it.fileKiB}==listOf(256,1024,2048),"three internet profiles")
                assertThat(sent.contains("Привет")&&!sent.contains("черновик")&&!sent.contains("запоздалый")&&sent.contains("backspace")&&sent.contains("enter"),"committed Unicode and editing keys only")
                assertThat(InternetPolicy.retry(2,429,0)>=60000 && InternetPolicy.retry(9,0,0)==60000L && InternetPolicy.intervalNs(448*1024,448)==1000000000L,"relay cooldown and camera budget")
                val levels=listOf(0,1,80,327,328,16384,32768).map{PhoneMicrophoneService.meter(it)}
                assertThat(levels.first()==0 && levels[1]>0 && levels.last()==100 &&
                    levels.zipWithNext().all { (a,b) -> a<=b },"quiet microphone input distinct from silence")
                Thread.sleep(4200) // Both deliberately rejected commits have displayed their messages.
            lateinit var folder:FilesPage
                lateinit var search:android.widget.EditText
                fun openFolder(path:String):String {
                    FilesPage::class.java.getDeclaredMethod("list",String::class.java).apply{isAccessible=true}.invoke(folder,path)
                    return FilesPage::class.java.getDeclaredField("listRequest").apply{isAccessible=true}.get(folder).toString()
                }
                fun label(value:String)=views(folder.root).filterIsInstance<TextView>().firstOrNull{it.text.toString()==value}
                ui {
                    Hub.allow.put("files",true)
                    folder=FilesPage(act)
                    act.openUtility(folder)
                    val entries=org.json.JSONArray()
                    for (i in 1..111) entries.put(JSONObject().put("n","Тестовый файл $i.bin").put("p","QA/$i").put("s",16777216L))
                    val stale=openFolder("QA")
                    val current=openFolder("QA")
                    folder.onHub("json",JSONObject().put("t","fs.list").put("path","QA").put("requestId",stale).put("items",entries))
                    assertThat(label("Тестовый файл 1.bin")==null,"out-of-order directory reply ignored")
                    folder.onHub("json",JSONObject().put("t","fs.list").put("path","QA").put("requestId",current).put("items",entries))
                    assertThat(label("Тестовый файл 1.bin")!=null && label("Тестовый файл 111.bin")==null,"first file page bounded")
                    label("Далее")!!.performClick()
                    assertThat(label("Тестовый файл 111.bin")!=null,"next page shows remaining files")
                    search=views(folder.root).filterIsInstance<android.widget.EditText>().first{it.hint=="Поиск в этой папке"}
                    search.requestFocus()
                    search.post{act.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(search,0)}
                    search.setText("файл 98.")
                }
                shot("FileSearch")
                ui {
                    val fields=views(folder.root).filterIsInstance<TextView>().filter{it.text.startsWith("Тестовый файл")}
                    assertThat(fields.size==1 && fields.single().text=="Тестовый файл 98.bin","111 files filtered, case-insensitive query")
                    val insets=act.window.decorView.rootWindowInsets
                    val point=IntArray(2)
                    fields.single().getLocationInWindow(point)
                    assertThat(insets.isVisible(android.view.WindowInsets.Type.ime()) && fields.single().isShown &&
                        point[1]+fields.single().height <= act.window.decorView.height-insets.getInsets(android.view.WindowInsets.Type.ime()).bottom &&
                        fields.single().getGlobalVisibleRect(android.graphics.Rect()),"result visible above IME")
                    search.setText("нет такого файла")
                }
                Thread.sleep(400)
                ui {
                    assertThat(views(folder.root).filterIsInstance<TextView>().any{it.text=="В этой папке совпадений нет"},"no results message")
                    openFolder("QA2")
                    folder.onHub("json",JSONObject().put("t","fs.list").put("path","QA2").put("parent","QA"))
                    assertThat(search.text.isEmpty(),"query cleared after folder change")
                    assertThat(folder.goUp(),"back requests parent directory")
                    val entries=org.json.JSONArray().put(JSONObject().put("n","Старый ПК.bin").put("p","QA/1").put("s",4096L))
                    folder.onHub("json",JSONObject().put("t","fs.list").put("path","QA").put("items",entries))
                    assertThat(label("Старый ПК.bin")!=null,"legacy Windows directory response supported")
                    folder.openTransfers()
                    Hub.state=Hub.State.OFF
                    folder.onHub("state",null)
                    assertThat(label("Старый ПК.bin")==null,"hidden file list cleared after disconnect")
                }
            }finally{ui{act.finish();Hub.state=Hub.State.OFF;Hub.conn=null;Hub.allow=allow}}
        }catch(e:Throwable){report+="FAIL "+e.javaClass.simpleName+" "+e.message?.take(170)}
        finally{pc.disconnect();Prefs.autoConnect=auto;Prefs.screenControl=control;Prefs.screenAutoKeyboard=automatic}
        File(out,"report.txt").writeText(report.joinToString("\n"))
        runner.finish(if(report.none{it.startsWith("FAIL")})Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply{putString("stream",report.joinToString("\n"))})
    }
}
