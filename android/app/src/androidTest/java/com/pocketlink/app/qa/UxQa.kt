package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.graphics.*
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import java.io.File

/** Captures the real app. Inventory distinguishes visible controls from executed operations. */
object UxQa {
    fun run(runner:Instrumentation,options:Bundle){
        val folder=File(runner.targetContext.getExternalFilesDir(null),"ux-"+options.getString("stage","before")).apply{mkdirs()}
        val screens=mutableListOf<File>();val report=StringBuilder();val failures=mutableListOf<String>()
        val act=runner.startActivitySync(Intent(runner.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun ui(action:()->Unit)=runner.runOnMainSync(action)
        fun tree(v:View,depth:Int=0):String{
            val rect=Rect();val visible=v.getGlobalVisibleRect(rect)
            val text=if(v is TextView)v.text.toString().replace('\n',' ').take(180)else ""
            return " ".repeat(depth)+v.javaClass.simpleName+" visible=$visible enabled=${v.isEnabled} clickable=${v.isClickable} bounds=$rect text=$text desc=${v.contentDescription?:""}\n"+
                if(v is ViewGroup)(0 until v.childCount).joinToString(""){tree(v.getChildAt(it),depth+1)}else ""
        }
        fun shot(name:String,root:View?=null){
            runner.waitForIdleSync();Thread.sleep(300)
            runner.uiAutomation.takeScreenshot()?.let{b->val f=File(folder,"${screens.size.toString().padStart(3,'0')}-$name.png");f.outputStream().use{b.compress(Bitmap.CompressFormat.PNG,100,it)};b.recycle();screens+=f}
            ui{File(folder,"$name-tree.txt").writeText(tree(root?:act.window.decorView))}
            report.appendLine("CAPTURE $name");runner.sendStatus(0,Bundle().apply{putString("stream","CAPTURE $name\n")})
        }
        val factories=linkedMapOf<String,(MainActivity)->Page>(
            "navigation-control" to {ControlPage(it)},"navigation-modules" to {ModuleHubPage(it)},"navigation-scenarios" to {ScenarioHubPage(it)},"dashboard-editor" to {DashboardEditorPage(it)},
            "automation" to {ScenarioPage(it)},"home" to {HomePage(it)},"remote-keyboard" to {RemotePage(it).apply{openSection(0)}},"remote-media" to {RemotePage(it).apply{openSection(1)}},"presenter" to {RemotePage(it).apply{openSection(2)}},
            "commands" to {ToolsPage(it)},"apps" to {ToolsPage(it).apply{openSection(1)}},"processes" to {ToolsPage(it).apply{openSection(2)}},"power" to {ToolsPage(it).apply{openSection(3)}},
            "files" to {FilesPage(it)},"transfers" to {FilesPage(it).apply{openTransfers()}},"screen" to {ScreenPage(it)},"youtube" to {YouTubePage(it)},"mixer" to {MixerPage(it)},"desktop" to {DesktopPage(it)},
            "camera" to {WebcamPage(it)},"microphone" to {MicrophonePage(it)},"bluetooth" to {BluetoothPage(it)},"mirror" to {MirrorHelpPage(it)},"macros" to {MacroPage(it)},"modules" to {ModulesPage(it)},
            "shortcuts" to {ShortcutCatalogPage(it,{emptyList()},{})},"search" to {FunctionDirectoryPage(it)},"updates" to {UpdatesPage(it)},"settings" to {DevicePage(it)})
        try{
            val targets=if(options.getString("quick")=="true")factories.filterKeys{it.startsWith("navigation")||it in listOf("home","dashboard-editor","files","remote-keyboard","bluetooth","youtube","search","automation")}else factories
            for(online in if(options.getString("offline")=="true")listOf(false)else listOf(false,true)){
                if(online){
                    val pairing=options.getString("pairing")?:throw IllegalStateException("No isolated QA pairing")
                    ui{Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else pairing)};val deadline=System.currentTimeMillis()+25000
                    while(Hub.state!=Hub.State.ONLINE&&System.currentTimeMillis()<deadline)Thread.sleep(100)
                    check(Hub.state==Hub.State.ONLINE){"QA host offline"}
                }else ui{Hub.disconnect()}
                for((name,factory)in targets){try{
                    lateinit var page:Page;ui{page=factory(act);act.openUtility(page)}
                    if(online)Thread.sleep(250)
                    shot((if(online)"online-"else"offline-")+name)
                    if(name=="automation"){
                        fun controls(v:View):List<TextView> = (if(v is TextView)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{controls(v.getChildAt(it))}else emptyList())
                        ui{controls(page.root).firstOrNull{it.text.toString()=="Создать сценарий"}?.performClick()};shot("scenario-editor")
                    }
                    if(name=="search"){
                        fun inputs(view:View):List<EditText> = (if(view is EditText)listOf(view)else emptyList())+(if(view is ViewGroup)(0 until view.childCount).flatMap{inputs(view.getChildAt(it))}else emptyList())
                        ui{inputs(page.root).firstOrNull()?.let{it.requestFocus();it.setText("устройство воспроизведения");(act.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(it,0)}}
                        Thread.sleep(500);ui{check(tree(page.root).contains("Звук и устройства воспроизведения")){"Playback-device search has no mixer result"}};shot((if(online)"online-"else"offline-")+name+"-keyboard");runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    }
                    if(page.hasSettings){ui{page.openSettings()};shot((if(online)"online-"else"offline-")+name+"-options");runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)}
                }catch(e:Throwable){failures+="$name/$online: ${e.message}"}}
            }
            val nearby=runner.startActivitySync(Intent(act,NearbyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            shot("nearby-idle",nearby.window.decorView);ui{nearby.finish()}
            for((index,chunk)in screens.chunked(6).withIndex()){
                val sheet=Bitmap.createBitmap(900,1130,Bitmap.Config.ARGB_8888);val canvas=Canvas(sheet);canvas.drawColor(Color.rgb(226,228,234));val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=14f}
                chunk.forEachIndexed{i,file->val image=BitmapFactory.decodeFile(file.path);val x=(i%3)*300;val y=(i/3)*565
                    canvas.drawText(file.name.take(36),x+5f,y+20f,paint);val scale=minOf(290f/image.width,520f/image.height);val w=(image.width*scale).toInt();val h=(image.height*scale).toInt();canvas.drawBitmap(image,null,Rect(x+5,y+30,x+5+w,y+30+h),null);image.recycle()}
                File(folder,"sheet-${index.toString().padStart(2,'0')}.png").outputStream().use{sheet.compress(Bitmap.CompressFormat.PNG,100,it)};sheet.recycle()
            }
        }catch(e:Throwable){failures+=e.toString()}finally{ui{act.finish()}}
        report.appendLine("Controls inventoried; captures do not prove every control was executed. Camera, native audio, ADB/radio and dangerous operations need dedicated checks.")
        failures.forEach{report.appendLine("FAIL $it")};File(folder,"coverage.txt").writeText(report.toString())
        runner.finish(if(failures.isEmpty())Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply{putString("stream",report.toString())})
    }
}
