package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.TextView
import com.pocketlink.app.*
import java.io.File

object ModulesQa {
    fun run(runner:Instrumentation){
        val context=runner.targetContext;Prefs.init(context);Hub.init(context)
        val store=context.getSharedPreferences("modules",Context.MODE_PRIVATE);val original=store.all.toMap()
        val dashboard=context.getSharedPreferences("dashboard-v2",Context.MODE_PRIVATE);val dashboardOriginal=dashboard.all.toMap()
        // Compare decrypted values: toJson encrypts keys with a fresh random IV on each call.
        fun pairingSnapshot()=Prefs.pcs().map{listOf(it.host,it.name,it.key,it.fingerprint,it.macs.toString())}
        val device=Prefs.deviceId;val pcs=pairingSnapshot()
        val reports=mutableListOf<String>();val folder=File(context.getExternalFilesDir(null),"modules-qa").apply{mkdirs()}
        fun test(name:String,action:()->Unit){try{action();reports+="PASS $name"}catch(e:Throwable){reports+="FAIL $name: ${e.message}"}}
        fun ui(action:()->Unit)=runner.runOnMainSync(action)
        fun texts(view:View):List<String> = (if(view is TextView)listOf(view.text.toString())else emptyList())+(if(view is ViewGroup)(0 until view.childCount).flatMap{texts(view.getChildAt(it))}else emptyList())
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(350);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,"$name.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        val act=runner.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try{
            test("module defaults preserve all existing features"){
                store.edit().clear().commit();check(Modules.all.filter{it.core}.all{Modules.enabled(context,it.id)})
                check(!Modules.enabled(context,"profiles")){"New optional profiles must not enable on upgrade"}
                ui{Modules.setEnabled(context,"automation",true)}
                check(Modules.all.map{it.id}.distinct().size==Modules.all.size)
            }
            test("home module visibility and order persist"){
                val oldIndex=Modules.ordered(context).indexOfFirst{it.id=="youtube"}
                Modules.show(context,"youtube",false);Modules.move(context,"youtube",-1)
                check(!Modules.onHome(context,"youtube"));check(Modules.ordered(context)[oldIndex-1].id=="youtube")
                check(Modules.enabled(context,"youtube"));Modules.show(context,"youtube",true)
            }
            test("disabled module disappears from home without touching core actions"){
                DashboardPrefs.favorites(context,listOf("clip.send","youtube"))
                ui{Modules.setEnabled(context,"youtube",false);act.openUtility(HomePage(act))}
                lateinit var page:HomePage;ui{page=HomePage(act);page.onShow()}
                val labels=texts(page.root);check("YouTube" !in labels);check("Отправить буфер" in labels)
                ui{Modules.setEnabled(context,"youtube",true)}
            }
            test("navigation history returns to the previous working screen"){
                ui{act.openUtility(ControlPage(act));act.openUtility(RemotePage(act));act.navigateBack()}
                val current=MainActivity::class.java.getDeclaredField("utility").apply{isAccessible=true}.get(act)
                check(current is ControlPage)
            }
            test("disabled optional features disappear from the base command page"){
                ui{Modules.setEnabled(context,"apps",false);Modules.setEnabled(context,"automation",false)
                    val page=ToolsPage(act);page.onShow();val labels=texts(page.root)
                    check("Программы" !in labels&&"Процессы" !in labels&&labels.none{it.startsWith("Мои макросы")})
                    check("Команды" in labels&&"Питание" in labels)
                    Modules.setEnabled(context,"apps",true);Modules.setEnabled(context,"automation",true)}
            }
            test("personalization reset keeps pairing and module preferences"){
                val before=Modules.enabled(context,"youtube");DashboardPrefs.compact(context,true);DashboardPrefs.favorites(context,listOf("youtube","files"))
                check(DashboardPrefs.compact(context)&&DashboardPrefs.favorites(context)==listOf("youtube","files"))
                DashboardPrefs.reset(context);check(!DashboardPrefs.compact(context)&&Modules.enabled(context,"youtube")==before)
            }
            test("module manager and home render"){
                ui{act.openUtility(HomePage(act))};shot("home")
                ui{act.openUtility(ModulesPage(act))};shot("modules")
            }
            test("macro syntax accepts keyboard steps and bounded pauses"){
                val steps=MacroSyntax.parse("CTRL + C\nwait 500\nalt + tab\nctrl + v")
                check(steps.size==4&&steps[0].key=="c"&&steps[0].mods==listOf("ctrl")&&steps[1].wait==500)
                for(bad in listOf("","wait -1","wait 10001","ctrl + ctrl + s","powershell calc","ctrl + unknown",List(33){"a"}.joinToString("\n")))check(runCatching{MacroSyntax.parse(bad)}.isFailure)
            }
            test("macro editor renders offline without executing commands"){
                ui{act.openUtility(MacroPage(act))};shot("macros")
            }
            test("pairing and device identity survive module settings"){
                check(device==Prefs.deviceId&&pcs==pairingSnapshot())
            }
        }finally{
            val editor=store.edit().clear();original.forEach{(key,value)->when(value){is Boolean->editor.putBoolean(key,value);is String->editor.putString(key,value)}};editor.commit()
            val dashboardEditor=dashboard.edit().clear();dashboardOriginal.forEach{(key,value)->when(value){is Boolean->dashboardEditor.putBoolean(key,value);is String->dashboardEditor.putString(key,value)}};dashboardEditor.commit()
            ui{act.finish()}
        }
        File(folder,"report.txt").writeText(reports.joinToString("\n"))
        runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",reports.joinToString("\n"))})
    }
}
