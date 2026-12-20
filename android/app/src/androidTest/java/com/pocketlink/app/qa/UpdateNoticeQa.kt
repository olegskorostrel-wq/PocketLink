package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File

object UpdateNoticeQa {
    private class LocalUpdate(var latest: AppUpdates.Release) : UpdateSource {
        @Volatile var saved: AppUpdates.Release? = latest
        @Volatile var holdCheck: java.util.concurrent.CountDownLatch? = null
        @Volatile var holdInstall: java.util.concurrent.CountDownLatch? = null
        @Volatile var failed = false
        @Volatile var running = false
        @Volatile var withdrawn = false
        @Volatile var offline = false
        @Volatile var invalidSignature = false
        @Volatile var lookups = 0
        @Volatile var progressReads = 0
        @Volatile var downloads = 0
        @Volatile var inspections = 0
        @Volatile var verifications = 0
        @Volatile var installations = 0
        @Volatile var version = 1
        val verified = java.util.concurrent.CountDownLatch(1)
        override fun check(ctx: Context): AppUpdates.Release? {
            lookups++
            holdCheck?.await(8,java.util.concurrent.TimeUnit.SECONDS)
            if (offline) throw java.io.IOException("Нет сети")
            return if (withdrawn) null else latest
        }
        override fun matches(ctx: Context,release: AppUpdates.Release) = saved == release
        override fun download(ctx: Context,release: AppUpdates.Release) {
            saved = release
            downloads++
            version++
            failed = false
            running = true
        }
        override fun cachedApkKey(ctx: Context) = version.toString()
        override fun progress(ctx: Context): AppUpdates.Progress? {
            progressReads++
            return when {
                failed -> AppUpdates.Progress(DownloadManager.STATUS_FAILED,0,DownloadManager.ERROR_INSUFFICIENT_SPACE)
                running -> AppUpdates.Progress(DownloadManager.STATUS_RUNNING,43)
                saved != null -> AppUpdates.Progress(DownloadManager.STATUS_SUCCESSFUL,100)
                else -> null
            }
        }
        override fun inspectCachedApk(ctx: Context): AppUpdates.CachedApk {
            inspections++
            return AppUpdates.CachedApk(true,"Загрузка завершена.")
        }
        override fun verifiedUri(ctx: Context): android.net.Uri {
            verifications++
            holdInstall?.await(8,java.util.concurrent.TimeUnit.SECONDS)
            verified.countDown()
            if (invalidSignature) error("Подпись APK не совпадает. Скачайте обновление заново.")
            return android.net.Uri.parse("content://pocketlink.qa/empty")
        }
        fun open(uri:android.net.Uri): String {
            check(uri.authority=="pocketlink.qa")
            installations++
            return "Проверка завершена."
        }
    }

