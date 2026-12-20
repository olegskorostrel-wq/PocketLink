package com.pocketlink.app.qa

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Two independent certificates and two inboxes reachable in turn at the same loopback address. */
internal class FileSwitchQa(private val test: Instrumentation) {
    private val context = test.targetContext
    private val folder = File(context.getExternalFilesDir(null),"qa")
    private val report = mutableListOf<String>()
    private val temporary = mutableListOf<Uri>()
    private lateinit var activity: MainActivity
    private val photo = "Фото для дома.png"

    private fun ui(action: () -> Unit) {
        var failure: Throwable? = null
        test.runOnMainSync { try { action() } catch (e: Throwable) { failure = e } }
        failure?.let { throw it }
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(18)
        while(!predicate()) { check(System.nanoTime()<deadline); Thread.sleep(100) }
    }

    private fun shot(name: String) {
        test.waitForIdleSync()
        Thread.sleep(400)
        val bmp = checkNotNull(test.uiAutomation.takeScreenshot())
        try { File(folder,"$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG,100,it) } }
        finally { bmp.recycle() }
    }

    private fun sample(name: String, data: ByteArray, image: Boolean): Uri {
        val resolver = context.contentResolver
        val collection = if(image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = checkNotNull(resolver.insert(collection,ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,name)
            put(MediaStore.MediaColumns.MIME_TYPE, if(image)"image/png" else "application/octet-stream")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }))
        temporary.add(uri)
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(data) }
        check(resolver.update(uri,ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) },null,null)==1)
        return uri
    }

    private fun share(files: ArrayList<Uri>): AlertDialog {
        val intent=Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if(files.size==1)intent.setAction(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM,files.first())
        else intent.setAction(Intent.ACTION_SEND_MULTIPLE).setType("application/octet-stream").putParcelableArrayListExtra(Intent.EXTRA_STREAM,files)
        ui { activity.startActivity(intent) }
        val field=MainActivity::class.java.getDeclaredField("shareDialog").apply { isAccessible=true }
        waitFor { (field.get(activity) as? AlertDialog)?.isShowing==true }
        test.waitForIdleSync()
        return field.get(activity) as AlertDialog
    }

    private fun choose(dialog: AlertDialog, pc: String) {
        ui {
            val list = dialog.listView
            val index = (0 until list.count).single { (list.getItemAtPosition(it) as FileShareTargets.Choice).pc==pc }
            check((0 until list.count).count { (list.getItemAtPosition(it) as FileShareTargets.Choice).nearby }==1)
            list.performItemClick(list.getChildAt(index - list.firstVisiblePosition),index,index.toLong())
        }
        test.waitForIdleSync()
    }

    private fun control(label: String, activate: Boolean = true) {
        waitFor {
            val root=test.uiAutomation.rootInActiveWindow ?: return@waitFor false
            if (root.packageName?.toString()!=context.packageName) return@waitFor false
            val node=root.findAccessibilityNodeInfosByText(label)
                .firstOrNull { it.text?.toString()?.equals(label,true)==true && it.isVisibleToUser }
                ?: return@waitFor false
            !activate || node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        }
        test.waitForIdleSync()
    }

    fun run(options: Bundle) {
        check(context.packageName=="com.pocketlink.app.qa1220.filetest" && android.os.Build.MODEL.contains("sdk",true))
        folder.mkdirs()
        try {
            val setup=File(context.getExternalFilesDir(null),"local-pc.json")
            val cfg=JSONObject(setup.readText())
            setup.delete()
            val pc=cfg.getString("fingerprint")
            val stage=cfg.getInt("stage")
            check(stage in 6..8 && pc.matches(Regex("[a-f0-9]{64}")))
            val firstFile=File(context.filesDir,"test-first-pc")
            if(stage==6)firstFile.writeText(pc)
            val first=firstFile.readText()
            check((first==pc)==(stage!=7))
            ui {
                Hub.init(context)
                if(stage==6) {
                    // Only disposable loopback fixtures from earlier runs of this dedicated APK.
                    Prefs.pcs().filter { it.host=="127.0.0.1" && it.fingerprint!=first &&
                        it.name in setOf("PocketLink transfer QA","Домашний ПК","Рабочий ноутбук") }.forEach { Prefs.removePc(it) }
                }
                Prefs.autoConnect=false
                Prefs.clipAuto=false
                Prefs.themeMode=if(options.getString("fileTheme")=="dark")"dark" else "light"
                SetupState.apply(context,emptySet())
                SetupState.finish(context)
                context.getSharedPreferences("updates",0).edit().putLong("checked",System.currentTimeMillis()).apply()
            }
            activity=test.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            if (stage==8) {
                ui { activity.openUtility(FilesPage(activity).apply{openTransfers()}) }
                control("Подключить получателя")
                shot("confirm-other-pc")
                control("Подключить")
                report+="PASS UI Automator connected the queued recipient after explicit confirmation"
            } else ui { Hub.connect("127.0.0.1",cfg.getString("code")) }
            waitFor { Hub.connectedId==pc && Hub.can("files") && Prefs.pcById(pc)?.key!=null }
            val connection=Hub.conn
            if(stage==6) report+="PASS PC A paired, no files selected"
            if(stage==7) {
                val a=checkNotNull(Prefs.pcById(first))
                val b=checkNotNull(Prefs.pcById(pc))
                check(a.host == b.host && a.fingerprint != b.fingerprint)
                val same=FileShareTargets.displayNames(listOf(a,SavedPc(b.host,a.name,null,emptyList(),b.fingerprint)))
                check(same.size==2 && same.values.toSet().size==2)
                report+="PASS two saved PCs at the same address are distinct even with identical labels"
                val image=sample(photo,Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",Base64.DEFAULT),true)
                val cancelled=share(arrayListOf(image))
                ui { cancelled.getButton(AlertDialog.BUTTON_NEGATIVE).performClick() }
                test.waitForIdleSync()
                check(Hub.transfers().none { it.name==photo })
                val select=share(arrayListOf(image))
                shot("choose-pc")
                choose(select,first)
                waitFor { Hub.transfers().any { it.name==photo && it.state=="queued" && Hub.uploadDestination(it.id)==first } }
                val record=Hub.transfers().single { it.name==photo }
                ui { Hub.retryUpload(record.id) }
                check(Hub.connectedId==pc && Hub.conn===connection && Hub.uploadDestination(record.id)==first)
                control("Подключить получателя")
                control("Отмена")
                check(Hub.connectedId==pc && Hub.conn===connection && Hub.uploadDestination(record.id)==first)
                report+="PASS cancelling the switch kept PC B connected with the queue unmodified"
                Thread.sleep(2400)
                shot("queued-for-other-pc")
                check(context.contentResolver.delete(image,null,null)==1)
                temporary.remove(image)
                report+="PASS cancelled share submitted nothing, system photo share queued only for offline PC A while B stayed connected"
                val files=arrayListOf<Uri>()
                for(i in 1..2)files.add(sample("Для ноутбука $i.dat",ByteArray(i*65536+43){(13+17*it).toByte()},false))
                choose(share(files),pc)
                waitFor { Hub.transfers().count { it.name.startsWith("Для ноутбука ") && it.state=="done" } == 2 }
                check(Hub.conn===connection && record.state=="queued")
                check(Hub.transfers().filter{it.state=="done"}.all{it.recipient==pc})
                control("Получатель · Рабочий ноутбук",false)
                shot("ready-on-b")
                report+="PASS multiple Android shares reached B, pending PC A item unchanged"
            }
            if(stage==8) {
                waitFor { Hub.transfers().any { it.name==photo && it.state=="done" } }
                check(Hub.transfers().none { it.name.startsWith("Для ноутбука ") })
                control("Получатель · Домашний ПК",false)
                shot("received-on-a")
                firstFile.delete()
                report+="PASS queued photo delivered after process restart and reconnect to PC A, without source URI or second transfer to B"
            }
        } catch(e: Throwable) {
            report+="FAIL "+e.javaClass.simpleName+" at "+e.stackTrace.filter{it.fileName=="FileSwitchQa.kt"}.take(3).joinToString(","){it.lineNumber.toString()}
            if(::activity.isInitialized)runCatching { shot("switch-failure") }
        } finally {
            ui { Hub.disconnect(); if(::activity.isInitialized)activity.finish() }
            test.waitForIdleSync()
            for(uri in temporary)runCatching { context.contentResolver.delete(uri,null,null) }
        }
        test.finish(if(report.any { it.startsWith("FAIL") })Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply { putString("stream",report.joinToString("\n")) })
    }
}
