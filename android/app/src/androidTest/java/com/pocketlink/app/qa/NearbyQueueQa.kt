package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.pocketlink.app.*
import java.io.File

/** Device queues, UI and stop behaviour. Never open a hotspot or connect to a phone. */
internal object NearbyQueueQa {
    fun run(runner: Instrumentation, options: Bundle) {
        val ctx=runner.targetContext
        check(ctx.packageName=="com.pocketlink.app.qa1220.controls" && android.os.Build.MODEL.contains("sdk",true))
        val key=options.getString("artifacts","queue")
        check(key.matches(Regex("[a-z0-9-]+")))
        val folder=File(ctx.getExternalFilesDir(null),key).apply { mkdirs() }
        val report=mutableListOf<String>()
        val first="c".repeat(64)
        val second="d".repeat(64)
        val storage=UploadOutbox(ctx,"nearby-outbox")
        check(storage.load().isEmpty()) { "Expected empty isolated queue" }
        val created=mutableListOf<String>()
        fun store(name:String,fp:String,size:Int=1024) {
            created += storage.enqueue(name,fp){ByteArray(size){it.toByte()}.inputStream()}.id
        }
        fun ui(block:()->Unit) {
            var failure:Throwable?=null
            runner.runOnMainSync { try { block() } catch(e:Throwable) { failure=e } }
            failure?.let { throw it }
        }
        fun test(label:String,block:()->Unit) {
            val result=runCatching { block(); "PASS $label" }.getOrElse { e ->
                val at=e.stackTrace.firstOrNull { it.fileName=="NearbyQueueQa.kt" }?.lineNumber
                "FAIL $label ($at) ${e.javaClass.simpleName} ${e.message?.take(72)}"
            }
            report+=result
            runner.sendStatus(0,Bundle().apply { putString("stream",result+"\n") })
        }
        fun stable(ms:Long=280){ runner.waitForIdleSync();Thread.sleep(ms);runner.waitForIdleSync() }
        fun shot(name:String) {
            stable()
            val image=requireNotNull(runner.uiAutomation.takeScreenshot())
            try { File(folder,"$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) } }
            finally { image.recycle() }
        }
        fun children(v:View):List<View> = if(v.visibility != View.VISIBLE) emptyList() else listOf(v)+
            if (v is ViewGroup) (0 until v.childCount).flatMap { children(v.getChildAt(it)) } else emptyList()
        fun buttons(v:View)=children(v).filterIsInstance<TextView>()
        val fields=NearbyTransfer::class.java
        fun field(name:String,value:Any?)=fields.getDeclaredField(name).apply { isAccessible=true }.set(NearbyTransfer,value)
        val invite=NearbyTransfer.Invite("Планшет в гостиной","test","test-password",listOf("192.168.1.1"),48201,first,"b".repeat(64))
        val inbox=NearbyInbox(File(ctx.filesDir,"nearby-inbox"))
        val partials=listOf("Поездка.mp4","Скан задания.pdf","Готовый документ.txt").map {
            NearbyProtocol.Entry(java.util.UUID.randomUUID().toString().replace("-",""),it,390000,"3".repeat(64))
        }
        var activity:NearbyActivity?=null
        try {
            store("Видео с первого телефона.mp4",first,12345)
            store("Заметка.txt",first,63)
            store("Отдельное фото второго телефона.jpg",second,14235)
            partials.forEachIndexed { index,e ->
                check(inbox.prepare(e)==0L)
                if(index==2)inbox.complete(e) else inbox.part(e).writeBytes(ByteArray((index+1)*65536))
            }
            Hub.init(ctx)
            SetupState.finish(ctx)
            Prefs.autoConnect=false
            Prefs.themeMode=if(options.getString("theme")=="dark") "dark" else "light"
            NearbyTransfer.init(ctx)
            check(NearbyTransfer.recipient==null && !NearbyTransfer.busy)
            val act=runner.startActivitySync(Intent(ctx,NearbyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NearbyActivity
            activity=act
            val root=act.window.decorView
            fun labels()=buttons(root).map{it.text.toString()}
            fun refresh()=act.javaClass.getDeclaredMethod("render").apply { isAccessible=true }.invoke(act)
            fun clearButton()=buttons(root).first { it.text=="Очистить очередь отправки" }
            fun show(v:View) { v.requestRectangleOnScreen(android.graphics.Rect(0,0,v.width,v.height),true) }
            fun confirm() {
                val window=android.view.inspector.WindowInspector.getGlobalWindowViews().first { it !== root && it.hasWindowFocus() }
                check(buttons(window).first { it.text.toString().equals("Очистить",true) }.performClick())
            }
            stable(600)
            test("idle screen has no inactive progress or unbound retry action") {
                ui { check(labels().none { it=="Продолжить очередь" || it=="Файлы ещё не выбраны" || it=="Остановить сеанс" }) }
            }
            shot("nearby-queue-idle")
            test("saved files are grouped by recipient even when offline") {
                ui { val text=labels().joinToString();check(first.take(12) in text && second.take(12) in text) }
            }
            test("a retry without an active recipient explains how to reconnect") {
                ui {
                    NearbyTransfer.retry()
                    check(NearbyTransfer.status.contains("QR") && !NearbyTransfer.busy)
                }
            }
            ui { field("recipient",invite);field("status","Подключитесь к сети получателя");refresh() }
            stable()
            test("no file picker can be opened when Wi-Fi is not ready") {
                ui {
                    check(buttons(root).none { it.text=="Выбрать файлы" && it.isEnabled })
                    check(buttons(root).none { it.text=="Продолжить очередь" && it.isEnabled })
                }
            }
            test("a stale picker result is rejected after a change of phone") {
                ui { check(!NearbyTransfer.send(listOf(android.net.Uri.EMPTY),second) && !NearbyTransfer.sending) }
                check(storage.load().size==3)
            }
            // Only a UI fixture. No sockets or requests are opened on this Network.
            val connectivity=ctx.getSystemService(android.net.ConnectivityManager::class.java)
            val net=checkNotNull(connectivity.activeNetwork)
            ui { field("network",net);field("status","Выберите файлы");refresh() }
            stable()
            test("only the chosen phone has a matching retry choice") {
                ui { check(labels().count { it=="Продолжить очередь" }==1 && labels().any { "Заметка.txt" in it }) }
            }
            test("stopping releases the old recipient and keeps staged files") {
                ui { NearbyTransfer.stop() }
                stable()
                check(NearbyTransfer.recipient==null && storage.load().size==3 && !NearbyTransfer.busy)
            }
            ui { field("recipient",invite);field("network",net);field("status","Выберите файлы");refresh() }
            stable()
            ui { show(clearButton()) }
            shot("nearby-queue-connected")
            ui { clearButton().performClick() }
            shot("nearby-queue-confirm")
            store("Поздняя копия.pdf",first,201)
            val late=created.last()
            ui { confirm() }
            stable(550)
            test("clearing the first phone never removes the second phone's copy") {
                val left=storage.load()
                check(left.single{it.fingerprint==second}.file.length()==14235L)
            }
            test("confirmation only removes the shown copies, not a later file for the same phone") {
                val same=storage.load().filter { it.fingerprint==first }
                check(same.single().id==late && same.single().size==201L)
            }
            ui { NearbyTransfer.clearQueue(first,setOf(late)) }
            stable(450)
            ui { NearbyTransfer.stop() }
            stable()
            test("remaining files are still visible after a stop") {
                ui { check(labels().any { second.take(12) in it } && labels().none { first.take(12) in it }) }
            }
            shot("nearby-queue-left")
            test("only interrupted downloads are shown when idle") {
                ui {
                    val text=labels().joinToString()
                    check("Поездка.mp4" in text && "Скан задания.pdf" in text && "Готовый документ.txt" !in text)
                    show(buttons(root).first { it.text=="Выбрать для удаления" })
                    children(root).filterIsInstance<android.widget.ScrollView>().firstOrNull()?.fullScroll(View.FOCUS_DOWN)
                }
                shot("nearby-incomplete")
            }
            fun window()=android.view.inspector.WindowInspector.getGlobalWindowViews().first { it !== root && it.hasWindowFocus() }
            test("an unchecked partial, a receipt and the outgoing queue survive selective cleanup") {
                ui { check(buttons(root).first { it.text=="Выбрать для удаления" }.performClick()) }
                stable()
                ui {
                    val list=children(window()).filterIsInstance<android.widget.ListView>().single()
                    val row=(0 until list.count).single { list.getItemAtPosition(it).toString().contains("Поездка.mp4") }
                    val remove=buttons(window()).single { it.text.toString().equals("Удалить",true) }
                    check(!remove.isEnabled && list.count==2)
                    list.performItemClick(list.getChildAt(row-list.firstVisiblePosition),row,row.toLong())
                    check(remove.isEnabled)
                }
                shot("nearby-incomplete-select")
                ui { check(buttons(window()).single { it.text.toString().equals("Удалить",true) }.performClick()) }
                stable(650)
                check(!inbox.part(partials.first()).exists() && inbox.prepare(partials[1])==131072L)
                check(inbox.done(partials.last()) && storage.load().single().fingerprint==second)
                ui { check(labels().none { "Поездка.mp4" in it } && labels().any { "Скан задания.pdf" in it }) }
                shot("nearby-incomplete-left")
            }
        } catch(e:Throwable) {
            report+="FAIL setup ${e.javaClass.simpleName} at ${e.stackTrace.firstOrNull{it.fileName=="NearbyQueueQa.kt"}?.lineNumber} ${e.message?.take(80)}"
        } finally {
            ui { activity?.finish() }
            created.forEach { storage.remove(it) }
            partials.forEach { inbox.discard(it) }
        }
        runner.finish(if(report.any { it.startsWith("FAIL") })Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply{putString("stream",report.joinToString("\n",postfix="\n"))})
    }
}
