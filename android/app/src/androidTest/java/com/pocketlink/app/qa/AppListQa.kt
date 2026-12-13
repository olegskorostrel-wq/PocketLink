package com.pocketlink.app.qa

import android.app.*
import android.content.Intent
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object AppListQa {
    fun run(runner:Instrumentation){
        val context=runner.targetContext;Hub.init(context)
        val folder=File(context.getExternalFilesDir(null),"apps-qa").apply{mkdirs()};val reports=mutableListOf<String>()
        val received=LinkedBlockingQueue<JSONObject>()
        val observer=object:Hub.Observer{override fun onHub(ev:String,data:Any?){if(ev=="json"&&data is JSONObject&&data.optString("t")=="apps.list")received.offer(data)}}
        val act=runner.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun ui(action:()->Unit)=runner.runOnMainSync(action)
        fun test(name:String,action:()->Unit){try{action();reports+="PASS $name"}catch(e:Throwable){reports+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",reports.last()+"\n")})}
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(350);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,name+".png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        try{
            ui{Hub.observe(observer);Hub.connect("127.0.0.1",null)};val end=System.currentTimeMillis()+18000
            while(Hub.state!=Hub.State.ONLINE&&System.currentTimeMillis()<end)Thread.sleep(100)
            test("actual Windows application list excludes observed uninstall shortcuts over TLS"){
                check(Hub.state==Hub.State.ONLINE){"Dedicated QA host is offline"};ui{Hub.send("apps.get")}
                val list=received.poll(18,TimeUnit.SECONDS)?.getJSONArray("apps")?:error("No apps.list response")
                val names=(0 until list.length()).map{list.getJSONObject(it).getString("n")};check(names.isNotEmpty())
                check("Деинсталлировать Telegram" !in names&&"Деинсталлировать Caramba Switcher" !in names&&"Uninstall_QuickLook" !in names)
            }
            test("program screen and search render without launching any program"){
                lateinit var page:ToolsPage;ui{page=ToolsPage(act).apply{openSection(1)};act.openUtility(page)};runner.waitForIdleSync();Thread.sleep(700);shot("programs-filtered")
                fun fields(v:View):List<EditText> = (if(v is EditText)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{fields(v.getChildAt(it))}else emptyList())
                ui{fields(page.root).first{it.isShown}.setText("Telegram")};runner.waitForIdleSync()
                fun labels(v:View):List<TextView> = (if(v is TextView&&v.isShown)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{labels(v.getChildAt(it))}else emptyList())
                check(labels(page.root).any{it !is EditText&&it.text.toString()=="Telegram"}){"Program search did not display the real Telegram shortcut"}
                check(labels(page.root).none{it.text.toString()=="Ассистент транслирования игр"}){"Program search did not filter unrelated rows"}
                shot("program-search")
            }
        }finally{ui{Hub.unobserve(observer);Hub.disconnect();act.finish()}}
        File(folder,"report.txt").writeText(reports.joinToString("\n"));runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",reports.joinToString("\n"))})
    }
}
