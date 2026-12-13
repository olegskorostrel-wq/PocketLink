package com.pocketlink.app.qa

import android.app.*
import android.content.Intent
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File

object MirrorHelpQa {
    fun run(runner: Instrumentation, options: Bundle) {
        check(android.os.Build.MODEL.contains("sdk", true) || android.os.Build.FINGERPRINT.contains("generic")) { "Emulator only" }
        val ctx=runner.targetContext;Hub.init(ctx)
        val originalAuto=Prefs.autoConnect;val originalTheme=Prefs.themeMode;val originalModule=Modules.enabled(ctx,"mirror")
        Prefs.autoConnect=false;Prefs.themeMode=if(options.getString("theme")=="dark")"dark"else"light";Modules.setEnabled(ctx,"mirror",true)
        val folder=File(ctx.getExternalFilesDir(null),"mirror-help-qa-"+Prefs.themeMode).apply{mkdirs()}
        val reports=mutableListOf<String>()
        fun ui(f:()->Unit){var error:Throwable?=null;runner.runOnMainSync{try{f()}catch(e:Throwable){error=e}};error?.let{throw it}}
        fun test(name:String,f:()->Unit){try{f();reports+="PASS $name"}catch(e:Throwable){reports+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",reports.last()+"\n")})}
        fun labels(v:View):List<TextView> = (if(v is TextView)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{labels(v.getChildAt(it))}else emptyList())
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(350);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,name+".png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var page:MirrorHelpPage
        try{
            ui{Hub.disconnect()};runner.waitForIdleSync()
            ui{Hub.state=Hub.State.ONLINE;page=MirrorHelpPage(act);act.openUtility(page)}
            test("pending start cannot be overwritten by an older status-only reply"){
                ui{
                    labels(page.root).first{it.text.toString()=="Запустить экран и управление"}.performClick()
                    page.onHub("json",JSONObject().put("t","mirror.state").put("statusOnly",true).put("message","Старое состояние"))
                    check(labels(page.root).any{it.text.toString().startsWith("Проверяю подключение")})
                }
            }
            test("error and steps persist inside the page without a blocking dialog"){
                ui{
                    val message="Телефон не разрешил отладку.\nПК видит телефон, но доступ ещё не подтверждён.\nЧто сделать:\n1. Разблокируйте телефон.\n2. Подтвердите запрос доступа для своего ПК.\n3. Повторите запуск."
                    repeat(2){page.onHub("json",JSONObject().put("t","mirror.state").put("message",message))}
                    val label=labels(page.root).first{it.text.toString()==message};check(label.isShown&&label.isTextSelectable)
                };shot("unauthorized-help")
            }
            test("permission refusal explains PC consent separately from Android debugging"){
                ui{page.onHub("json",JSONObject().put("t","denied").put("what","commands"));check(labels(page.root).any{it.text.toString().contains("Отладку Android это разрешение не заменяет")})};shot("pc-permission-help")
            }
            test("connection loss does not claim that existing scrcpy stopped"){
                ui{Hub.state=Hub.State.OFF;page.onHub("state",null);check(labels(page.root).any{it.text.toString().contains("не подтверждает остановку")})}
            }
            test("missing PC reply shows bounded instructions and page lifecycle cancels its timer"){
                ui{
                    Hub.state=Hub.State.ONLINE
                    labels(page.root).first{it.text.toString()=="Запустить экран и управление"}.performClick()
                    val timeout=MirrorHelpPage::class.java.getDeclaredField("timeout").apply{isAccessible=true}.get(page) as Runnable
                    timeout.run();check(labels(page.root).any{it.text.toString().startsWith("ПК не прислал результат за 30 секунд")})
                    page.onHide();check(!MirrorHelpPage::class.java.getDeclaredField("waiting").apply{isAccessible=true}.getBoolean(page))
                };shot("no-pc-reply")
            }
        }finally{ui{page.onHide();Hub.disconnect();Prefs.autoConnect=originalAuto;Prefs.themeMode=originalTheme;Modules.setEnabled(ctx,"mirror",originalModule);act.finish()}}
        File(folder,"report.txt").writeText(reports.joinToString("\n"))
        runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",reports.joinToString("\n"))})
    }
}
