package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Runs only in the dedicated QA emulator against an isolated host. Never bundled in the app APK. */
class QaRunner : Instrumentation() {
    private var options = Bundle()
    private lateinit var act: MainActivity
    private val report = mutableListOf<String>()
    private val messages = LinkedBlockingQueue<JSONObject>()
    private var frames = 0
    private lateinit var folder: File
    override fun onCreate(arguments: Bundle?) { options = arguments ?: Bundle(); start() }
    private fun ui(action: () -> Unit) {
        // Propagate assertion failures to the test runner instead of crashing the main looper.
        var failure: Throwable? = null
        runOnMainSync { try { action() } catch (e: Throwable) { failure = e } }
        failure?.let { throw it }
    }
    private fun check(ok: Boolean, what: String) { if (!ok) throw AssertionError(what) }
    private fun test(name: String, action: () -> Unit) {
        try { action(); report += "PASS $name" }
        catch (error: Throwable) { report += "FAIL $name: ${error.javaClass.simpleName}: ${error.message}" }
        sendStatus(0, Bundle().apply { putString("stream", report.last() + "\n") })
        File(folder,"report.txt").writeText(report.joinToString("\n"))
    }
    private fun waitFor(label: String, seconds: Int = 15, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds.toLong())
        while (!predicate()) { if (System.nanoTime() > deadline) throw AssertionError("Timeout: $label"); Thread.sleep(100) }
    }
    private fun request(type: String, reply: String): JSONObject {
        messages.clear(); ui { Hub.send(type) }
        val end = System.nanoTime()+TimeUnit.SECONDS.toNanos(20)
        val received = mutableSetOf<String>()
        while(System.nanoTime()<end) { val msg=messages.poll(1,TimeUnit.SECONDS) ?: continue; received.add(msg.optString("t")); if(msg.optString("t")==reply) return msg }
        throw AssertionError("No response to $type; received types: $received")
    }
    private fun shot(name: String) { waitForIdleSync();Thread.sleep(500);uiAutomation.takeScreenshot()?.let { bitmap -> File(folder,"$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle() } }
    private fun textViews(view: View): List<TextView> = (if(view is TextView) listOf(view) else emptyList()) + (if(view is ViewGroup) (0 until view.childCount).flatMap { textViews(view.getChildAt(it)) } else emptyList())
    private fun accessChange(page: FilesPage, source: File) {
        val cancelled = "Отменённая передача.dat"
        val queued = "После разрешения.dat"
        fun row(name: String) = Hub.transfers().singleOrNull { it.name == name }
        fun enqueue(name: String) {
            ui { check(Hub.sendUri(android.net.Uri.fromFile(source),name),"accept $name") }
            waitFor("queue for disabled PC") { row(name)?.state == "queued" }
            Thread.sleep(240)
            waitForIdleSync()
        }
        request("qa.files.pause","qa.files.permissions")
        waitFor("file permission revoked") { !Hub.can("files") && Hub.state==Hub.State.ONLINE }
        enqueue(cancelled)
        ui {
            val labels = textViews(page.root).filter { it.isShown }
            check(labels.any { it.text.contains("Файлы ПК") && it.text.contains("автоматически") },"permissions explained")
            check(labels.none { it.text.toString()=="Продолжить передачу" },"no unusable retry")
            check(labels.single { it.text.toString()=="Отменить" }.performClick(),"cancel before dispatch")
        }
        waitFor("cancelled copy") { row(cancelled)?.state=="cancelled" }
        enqueue(queued)
        shot("access-wait")
        request("qa.files.grant","qa.files.permissions")
        waitFor("resumed after granting access") { row(queued)?.state=="done" }
        check(row(cancelled)?.state=="cancelled" && Hub.can("files"),"cancel retained after permission grant")
        Thread.sleep(240)
        ui { check(textViews(page.root).none{it.text.toString()=="нет доступа"},"stale permission warning") }
        shot("access-resumed")
        report+="PASS denied access kept the queue, cancel worked, restored access resumed only the remaining file"
    }

    // Only the disposable file-test package can drive this flow.
    private fun storageFailure() {
        val ctx=targetContext
        check(ctx.packageName=="com.pocketlink.app.qa1220.filetest" && android.os.Build.MODEL.contains("sdk",true),"isolated emulator required")
        val fixture=File(ctx.getExternalFilesDir(null),"local-pc.json")
        val source=File(ctx.cacheDir,"qa-storage.dat")
        folder=File(ctx.getExternalFilesDir(null),"qa").apply { mkdirs() }
        val observer=object:Hub.Observer {
            override fun onHub(ev:String,data:Any?) { if(ev=="json" && data is JSONObject) messages.offer(data) }
        }
        try {
            val cfg=JSONObject(fixture.readText())
            fixture.delete()
            val access=cfg.getInt("stage")==9
            check(access || cfg.getInt("stage") in 4..5,"storage fixture")
            val old=cfg.getInt("stage")==5
            val filename="Семейный архив — путешествие по Карелии, август 2026.dat"
            source.writeBytes(ByteArray(128*1024+29){(13+17*it).toByte()})
            ui {
                Hub.init(ctx)
                Prefs.autoConnect=false
                Prefs.clipAuto=false
                Prefs.themeMode=if(options.getString("fileTheme")=="dark") "dark" else "light"
                SetupState.apply(ctx,emptySet())
                SetupState.finish(ctx)
                ctx.getSharedPreferences("updates",0).edit().putLong("checked",System.currentTimeMillis()).apply()
            }
            act=startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            ui { Hub.observe(observer); Hub.connect("127.0.0.1",cfg.getString("code")) }
            waitFor("local TLS session",20){Hub.connectedId==cfg.getString("fingerprint") && Hub.can("files")}
            lateinit var page:FilesPage
            ui {
                page=FilesPage(act).apply { openTransfers() }
                act.openUtility(page)
                if(!access) check(Hub.sendUri(android.net.Uri.fromFile(source),filename),"accept prepared upload")
            }
            if (access) {
                accessChange(page,source)
            } else {
                fun failed()=Hub.transfers().singleOrNull { it.state=="failed" && it.name==filename }
                waitFor("rejected upload"){failed()!=null}
                val first=failed()!!
                Thread.sleep(360)
                waitForIdleSync()
                if(old) {
                    ui { check(textViews(page.root).any{it.text.toString()=="нет связи"},"old disconnected label") }
                    shot("old-full")
                    waitFor("unwanted automatic retry",6){failed()?.let { it!==first }==true}
                    report+="PASS reproduced misleading offline message and automatic retry on the previous client"
                    ui { Hub.cancelUpload(first.id) }
                } else {
                    check(first.detail.contains("Освободите место на ПК"),"missing local explanation")
                    ui { check(textViews(page.root).any{it.text.toString()==first.detail},"visible explanation") }
                    shot("storage-full")
                    Thread.sleep(1850)
                    check(failed()===first && Hub.state==Hub.State.ONLINE,"no unsolicited retry")
                    report+="PASS storage rejected with a clear reason and a live connection"
                    check(request("qa.files.free","qa.files.available").optString("t")=="qa.files.available","simulated space available")
                    lateinit var retry:TextView
                    ui {
                        retry=textViews(page.root).first { it.text.toString()=="Продолжить передачу" && it.isShown }
                        val initial = android.graphics.Rect()
                        val visible = retry.getGlobalVisibleRect(initial) && initial.height() >= retry.height - 1
                        if (visible) report+="PASS retry fully visible before scrolling"
                        else retry.requestRectangleOnScreen(android.graphics.Rect(0,0,retry.width,retry.height),true)
                    }
                    waitForIdleSync()
                    shot("storage-action")
                    ui {
                        val bounds=android.graphics.Rect()
                        check(retry.getGlobalVisibleRect(bounds) && bounds.height()>=retry.height-1,"retry outside viewport")
                        check(retry.layout?.getEllipsisCount(0)==0,"truncated retry label")
                        check(retry.performClick(),"manual resume control")
                    }
                    waitFor("verified upload after retry"){Hub.transfers().any{it.id==first.id&&it.state=="done"}}
                    Thread.sleep(350)
                    waitForIdleSync()
                    ui {
                        check(textViews(page.root).none{it.text.toString()==first.detail},"stale reason")
                        check(textViews(page.root).any{it.text.toString()=="готово"},"missing completed label")
                    }
                    shot("storage-retry")
                    report+="PASS button restored the same queued transfer and cleared the error"
                }
            }
        } catch(e: Throwable) {
            report+="FAIL "+e.javaClass.simpleName+" at "+e.stackTrace.firstOrNull{ it.fileName=="QaRunner.kt" }?.lineNumber+
                if(e is AssertionError)" "+e.message else ""
            if(::act.isInitialized)runCatching{shot("storage-failure")}
        } finally {
            ui { Hub.unobserve(observer); Hub.disconnect(); if(::act.isInitialized)act.finish() }
            waitForIdleSync()
            source.delete()
        }
        finish(if(report.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply{putString("stream",report.joinToString("\n"))})
    }

    override fun onStart() {
        if(options.getString("nearbyPeers") in listOf("receiver","sender")){NearbyPeersQa(this,options).run();return}
        if(options.getString("nearbyQueue")=="true"){NearbyQueueQa.run(this,options);return}
        if(options.getString("controlsTransport")=="true"){ControlsTransportQa.run(this);return}
        if(options.getString("controls")=="true"){ControlsQa(this).run(options);return}
        if(options.getString("fileSwitch")=="true"){FileSwitchQa(this).run(options);return}
        if(options.getString("fileStorage")=="true"){storageFailure();return}
        if(options.getString("fileRestart")=="true"){FileRestartQa.run(this);return}
        if(options.getString("tablet")=="true"){TabletQa.run(this,options);return}
        if(options.getString("moduleBehavior")=="true"){ModuleBehaviorQa.run(this,options);return}
        if(options.getString("pointer")=="true"){PointerQa.run(this);return}
        if(options.getString("dashboard")=="true"){DashboardQa.run(this);return}
        if(options.getString("remotePanel")=="true"){RemotePanelQa.run(this);return}
        if(options.getString("largeUpload")=="true") {
            val ctx=targetContext
            check(android.os.Build.MODEL.contains("sdk",true),"Emulator only")
            Hub.init(ctx)
            val source=File.createTempFile("outbound-", ".bin",ctx.cacheDir)
            val uploadName="QA-1GiB-"+java.util.UUID.randomUUID()+".bin"
            val broken=java.util.concurrent.atomic.AtomicBoolean()
            val breaker=object:Hub.Observer {
                override fun onHub(ev:String,data:Any?){
                    if(ev!="transfer"||data !is Transfer||data.incoming||data.name!=uploadName||data.done !in 4_194_304L until data.size)return
                    val pc=Hub.conn ?: return
                    if(broken.compareAndSet(false,true))Hub.work.execute{
                        (PcConnection::class.java.getDeclaredField("socket").apply{isAccessible=true}.get(pc) as java.net.Socket).close()
                    }
                }
            }
            try{
                check(ctx.cacheDir.usableSpace>2600L*1024*1024,"Insufficient test space")
                val block=ByteArray(1024*1024)
                val digest=java.security.MessageDigest.getInstance("SHA-256")
                java.security.SecureRandom().nextBytes(block)
                source.outputStream().use{output->repeat(1024){i->
                    block[0]=i.toByte();block[1]=(i shr 8).toByte()
                    output.write(block);digest.update(block)
                }}
                val hash=digest.digest().joinToString(""){"%02x".format(it)}
                act=startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                ui{
                    Prefs.autoConnect=false
                    Hub.observe(breaker)
                    Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else options.getString("pairing"))
                }
                waitFor("TLS host",25){Hub.state==Hub.State.ONLINE&&Hub.can("files")}
                val cancelName="cancelled-"+uploadName
                ui{
                    check(Hub.sendUri(android.net.Uri.fromFile(source),cancelName),"prepare start")
                    val staged=Hub.transfers().single { it.name==cancelName && it.state=="preparing" }
                    Hub.cancelUpload(staged.id)
                }
                check(Hub.transfers().single{it.name==cancelName}.state=="cancelled","cancel before sending")
                check(source.length()==1073741824L,"original survives cancellation")
                report+="PASS cancellable preparation appears before upload and leaves source intact"
                val original=Hub.conn
                val start=android.os.SystemClock.elapsedRealtime()
                ui{check(Hub.sendUri(android.net.Uri.fromFile(source),uploadName),"queue rejected file")}
                waitFor("large upload",280){Hub.transfers().any{it.name==uploadName&&it.state=="done"}}
                val elapsed=android.os.SystemClock.elapsedRealtime()-start
                check(broken.get()&&original!==Hub.conn,"socket interruption missing")
                check(Hub.transfers().none{it.name==cancelName&&it.state!="cancelled"},"cancelled source reappeared")
                report+="PASS outbound 1 GiB, interruption, reconnect and acknowledgement in ${elapsed}ms"
                report+="SHA256 $hash $uploadName"
            }catch(e:Throwable){report+="FAIL ${e.javaClass.simpleName} ${e.message?.take(100)}"}
            finally{
                ui{Hub.unobserve(breaker);Hub.disconnect();if(::act.isInitialized)act.finish()}
                source.delete()
            }
            finish(if(report.any{it.startsWith("PASS outbound")}&&report.none{it.startsWith("FAIL")})Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply{putString("stream",report.joinToString("\n"))})
            return
        }
        if(options.getString("downloadQueue")=="true"){DownloadQueueQa.run(this,options);return}
        if(options.getString("remoteInput")=="true"){RemoteInputQa.run(this);return}
        if(options.getString("remoteScreen")=="true"){RemoteScreenQa.run(this,options);return}
        options.getString("upgradeFixture")?.let { PcIdentityQa.upgrade(this,it); return }
        if(options.getString("wakeWifi")=="true"){WakeWifiQa.run(this,options.getString("seedWake")=="emptyEmulator");return}
        if(options.getString("pcIdentity")=="true"){PcIdentityQa.run(this);return}
        if(options.getString("microphoneUi")=="true"){MicrophoneUiQa.run(this,options);return}
        if(options.getString("desktopDisconnect")=="true"){DesktopDisconnectQa.run(this,options);return}
        if(options.getString("cableSignal")=="true"){CableSignalQa.run(this,options);return}
        if(options.getString("streamingVisual")=="true"){StreamingVisualQa.run(this);return}
        if(options.getString("microphoneSender")=="true"){MicrophoneSenderQa.run(this);return}
        if(options.getString("powerTimer")=="true"){PowerTimerQa.run(this,options);return}
        if(options.getString("scenarioTransfer")=="true"){ScenarioTransferQa.run(this,options);return}
        if(options.getString("wakeHelper")=="true"){WakeHelperQa.run(this,options);return}
        if(options.getString("youtubeRemote")=="true"||options.getString("youtubeLive")=="true"){YouTubeRemoteQa.run(this,options);return}
        if(options.getString("youtubeQueue")=="true"){YouTubeQueueQa.run(this,options);return}
        if(options.getString("updateNotice")=="true"){UpdateNoticeQa.run(this,options);return}
        if(options.getString("mirrorHelp")=="true"){MirrorHelpQa.run(this,options);return}
        if(options.getString("physicalFixes")=="true"){PhysicalFixesQa.run(this,options);return}
        if(options.getString("clearWssFixture")=="true"){
            Hub.init(targetContext)
            // Remove only this test's retired local endpoint; never arbitrary user relay settings.
            Prefs.pcByHost("127.0.0.1")?.let{pc->val relay=Prefs.relayFor(pc.fingerprint);if(relay.url=="wss://localhost:48832")Prefs.setRelayFor(pc.fingerprint,relay.copy(enabled=false,only=false))}
            if(Prefs.relayUrl=="wss://localhost:48832")Prefs.setRelay(Prefs.relayUrl,Prefs.relayRoom,Prefs.relayToken,false,false)
            finish(Activity.RESULT_OK,Bundle().apply{putString("stream","PASS retired local WSS QA fixture disabled; pairing untouched")});return
        }
        if(options.getString("reconnect")=="true"){ReconnectQa.run(this,options);return}
        if(options.getString("wss")=="true"){WssQa.run(this,options);return}
        if(options.getString("profiles")=="true"){ProfileQa.run(this);return}
        if(options.getString("audioScenarios")=="true"){AudioScenarioQa.run(this);return}
        if(options.getString("apps")=="true"){AppListQa.run(this);return}
        if(options.getString("schedule")=="true"){ScheduleQa.run(this,options);return}
        if(options.getString("relay")=="true"){RelayQa.run(this);return}
        if(options.getString("upgradeFixture")=="true"){UpgradeQa.run(this,options);return}
        if(options.getString("setup")=="true"){SetupQa.run(this,options);return}
        if(options.getString("automation")=="true"){AutomationQa.run(this,options);return}
        if(options.getString("ux")=="true"){UxQa.run(this,options);return}
        if(options.getString("modules")=="true"){ModulesQa.run(this);return}
        if(options.getString("nearby")=="true"){NearbyQa.run(this,options);return}
        folder=File(targetContext.getExternalFilesDir(null),"qa").apply { mkdirs() }
        try {
            act=startActivitySync(Intent(targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val observer=object:Hub.Observer { override fun onHub(ev:String,data:Any?) { if(ev=="json" && data is JSONObject) messages.offer(data); if(ev=="screen") frames++ } }
            ui { Hub.observe(observer); Prefs.autoConnect=false; Prefs.clipAuto=false }
            test("offline main navigation") {
                for(index in 0..4) { ui { act.javaClass.getDeclaredMethod("select",Int::class.javaPrimitiveType).apply { isAccessible=true }.invoke(act,index) }; waitForIdleSync(); shot("offline-tab-$index") }
            }
            test("TLS pairing with isolated Windows host") {
                val pin=options.getString("pairing") ?: throw AssertionError("Missing test pairing")
                ui { Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else pin) }; waitFor("online",25) { Hub.state==Hub.State.ONLINE }; waitFor("paired key saved") { Prefs.lastPc()?.key!=null }
            }
            val pages=listOf<Pair<String,(MainActivity)->Page>>("Home" to { HomePage(it) },"Remote" to { RemotePage(it) },"PC" to { ToolsPage(it) },"Screen" to { ScreenPage(it) },"Settings" to { DevicePage(it) },"Files" to { FilesPage(it) },"YouTube" to { YouTubePage(it) },"Mixer" to { MixerPage(it) },"Windows" to { DesktopPage(it) },"Webcam" to { WebcamPage(it) },"Bluetooth" to { BluetoothPage(it) },"Microphone" to { MicrophonePage(it) },"Shortcuts" to { ShortcutCatalogPage(it,{ emptyList() },{}) },"Updates" to { UpdatesPage(it) })
            test("macro cancellation removes pending steps when leaving screen") {
                lateinit var page:MacroPage
                ui {
                    page=MacroPage(act);act.openUtility(page)
                    MacroPage::class.java.getDeclaredField("connectedPc").apply{isAccessible=true}.set(page,Hub.connectedId.orEmpty())
                    MacroPage::class.java.getDeclaredField("running").apply{isAccessible=true}.setBoolean(page,true)
                    MacroPage::class.java.getDeclaredMethod("runStep",List::class.java,Int::class.javaPrimitiveType).apply{isAccessible=true}.invoke(page,MacroSyntax.parse("wait 2000\nctrl + c"),0)
                    page.onHide()
                    check(!MacroPage::class.java.getDeclaredField("running").apply{isAccessible=true}.getBoolean(page),"Macro stopped")
                    check(MacroPage::class.java.getDeclaredField("next").apply{isAccessible=true}.get(page)==null,"Delayed step removed")
                }
            }
            for((name,factory)in pages) test("page $name renders online") {
                lateinit var page:Page
                ui { page=factory(act); act.openUtility(page) }; waitForIdleSync(); Thread.sleep(500)
                check(page.root.width>0 && page.root.height>0,"Page measured")
                if(name=="Microphone") check(Hub.state==Hub.State.ONLINE && Hub.conn!=null,"Audio enumeration preserves control connection")
                shot("page-${name.lowercase()}")
            }
            test("desktop snapshot responds") { val r=request("desktop.get","desktop.state"); check(!r.has("error"),r.optString("error")) }
            test("installed applications respond") { request("apps.get","apps.list") }
            test("process list responds") { request("proc.get","proc.list") }
            test("audio mixer responds") { request("mixer.get","mixer.list") }
            test("scrcpy status responds without launching ADB or capture") { val r=request("mirror.status","mirror.state"); check(r.optBoolean("statusOnly") && r.has("message"),"Read-only mirror status") }
            test("microphone devices enumerate without disconnect") { val r=request("microphone.devices","microphone.devices"); check(!r.has("message"),r.optString("message")); check(Hub.state==Hub.State.ONLINE,"Connection stays online") }
            test("file roots respond") { val r=request("fs.list","fs.list"); check(!r.has("error"),r.optString("error")) }
            test("monitor list responds") { request("screen.monitors","screen.monitors") }
            test("function directory search and navigation") {
                lateinit var page:FunctionDirectoryPage
                ui { page=FunctionDirectoryPage(act); act.openUtility(page) }; waitForIdleSync()
                ui { textViews(page.root).filterIsInstance<android.widget.EditText>().first().setText("выключить") }
                waitForIdleSync()
                check(textViews(page.root).any { it.text.toString()=="Питание компьютера" },"Power alias finds function")
                check(textViews(page.root).none { it.text.toString()=="YouTube — поиск и пульт" },"Unmatched entries hidden")
                ui { textViews(page.root).first { it.text.toString()=="Питание компьютера" }.parent.let { (it as View).parent as View }.performClick() }
                waitForIdleSync()
                val opened=act.javaClass.getDeclaredField("utility").apply { isAccessible=true }.get(act)
                check(opened is ToolsPage,"Function row actually opens PC tools")
                check(ToolsPage::class.java.getDeclaredField("mode").apply { isAccessible=true }.getInt(opened)==3,"Function row opens power section")
                shot("function-search")
            }
            test("settings search opens expanded destination") {
                lateinit var page:DevicePage
                ui { page=DevicePage(act,"Разрешения Android"); act.openUtility(page) }; waitForIdleSync()
                waitFor("settings destination scrolls") { (page.root as android.widget.ScrollView).scrollY > 0 }
                val heading=textViews(page.root).first { it.text.toString()=="Доступ к уведомлениям" }
                check(heading.isShown,"Permissions section is expanded")
            }
            test("appearance search opens exact block") {
                lateinit var page:DevicePage
                ui { page=DevicePage(act,"Оформление"); act.openUtility(page) }; waitForIdleSync()
                waitFor("appearance destination applied") { !DevicePage::class.java.getDeclaredField("destinationPending").apply { isAccessible=true }.getBoolean(page) }
                check(textViews(page.root).any { it.text.toString()=="Цвет оформления" && it.getGlobalVisibleRect(android.graphics.Rect()) },"Appearance controls inside viewport")
            }
            if(options.getString("camera")=="true") test("phone Camera2 capture and explicit stop") {
                ui { Prefs.cameraQuality=options.getString("quality") ?: "balanced" }
                lateinit var page:WebcamPage
                ui { page=WebcamPage(act); act.openUtility(page) }; waitForIdleSync()
                ui { textViews(page.root).first { it.text.toString()=="Использовать как веб-камеру" }.performClick() }
                waitFor("camera service starts",15) { PhoneCameraService.active }
                Thread.sleep(3500); check(Hub.state==Hub.State.ONLINE,"Capture keeps encrypted connection")
                val before=request("qa.camera.stats","qa.camera.stats").getLong("frames");val started=android.os.SystemClock.elapsedRealtime();Thread.sleep(5000);val after=request("qa.camera.stats","qa.camera.stats");val elapsed=android.os.SystemClock.elapsedRealtime()-started
                check(after.getLong("frames")>before,"Actual Windows receiver must get camera frames")
                File(folder,"camera-receiver-metrics.txt").writeText("Synthetic emulator Camera2 to isolated TLS receiver: "+(after.getLong("frames")-before)+" frames / "+elapsed+" ms; "+after.optInt("width")+"x"+after.optInt("height")+". Not physical iQOO FPS.")
                if(options.getString("cameraHold")=="true") { sendStatus(0,Bundle().apply { putString("stream","CAMERA_READY_FOR_WINDOWS_READER\n") });Thread.sleep(25000) }
                shot("camera-capture")
                ui { textViews(page.root).first { it.text.toString()=="Остановить веб-камеру" }.performClick() }
                waitFor("camera service stops",10) { !PhoneCameraService.active }
            }
            test("screen stream frames and landscape") {
                lateinit var page:ScreenPage
                ui { page=ScreenPage(act); act.openUtility(page) }; waitForIdleSync()
                if(options.getString("highFps")=="true"){
                    ui{page.openSettings()};waitForIdleSync()
                    fun clickSetting(text:String){val nodes=uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText(text);check(nodes.first{it.text?.toString()==text}.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK),"Settings action");waitForIdleSync()}
                    clickSetting("Качество трансляции");shot("screen-settings-30fps")
                    clickSetting("Плавность · 1280, до 30 кадров/с");clickSetting("Готово")
                    check(Prefs.screenFps==30&&Prefs.screenWidth==1280,"30FPS preset persists and reaches stream settings")
                }
                ui { textViews(page.root).first { it.text.toString()=="Старт" }.performClick() }
                waitFor("screen frames",20) { frames>=2 }
                ui { act.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                Thread.sleep(1500); check(Hub.state==Hub.State.ONLINE,"Connection survives rotation"); check(page.root.width>page.root.height,"Landscape layout"); shot("screen-landscape")
                ui { page.onHide(); act.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }; Thread.sleep(1200)
            }
            test("authenticated reconnect") {
                ui { Hub.disconnect() }; waitFor("offline") { Hub.state==Hub.State.OFF }; ui { Hub.connect("127.0.0.1",null) }; waitFor("reconnected",25) { Hub.state==Hub.State.ONLINE }
            }
            test("cancel mid-copy discards the private copy and never queues it") {
                val store=UploadOutbox(act,"qa-cancel-"+java.util.UUID.randomUUID())
                val result=runCatching { store.enqueueChecked("cancel.jpg",Prefs.lastPc()!!.fingerprint,{it<90000L}) { ByteArray(210000).inputStream() } }
                check(result.exceptionOrNull() is java.util.concurrent.CancellationException && store.load().isEmpty(),"cancelled private copy")
            }
            test("durable photo queue survives source loss and binds to a PC") {
                val directory="qa-outbox-"+java.util.UUID.randomUUID()
                val store=UploadOutbox(act,directory)
                val data=ByteArray(160000){(it%251).toByte()}
                val fingerprint=Prefs.lastPc()!!.fingerprint
                val item=store.enqueue("Фото с телефона.jpg",fingerprint){data.inputStream()}
                data.fill(0)
                val restored=UploadOutbox(act,directory).load().single()
                check(restored.id==item.id && restored.name=="Фото с телефона.jpg" && restored.fingerprint==fingerprint,"Queue metadata survives recreation")
                val hash=java.security.MessageDigest.getInstance("SHA-256").digest(restored.file.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}
                check(hash==restored.hash,"Private copy keeps the original photo bytes")
                store.remove(item.id); check(store.load().isEmpty(),"Cancel removes durable photo")
            }
            test("one foreground connection for concurrent startup and a cancelled start") {
                val pc = Prefs.lastPc() ?: throw AssertionError("Missing paired fixture")
                ui { Hub.disconnect() }
                waitFor("link stopped") { Hub.state == Hub.State.OFF && !Hub.serviceAlive }
                ui { Hub.connectSaved(pc); Hub.disconnect() }
                waitForIdleSync()
                waitFor("cancelled start released") { Hub.state == Hub.State.OFF && !Hub.serviceAlive }
                val first = java.util.concurrent.atomic.AtomicReference<PcConnection?>()
                try {
                    ui {
                        Prefs.autoConnect = true
                        Hub.autoConnectIfNeeded()
                        Hub.main.post { first.set(Hub.conn) }
                        repeat(6) { Hub.autoConnectIfNeeded() }
                        Hub.foreground()
                    }
                    waitFor("service and TLS after overlapping starts", 15) {
                        Hub.serviceAlive && Hub.state == Hub.State.ONLINE
                    }
                    waitForIdleSync()
                    check(first.get() === Hub.conn, "A second startup replaced the first connection")
                } finally { ui { Prefs.autoConnect = false } }
            }
            test("automatic reconnect after abrupt socket loss") {
                repeat(3) {
                    val previous=Hub.conn!!
                    val socket=PcConnection::class.java.getDeclaredField("socket").apply{isAccessible=true}.get(previous) as java.net.Socket
                    val start=android.os.SystemClock.elapsedRealtime(); socket.close()
                    waitFor("automatic key reconnect",10){Hub.state==Hub.State.ONLINE && Hub.conn!==previous}
                    check(android.os.SystemClock.elapsedRealtime()-start<8000,"Fast reconnect without manual pairing")
                }
            }
            if(options.getString("silence")=="true") test("silent TCP connection recovers without waiting 45 seconds") {
                val previous=Hub.conn!!
                request("qa.silence","qa.silence.ready")
                val started=android.os.SystemClock.elapsedRealtime()
                waitFor("heartbeat reconnect",22){Hub.state==Hub.State.ONLINE && Hub.conn!==previous}
                check(android.os.SystemClock.elapsedRealtime()-started<20000,"Watchdog bounds silent connection")
                request("desktop.get","desktop.state")
            }
            test("changed PC rejects old picker results, folder entries and queued text") {
                val wrongPc = if (Hub.connectedId == "a".repeat(64)) "b".repeat(64) else "a".repeat(64)
                val before = Hub.transfers().size
                val source = android.net.Uri.fromFile(File(act.cacheDir,"qa-wrong-pc.txt"))
                ui {
                    act.queuePickedFiles(listOf(source),wrongPc)
                    check(!Hub.sendUri(source,"qa-wrong-pc.txt",wrongPc),"Stale folder entry not rejected")
                    check(Hub.transfers().size==before,"Wrong device queued")
                    val texts=androidx.lifecycle.ViewModelProvider(act)[PendingSharedText::class.java].queue
                    texts.add(PendingSharedText.Entry(wrongPc,"QA discard",null))
                    act.flushShares()
                    check(texts.isEmpty(),"Pending text not cleared")
                }
            }
            test("offline file picker queues immediately against the selected PC") {
                ui { Hub.disconnect() }; waitFor("offline before picker"){Hub.state==Hub.State.OFF}
                val file = File(act.cacheDir,"QA-picker-"+java.util.UUID.randomUUID()+".jpg").apply{writeBytes(ByteArray(86000){(it%233).toByte()})}
                try {
                    ui {
                        val target = Hub.shareDestination() ?: error("No saved destination")
                        act.queuePickedFiles(listOf(android.net.Uri.fromFile(file)),target)
                        // Reproduce fast provider completion before this UI turn drains.
                        Thread.sleep(120)
                        check(Hub.transfers().count{it.name==file.name}==1,"Expected exactly one visible picker row")
                    }
                    waitFor("offline selection sent",35){Hub.transfers().any{it.name==file.name && it.state=="done"}}
                } finally { file.delete() }
            }
            test("photo queued offline sends automatically and retains its name") {
                ui { Hub.disconnect() }; waitFor("offline before share"){Hub.state==Hub.State.OFF}
                val photo=File(act.cacheDir,"qa-photo-source.bin").apply{writeBytes(ByteArray(900000){(it%239).toByte()})}
                ui { check(Hub.sendUri(android.net.Uri.fromFile(photo),"Фото QA очередь.jpg"),"Share accepted offline") }
                waitFor("photo automatically sent",35){Hub.transfers().any{it.name=="Фото QA очередь.jpg" && it.state=="done"}}
                photo.delete()
            }
            test("photo upload resumes after an interrupted data stream") {
                val uploadName="QA interrupted "+java.util.UUID.randomUUID()+".jpg"
                val photo=File(act.cacheDir,"qa-interrupted.bin").apply{writeBytes(ByteArray(8*1024*1024){(it%251).toByte()})}
                var interrupted=false
                val breaker=object:Hub.Observer { override fun onHub(ev:String,data:Any?) {
                    if(ev=="transfer" && data is Transfer && data.name==uploadName && data.done>0 && data.done<data.size && !interrupted) {
                        interrupted=true
                        Hub.conn?.let { connection -> Hub.work.execute { runCatching { (PcConnection::class.java.getDeclaredField("socket").apply{isAccessible=true}.get(connection) as java.net.Socket).close() } } }
                    }
                } }
                ui { Hub.observe(breaker); Hub.sendUri(android.net.Uri.fromFile(photo),uploadName) }
                try {
                    waitFor("interrupted photo completes",60){Hub.transfers().any{it.name==uploadName && it.state=="done"}}
                    check(interrupted,"Actual TCP stream interrupted during upload")
                } finally { ui { Hub.unobserve(breaker) }; photo.delete() }
            }
            ui { Hub.unobserve(observer); Hub.disconnect() }
        } catch(error:Throwable) { report+="FATAL ${error.javaClass.simpleName}: ${error.message}" }
        File(folder,"report.txt").writeText(report.joinToString("\n"))
        finish(if(report.any { it.startsWith("FAIL") || it.startsWith("FATAL") }) Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply { putString("stream",report.joinToString("\n")+"\n") })
    }
}