    fun run(runner:Instrumentation,options:Bundle){
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic")){"Emulator only"}
        val ctx=runner.targetContext;Hub.init(ctx)
        val prefs=ctx.getSharedPreferences("updates",Context.MODE_PRIVATE);val saved=prefs.all.toMap()
        val oldAuto=Prefs.autoConnect;val oldTheme=Prefs.themeMode;Prefs.autoConnect=false;Prefs.themeMode=if(options.getString("theme")=="dark")"dark"else"light"
        fun seed(tag:String){prefs.edit().putString("latest",JSONObject().put("tag",tag).put("url","https://github.com/olegskorostrel-wq/PocketLink/releases/download/$tag/PocketLink.apk").put("size",10000000).put("digest","").toString()).putLong("checked",System.currentTimeMillis()).commit()}
        prefs.edit().remove("snooze_tag").remove("snooze_until").putBoolean("prompts",true).commit();seed("v99.0.0")
        val dir=File(ctx.getExternalFilesDir(null),"update-notice-qa-"+Prefs.themeMode).apply{mkdirs()};val report=mutableListOf<String>()
        fun ui(f:()->Unit){var error:Throwable?=null;runner.runOnMainSync{try{f()}catch(e:Throwable){error=e}};error?.let{throw it}}
        fun test(name:String,f:()->Unit){try{f();report+="PASS $name"}catch(e:Throwable){report+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})}
        fun views(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{views(v.getChildAt(it))}else emptyList())
        fun labels(v:View)=views(v).filterIsInstance<TextView>()
        fun fullyVisible(label:TextView){
            val area=android.graphics.Rect()
            check(label.isShown && label.height>0 && label.getGlobalVisibleRect(area)) {
                "Control outside viewport '${label.text}'"
            }
            check(area.height() == label.height && area.width() == label.width) {
                "Clipped control '${label.text}' (${area.width()}x${area.height()} of ${label.width}x${label.height})"
            }
        }
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(350);runner.uiAutomation.takeScreenshot()?.let{b->File(dir,name+".png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try{
            lateinit var banner:UpdateBanner
            ui{banner=views(act.window.decorView).filterIsInstance<UpdateBanner>().single();banner.refresh()}
            test("release banner is visible with all three choices and no automatic download"){
                val before=prefs.getLong("download",-1);ui{check(banner.isShown);check(labels(banner).map{it.text.toString()}.containsAll(listOf("Установить","Не сейчас","Больше не показывать")))}
                Thread.sleep(850);check(prefs.getLong("download",-1)==before)
                runner.waitForIdleSync()
                ui{for(name in listOf("Установить","Не сейчас","Больше не показывать")){
                    val button=labels(banner).first{it.text.toString()==name}
                    fullyVisible(button)
                    check(button.layout!=null&&button.layout.lineCount==1){"Action caption wrapped: $name"}
                }
                    val free=act.window.decorView.height-banner.height
                    check(free>=act.dp(260)){"Update panel leaves too little room for content"}
                }
                shot("new-release")
            }
            test("Install dispatches only the displayed release after an explicit click"){
                var accepted:AppUpdates.Release?=null
                ui{val isolated=UpdateBanner(act){accepted=it};isolated.refresh();check(accepted==null);labels(isolated).first{it.text.toString()=="Установить"}.performClick();check(accepted?.tag=="v99.0.0")}
            }
            test("Not now snoozes this version for a day while a different version remains visible"){
                ui{labels(banner).first{it.text.toString()=="Не сейчас"}.performClick();check(!AppUpdates.shouldPrompt(ctx,AppUpdates.cachedRelease(ctx)!!))}
                check(AppUpdates.shouldPrompt(ctx,AppUpdates.cachedRelease(ctx)!!,System.currentTimeMillis()+25L*60*60*1000))
                seed("v100.0.0");ui{banner.refresh();check(banner.isShown)}
            }
            test("Hide is persistent and preferences can enable notices again"){
                ui{labels(banner).first{it.text.toString()=="Больше не показывать"}.performClick();check(!AppUpdates.promptsEnabled(ctx));banner.refresh();check(banner.visibility==View.GONE)}
                check(!AppUpdates.shouldPrompt(ctx,AppUpdates.cachedRelease(ctx)!!));ui{AppUpdates.promptsEnabled(ctx,true);banner.refresh();check(banner.isShown)}
            }
            test("disabling notices cancels the daily job and prevents it from returning on launch"){
                val scheduler=ctx.getSystemService(android.app.job.JobScheduler::class.java)
                fun scheduled()=scheduler.allPendingJobs.any{it.service.className==UpdateJobService::class.java.name}
                try {
                    check(scheduled()){"Job missing with alerts on"}
                    AppUpdates.promptsEnabled(ctx,false)
                    check(!scheduled()){"Daily job still running after hide"}
                    AppUpdates.schedule(ctx)
                    check(!scheduled()){"Launch re-enabled a disabled job"}
                } finally { AppUpdates.promptsEnabled(ctx,true) }
                check(scheduled()){"Daily job not restored"}
            }
            test("immersive PC screen hides the banner without discarding the release"){
                ui{act.setScreenImmersive(true);check(banner.visibility==View.GONE);act.setScreenImmersive(false);check(banner.isShown)}
            }
            test("automatic checks respect disabled notices, a fresh check and a failed-attempt interval"){
                val time=System.currentTimeMillis()
                check(!AppUpdates.automaticDue(ctx,time))
                prefs.edit().putLong("automatic_attempt",time).putLong("checked",0).apply()
                try {
                    check(!AppUpdates.automaticDue(ctx,time+29*60_000L))
                    check(AppUpdates.automaticDue(ctx,time+31*60_000L))
                    AppUpdates.promptsEnabled(ctx,false)
                    check(!AppUpdates.automaticDue(ctx,time+48*60*60_000L))
                } finally {
                    prefs.edit().remove("automatic_attempt").putLong("checked",time).apply()
                    AppUpdates.promptsEnabled(ctx,true)
                }
            }
            if(ctx.packageName.endsWith(".qa1220.filetest")){
                val wanted=AppUpdates.cachedRelease(ctx)!!.copy(digest="sha256:"+"a".repeat(64))
                val changed=wanted.copy(digest="sha256:"+"b".repeat(64))
                fun ready(test:()->Boolean) {
                    val end=android.os.SystemClock.elapsedRealtime()+5000
                    while(android.os.SystemClock.elapsedRealtime()<end){
                        var done=false
                        ui{done=test()}
                        if(done)return
                        Thread.sleep(40)
                    }
                    error("Timed out waiting for update state")
                }
                fun show(backend:LocalUpdate, request:AppUpdates.Release?=wanted): UpdatesPage {
                    lateinit var page: UpdatesPage
                    ui { page=UpdatesPage(act,request,backend,backend::open);act.openUtility(page) }
                    return page
                }
                fun close() { ui { act.navigateBack() };runner.waitForIdleSync() }
                if(android.os.Build.VERSION.SDK_INT>=30)test("the software keyboard temporarily frees the banner area"){
                    lateinit var field:EditText
                    lateinit var content:ViewGroup
                    fun keyboardUp()=act.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime())==true
                    ui{
                        field=EditText(act)
                        content=act.findViewById(android.R.id.content)
                        content.addView(field,FrameLayout.LayoutParams(-1,-2))
                        field.requestFocus()
                        field.post { field.windowInsetsController?.show(WindowInsets.Type.ime()) }
                    }
                    fun observe(visible: Boolean){
                        var actual=""
                        try {
                            ready {
                                val bars=act.window.decorView.rootWindowInsets
                                val shown=keyboardUp()
                                actual="IME visible=$shown, bottom=${bars?.getInsets(WindowInsets.Type.ime())?.bottom}, bars=${bars?.getInsets(WindowInsets.Type.systemBars())?.bottom}, banner=${banner.isShown}"
                                shown==visible && banner.isShown!=visible
                            }
                        } catch(e: IllegalStateException) {
                            shot("update-ime")
                            error("Expected IME visible=$visible. $actual")
                        }
                        runner.sendStatus(0,Bundle().apply{putString("stream","CHECK $actual\n")})
                    }
                    try {
                        observe(true)
                    } finally {
                        ui{field.windowInsetsController?.hide(WindowInsets.Type.ime());content.removeView(field)}
                    }
                    observe(false)
                }
                test("the stored download must match the release size and digest as well as the tag"){
                    prefs.edit().putString("download_tag",wanted.tag).putLong("size",wanted.size).putString("digest",wanted.digest.uppercase()).apply()
                    check(AppUpdates.matches(ctx,wanted))
                    check(!AppUpdates.matches(ctx,changed))
                    check(!AppUpdates.matches(ctx,wanted.copy(size=wanted.size+1)))
                }
                test("an old cached APK cannot install before the new check or after the asset changes"){
                    val fake=LocalUpdate(changed)
                    fake.saved=wanted
                    val gate=java.util.concurrent.CountDownLatch(1)
                    fake.holdCheck=gate
                    val page=show(fake)
                    try {
                        ready{fake.lookups==1&&fake.inspections==1}
                        runner.waitForIdleSync()
                        check(fake.verifications==0 && fake.installations==0)
                        gate.countDown()
                        ready{labels(page.root).any{it.text.startsWith("Выпуск изменился")}}
                        check(fake.downloads==0 && fake.verifications==0)
                        ui{check(labels(page.root).none{it.text=="Установить скачанное" && it.isShown})}
                        Thread.sleep(2100) // Allow the notice preference toast to clear.
                        shot("update-held")
                    } finally { gate.countDown();close() }
                }
                test("a withdrawn release cannot be installed from the previous download"){
                    val fake=LocalUpdate(wanted).apply { withdrawn=true }
                    val page=show(fake)
                    try {
                        ready{fake.inspections==1 && labels(page.root).any{it.text=="Установлена актуальная версия"}}
                        runner.waitForIdleSync()
                        ui{check(labels(page.root).none{it.text=="Установить скачанное" && it.isShown}){"Withdrawn APK remains installable"}}
                        check(fake.installations==0 && fake.verifications==0 && fake.downloads==0)
                    } finally { close() }
                }
                test("offline mode offers the matching cache only on a second explicit tap"){
                    val last=AppUpdates.cachedRelease(ctx)!!
                    val fake=LocalUpdate(last).apply { offline=true }
                    val page=show(fake,last)
                    try {
                        ready{labels(page.root).any{it.text=="Установить скачанное" && it.isEnabled && it.isShown}}
                        check(fake.installations==0 && fake.downloads==0 && fake.verifications==0)
                        ui{labels(page.root).first{it.text=="Установить скачанное"}.performClick()}
                        ready{fake.installations==1}
                        check(fake.verifications==1 && fake.downloads==0)
                    } finally { close() }
                    val other=LocalUpdate(changed).apply { offline=true }
                    val otherPage=show(other)
                    try {
                        ready{other.inspections==1 && labels(otherPage.root).any{it.text.startsWith("Подключитесь к интернету")}}
                        ui{check(labels(otherPage.root).none{it.text=="Установить скачанное" && it.isShown})}
                        check(other.installations==0 && other.downloads==0)
                    } finally { close() }
                }
                test("failed verification leaves only the explicit fresh download"){
                    val fake=LocalUpdate(wanted).apply { invalidSignature=true }
                    val page=show(fake)
                    try {
                        ready{labels(page.root).any{it.text.startsWith("Подпись APK")}}
                        check(fake.installations==0 && fake.verifications==1 && fake.downloads==0)
                        ui {
                            check(labels(page.root).none{it.text=="Установить скачанное" && it.isShown})
                            check(labels(page.root).any{it.text=="Скачать обновление" && it.isShown && it.isEnabled})
                        }
                    } finally { close() }
                }
                test("going back during verification prevents a delayed installer launch"){
                    val fake=LocalUpdate(wanted)
                    val gate=java.util.concurrent.CountDownLatch(1)
                    fake.holdInstall=gate
                    show(fake)
                    try {
                        ready{fake.verifications==1}
                        val state=Bundle()
                        ui{runner.callActivityOnSaveInstanceState(act,state)}
                        check(state.getStringArrayList("connection_pages")?.lastOrNull()=="updates"){"Updates route missing from saved navigation"}
                    } finally { close();gate.countDown() }
                    check(fake.verified.await(2,java.util.concurrent.TimeUnit.SECONDS))
                    Thread.sleep(170);runner.waitForIdleSync()
                    check(fake.installations==0)
                }
                test("verified current cache opens the test installer once without another download"){
                    val fake=LocalUpdate(wanted)
                    show(fake)
                    try {
                        ready{fake.installations==1}
                        check(fake.downloads==0 && fake.verifications==1)
                        runner.waitForIdleSync()
                        val reads=fake.progressReads
                        Thread.sleep(1200)
                        check(fake.installations==1)
                        check(reads==fake.progressReads){"Idle updates page still polling the download service"}
                    } finally { close() }
                }
                test("manual check remains available without alerts and reports low storage"){
                    val fake=LocalUpdate(wanted)
                    fake.failed=true
                    AppUpdates.promptsEnabled(ctx,false)
                    val page=show(fake,null)
                    try {
                        ready{labels(page.root).any{it.text.startsWith("Доступна версия")}}
                        ui{
                            check(labels(page.root).any{it.text.startsWith("Освободите место")})
                            check(labels(page.root).first{it.text=="Проверить сейчас"}.isEnabled)
                        }
                        shot("check-failed")
                        ui{
                            val download=labels(page.root).first{it.text=="Скачать обновление"}
                            fullyVisible(download)
                            fullyVisible(labels(page.root).first{it.text=="Проверить сейчас"})
                            download.performClick()
                        }
                        ready{labels(page.root).any{it.text.contains("43%")}}
                        check(fake.downloads==1 && fake.installations==0)
                        fake.running=false
                        ready{labels(page.root).any{it.text=="Установить скачанное" && it.isEnabled && it.isShown}}
                        shot("update-downloaded")
                        ui{
                            fullyVisible(labels(page.root).first{it.text=="Установить скачанное"})
                            fullyVisible(labels(page.root).first{it.text=="Проверить сейчас"})
                        }
                        check(fake.installations==0)
                    } finally { close();AppUpdates.promptsEnabled(ctx,true) }
                }
            }
        }finally{
            ui{act.finish();Prefs.autoConnect=oldAuto;Prefs.themeMode=oldTheme}
            val editor=prefs.edit().clear();saved.forEach{(key,value)->when(value){is String->editor.putString(key,value);is Long->editor.putLong(key,value);is Int->editor.putInt(key,value);is Boolean->editor.putBoolean(key,value);is Float->editor.putFloat(key,value)}};editor.commit();AppUpdates.schedule(ctx)
        }
        File(dir,"report.txt").writeText(report.joinToString("\n"));runner.finish(if(report.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",report.joinToString("\n"))})
    }
}
