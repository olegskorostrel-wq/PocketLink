package com.pocketlink.app

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat

class MainActivity : ComponentActivity(), Hub.Observer {

    private lateinit var pages: List<Page>
    private lateinit var content: FrameLayout
    private val pointerNotice = PointerNotice(this)
    internal val powerConfirmation = PowerConfirmation(this)
    internal fun pointerProblem(reason: String) =
        pointerNotice.show((utility as? ScreenPage)?.noticeContainer ?: content, reason)
    internal fun pointerRecovered(reason: String) = pointerNotice.clear(reason)
    private lateinit var dot: View
    private lateinit var statusText: TextView
    private class NavItem(val pill: FrameLayout, val img: ImageView, val label: TextView) {
        // Reserve the wider typeface so switching sections doesn't move adjacent icons.
        val fullWidth = android.text.TextPaint(label.paint).run {
            val name = label.text.toString()
            val regular = measureText(name)
            typeface = UI_MEDIUM
            kotlin.math.ceil(maxOf(regular, measureText(name))).toInt() +
                label.paddingLeft + label.paddingRight + label.context.dp(2)
        }
    }
    private val navItems = mutableListOf<NavItem>()
    private lateinit var topBar: View
    private lateinit var navigationBar: View
    private lateinit var functionSettings: View
    private lateinit var backButton:View
    private val utilityHistory=java.util.ArrayDeque<Page>()
    private var navTargets=listOf(0,1,2,3,4)
    private lateinit var statusPill: View
    private var current = -1
    private var utility: Page? = null
    private lateinit var updateBanner:UpdateBanner
    private var updateScreenImmersive=false
    private var keyboardOpen = false
    private var imeVisible = false
    fun updateNoticeAllowed() = !updateScreenImmersive && !imeVisible && utility !is UpdatesPage && utility !is SetupPage
    private var utilityOrigin = 4
    private var lastOrientation = 0
    private var lastFontScale = 0f
    private val capturedVolumeKeys = mutableMapOf<Int, PcConnection?>()
    private var lastVolumeCommandAt = Long.MIN_VALUE / 2

    private val clipboard by lazy { getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    private var lastSentClip: String? = null
    private val fileShares by lazy { androidx.lifecycle.ViewModelProvider(this)[PendingFileShares::class.java] }
    private val textShare by lazy { TextSharePrompt(this) }
    private var canShowShares = false
    private var feedback: Toast? = null
    internal fun clearFeedback() { feedback?.cancel(); feedback = null }
    private var pickerPc: String? = null
    private var shareDialog: android.app.AlertDialog? = null
    private var permCallback: (() -> Unit)? = null

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { pushLocalClipboard() }

    private val pickFilesLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = pickerPc
        pickerPc = null
        if (uris.isNotEmpty()) queuePickedFiles(uris, target)
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val cb = permCallback
        permCallback = null
        cb?.invoke()
    }

    private fun selectRecipient(): String? {
        val target = Hub.shareDestination()
        if (target == null) {
            android.app.AlertDialog.Builder(this).setTitle("Сначала подключите компьютер")
                .setMessage("Для отправки на ПК нужно один раз связать устройства. Другому телефону можно передать файлы без компьютера.")
                .setPositiveButton("Подключить ПК") { _, _ -> showDevices() }
                .setNegativeButton("Отмена", null).show()
        }
        return target
    }

    private fun showTransfers() {
        val page = (utility ?: pages.getOrNull(current)) as? FilesPage
        if (page != null) page.openTransfers() else openUtility(FilesPage(this).apply { openTransfers() })
    }

    internal fun queuePickedFiles(uris: List<Uri>, target: String?) {
        if (target == null || target != Hub.shareDestination()) {
            Hub.toast("Получатель изменился. Выберите файлы заново.")
            return
        }
        var accepted = 0
        for (uri in uris) {
            if (!Hub.sendUri(uri, destination = target)) break
            accepted++
        }
        showQueuedFiles(accepted, uris.size)
    }

    private fun showQueuedFiles(accepted: Int, requested: Int) {
        if (accepted > 0) showTransfers()
        if (accepted in 1 until requested) Hub.toast("Принято на подготовку: $accepted из $requested. Остальные файлы не добавлены.")
    }

    fun pickFiles() {
        pickerPc = selectRecipient() ?: return
        pickFilesLauncher.launch(arrayOf("*/*"))
    }

    private val scenarioImport = registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)Thread{
            runCatching{
                val bytes=contentResolver.openInputStream(uri)?.use{source->val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192);while(out.size()<=256000){val n=source.read(buffer,0,minOf(buffer.size,256001-out.size()));if(n<0)break;out.write(buffer,0,n)};out.toByteArray()}?:error("Не удалось прочитать файл")
                require(bytes.size<=256000){"Файл сценариев больше 256 КБ"}
                val envelope=org.json.JSONObject(bytes.toString(Charsets.UTF_8));require(envelope.optInt("version")==1){"Неизвестный формат"}
                val array=envelope.getJSONArray("rules");val imported=ScenarioRules.objects(array);require(imported.size==array.length()&&imported.size<=40)
                imported.forEach(ScenarioRules::validate);val ids=imported.associate{it.getString("id") to java.util.UUID.randomUUID().toString()};require(ids.size==imported.size)
                imported.forEach{rule->rule.put("id",ids.getValue(rule.getString("id"))).put("enabled",false)
                    for(branch in listOf("then","else"))ScenarioRules.objects(rule.optJSONArray(branch)?:org.json.JSONArray()).filter{it.optString("type")=="scenario"}.forEach{a->a.put("id",ids[a.getString("id")]?:"missing-import-target")}}
                runOnUiThread{android.app.AlertDialog.Builder(this).setTitle("Импортировать ${imported.size} сценариев?")
                    .setMessage("Сценарии будут добавлены выключенными. Проверьте действия и разрешения перед включением.").setNegativeButton("Отмена",null).setPositiveButton("Добавить"){_,_->
                        runCatching{Automation.save(Automation.rules()+imported)}.onSuccess{Hub.toast("Сценарии импортированы")}.onFailure{Hub.toast(it.message?:"Не удалось импортировать")}}
                    .show()}
            }.onFailure{runOnUiThread{Hub.toast(it.message?:"Ошибка файла сценариев")}}
        }.start()
    }
    private val scenarioExport = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        if(uri!=null)Thread{runCatching{
            val text=org.json.JSONObject().put("version",1).put("rules",org.json.JSONArray(Automation.rules())).toString(2)
            contentResolver.openOutputStream(uri,"wt")?.use{it.write(text.toByteArray(Charsets.UTF_8))}?:error("Не удалось записать файл")
        }.onSuccess{runOnUiThread{Hub.toast("Сценарии экспортированы")}}.onFailure{runOnUiThread{Hub.toast("Ошибка экспорта")}}}.start()
    }
    fun importScenarios()=scenarioImport.launch(arrayOf("application/json","text/plain","application/octet-stream"))
    fun exportScenarios()=scenarioExport.launch("PocketLink-сценарии.json")

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val target = pickerPc
        pickerPc = null
        if (uri != null) {
            if (target == null || target != Hub.shareDestination()) {
                Hub.toast("Получатель изменился. Выберите папку заново.")
                return@registerForActivityResult
            }
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Hub.sendFolder(uri, target)
            showTransfers()
        }
    }

    fun pickFolder() {
        pickerPc = selectRecipient() ?: return
        folderPicker.launch(null)
    }

    private val pairingScanner = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { result ->
        val contents = result.contents ?: return@registerForActivityResult
        try {
            val payload = org.json.JSONObject(contents)
            val host = payload.getString("host")
            val code = payload.getString("code")
            if (host.isBlank() || host.length > 255 || !code.matches(Regex("[0-9]{6}\\.[0-9a-fA-F]{64}"))) {
                Hub.toast("Это не код PocketLink")
            } else Hub.connect(host, code)
        } catch (_: Exception) { Hub.toast("Это не код PocketLink") }
    }

    fun scanPairing() {
        pairingScanner.launch(com.journeyapps.barcodescanner.ScanOptions()
            .setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
            .setPrompt("Наведите камеру на QR в окне PocketLink на ПК")
            .setBeepEnabled(false).setOrientationLocked(false))
    }

    private var helperScannerCallback:((String)->Unit)?=null
    private val helperScanner=registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()){result->
        val callback=helperScannerCallback;helperScannerCallback=null
        result.contents?.let{callback?.invoke(it)}
    }
    fun scanHelper(prompt:String="QR только от вашего сервера включения PocketLink",callback:(String)->Unit){
        helperScannerCallback=callback
        helperScanner.launch(com.journeyapps.barcodescanner.ScanOptions().setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
            .setPrompt(prompt).setBeepEnabled(false).setOrientationLocked(false))
    }

    fun askPerms(perms: Array<String>, then: () -> Unit) {
        val missing = perms.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) { then(); return }
        permCallback = then
        permLauncher.launch(missing.toTypedArray())
    }

    // ---------- жизненный цикл ----------

    override fun attachBaseContext(newBase: Context) {
        Prefs.init(newBase)
        if (Prefs.themeMode == "system") { super.attachBaseContext(newBase); return }
        val config = android.content.res.Configuration()
        when (Prefs.themeMode) {
            "dark" -> config.uiMode = (config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or android.content.res.Configuration.UI_MODE_NIGHT_YES
            "light" -> config.uiMode = (config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or android.content.res.Configuration.UI_MODE_NIGHT_NO
        }
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val systemDark = (newConfig.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val activeScreen = utility ?: if (::pages.isInitialized) pages.getOrNull(current) else null
        if (activeScreen is TabletPage && newConfig.fontScale == lastFontScale && !(Prefs.themeMode == "system" && systemDark != T.dark)) {
            lastOrientation = newConfig.orientation
            activeScreen.orientationChanged()
            return
        }
        if (activeScreen is ScreenPage && newConfig.fontScale == lastFontScale && !(Prefs.themeMode == "system" && systemDark != T.dark)) {
            lastOrientation = newConfig.orientation; activeScreen.orientationChanged(); return
        }
        if ((Prefs.themeMode == "system" && systemDark != T.dark) || newConfig.orientation != lastOrientation || newConfig.fontScale != lastFontScale) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(when (Prefs.themeAccent) {
            "blue" -> R.style.Theme_PocketLink_Blue
            "green" -> R.style.Theme_PocketLink_Green
            "orange" -> R.style.Theme_PocketLink_Orange
            "pink" -> R.style.Theme_PocketLink_Pink
            "graphite" -> R.style.Theme_PocketLink_Graphite
            else -> R.style.Theme_PocketLink
        })
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        Hub.init(this)
        T.update(this)
        lastOrientation = resources.configuration.orientation
        lastFontScale = resources.configuration.fontScale
        Notifier.createChannels(this)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(T.bg))
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !T.dark
            isAppearanceLightNavigationBars = !T.dark
        }

        pages = listOf(HomePage(this), ControlPage(this), FilesPage(this), ScenarioHubPage(this), ModuleHubPage(this))
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(buildLayout())

        if (!fileShares.restore(savedInstanceState))
            window.decorView.post { Hub.toast("Файлы не отправлены. Выберите их ещё раз.") }
        // An existing share is already retained or restored above.
        if (savedInstanceState == null) collectShare(intent)
        else {
            pickerPc = savedInstanceState.getString("picker_pc")
            if (savedInstanceState.getBoolean("pending_shared_text") && !textShare.hasPending)
                window.decorView.post { Hub.toast("Текст не отправлен. Поделитесь им ещё раз.") }
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if ((utility as? TabletPage)?.back() == true) return
                if ((utility as? ScreenPage)?.hideKeyboard() == true) return
                if (((utility ?: pages.getOrNull(current)) as? FilesPage)?.goUp() == true) return
                if (utility != null) navigateBack()
                else if (current != 0) select(0)
                else finish()
            }
        })
        AppUpdates.schedule(this)
        if (savedInstanceState?.getBoolean("file_clipboard") == true) (pages[2] as FilesPage).openClipboard()
        select(if (savedInstanceState != null) savedInstanceState.getInt("tab", 0).coerceIn(0, 4) else 0)
        if (intent.getBooleanExtra("open_updates", false)) { intent.removeExtra("open_updates"); openUtility(UpdatesPage(this)) }
        else if(!SetupState.complete(this)&&intent.action!=Intent.ACTION_SEND&&intent.action!=Intent.ACTION_SEND_MULTIPLE)openUtility(SetupPage(this))
        else savedInstanceState?.getStringArrayList("connection_pages")?.let { restoreConnectionPages(it) }
    }

    // Only keep navigation identifiers across recreation. A PIN, a draft connection key,
    // a search query and live controls must never be serialized into this list.
    private fun connectionPageId(page: Page): String? = when (page) {
        is DevicePage -> "settings/" + page.destination
        is RelaySettingsPage -> page.selectedId?.let { "relay/$it" }
        is FunctionDirectoryPage -> "directory"
        is DesktopPage -> "desktop"
        is ClipboardEditorPage -> "clipboard/" + page.pcId
        is FilesPage -> when {
            page.showingClipboard -> "files/clipboard"
            page.showingTransfers -> "files/transfers"
            else -> null
        }
        is YouTubePage -> "youtube"
        is UpdatesPage -> "updates"
        is TabletPage -> "tablet"
        is RemotePage -> "remote/" + page.section
        else -> null
    }

    private fun restoreConnectionPages(ids: List<String>) {
        val pagesToRestore = ids.takeLast(13).mapNotNull { route ->
            when {
                route.startsWith("settings/") -> DevicePage(this, route.substringAfter('/'))
                route.startsWith("relay/") -> Prefs.pcById(route.substringAfter('/'))?.takeIf { it.key != null }
                    ?.let { RelaySettingsPage(this, it.fingerprint) }
                route.startsWith("remote/") && Modules.enabled(this,"remote") && Hub.remoteModuleEnabled("remote") ->
                    route.substringAfter('/').toIntOrNull()?.takeIf { it in 0..2 }
                        ?.let { section -> RemotePage(this).apply { openSection(section) } }
                route == "directory" -> FunctionDirectoryPage(this)
                route == "desktop" && Modules.available(this,"desktop") -> DesktopPage(this)
                route == "files/clipboard" -> FilesPage(this).apply { openClipboard() }
                route == "files/transfers" -> FilesPage(this).apply { openTransfers() }
                route.startsWith("clipboard/") -> Prefs.clipboardTarget(route.substringAfter('/'))
                    ?.let { ClipboardEditorPage(this, it.first, it.second) }
                route == "tablet" && Modules.enabled(this,"tablet") -> TabletPage(this)
                route == "youtube" && Modules.available(this,"youtube") -> YouTubePage(this)
                // Never restore permission to start a download or open an installer.
                route == "updates" -> UpdatesPage(this)
                else -> null
            }
        }
        val visible = pagesToRestore.lastOrNull() ?: return
        // Do not start background work for pages lower in the Back stack.
        utilityHistory.addAll(pagesToRestore.dropLast(1))
        openUtility(visible)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", if (current < 0) utilityOrigin else current)
        outState.putBoolean("file_clipboard", (pages[2] as FilesPage).showingClipboard)
        utility?.let { page ->
            val trail = (utilityHistory.toList() + page).map(::connectionPageId)
            val safe = trail.drop(trail.indexOfLast { it == null } + 1).filterNotNull()
            if (safe.isNotEmpty()) outState.putStringArrayList("connection_pages", ArrayList(safe))
        }
        fileShares.save(outState)
        outState.putString("picker_pc", pickerPc)
        if (textShare.hasPending) outState.putBoolean("pending_shared_text", true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        collectShare(intent)
        if (intent.getBooleanExtra("open_updates", false)) { intent.removeExtra("open_updates"); openUtility(UpdatesPage(this)) }
        flushShares()
    }

    override fun onStart() {
        super.onStart()
        runCatching{ScenarioSchedule.reconcile(this,true)}.onFailure{Automation.scheduleError(it)}
        if(Automation.needsBackground()&&!AutomationService.running)Automation.refresh()
        Hub.uiVisible = true
        if (PhoneCameraService.active) Hub.emit("camera.visibility")
        Hub.foreground()
        Features.sharingChanged()
        Hub.observe(this)
        canShowShares = true
        flushShares()
        clipboard.addPrimaryClipChangedListener(clipListener)
        updateStatus()
        if (utility !is UpdatesPage && AppUpdates.automaticDue(this)) {
            val app = applicationContext
            Hub.work.execute { AppUpdates.automaticCheck(app) }
        }
        pages.getOrNull(current)?.onShow()
        utility?.onShow()
        Hub.sendAppearance()
    }

    override fun onStop() {
        powerConfirmation.clear()
        pointerNotice.clear()
        canShowShares = false
        clearFeedback()
        textShare.hide()
        shareDialog?.dismiss(); shareDialog = null
        capturedVolumeKeys.clear()
        Hub.uiVisible = false
        Hub.unobserve(this)
        if (PhoneCameraService.active) Hub.emit("camera.visibility")
        clipboard.removePrimaryClipChangedListener(clipListener)
        pages.getOrNull(current)?.onHide()
        utility?.onHide()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        handleVolumeKey(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        handleVolumeKey(event) || super.onKeyUp(keyCode, event)

    private fun handleVolumeKey(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (key != KeyEvent.KEYCODE_VOLUME_UP && key != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (!Prefs.pcVolumeKeys && key !in capturedVolumeKeys) return false
        // Consume both halves of a press: a failed PC connection must never change phone volume.
        if (event.action == KeyEvent.ACTION_UP) {
            capturedVolumeKeys.remove(key)
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val first = event.repeatCount == 0
            val pc = Hub.conn
            if (first) capturedVolumeKeys[key] = pc
            // A held key must never resume on a different PC or after permission returns.
            if (!Prefs.pcVolumeKeys || event.isCanceled || pc == null || pc !== capturedVolumeKeys[key] ||
                Hub.state != Hub.State.ONLINE || !Hub.can("audio")) {
                capturedVolumeKeys[key] = null
                if (first && !event.isCanceled) Hub.toast(
                    if (pc == null || Hub.state != Hub.State.ONLINE) "Нет связи с ПК"
                    else "Разрешите управление звуком в PocketLink на ПК")
                return true
            }
            if (first || event.eventTime - lastVolumeCommandAt >= 150) {
                lastVolumeCommandAt = event.eventTime
                pc.sendJson(org.json.JSONObject().put("t", "media").put("cmd", if (key == KeyEvent.KEYCODE_VOLUME_UP) "volup" else "voldown"))
            }
        }
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android 10+ отдаёт буфер обмена только приложению в фокусе: проверяем при возврате
        if (hasFocus) pushLocalClipboard()
        else {
            capturedVolumeKeys.clear()
            (utility as? RemotePage)?.cancelPointer()
            (utility as? ScreenPage)?.cancelPointer()
        }
    }

    // ---------- интерфейс ----------

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(T.bg) }

        // нижняя навигация собирается первой: системный отступ снизу отдаётся ей, чтобы фон доходил до края экрана
        val navWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(T.panel)
        }
        navWrap.addView(View(this).apply { setBackgroundColor(T.line) }, LinearLayout.LayoutParams(-1, 1))
        val nav = object : LinearLayout(this@MainActivity) {
            init {
                orientation = HORIZONTAL
                setPadding(context.dp(4), context.dp(6), context.dp(4), context.dp(6))
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                val minimum = context.dp(54)
                val equal = available / childCount.coerceAtLeast(1)
                val allFit = navItems.sumOf { maxOf(minimum, it.fullWidth) } <= available
                val equalFit = navItems.all { it.fullWidth <= equal }
                for ((i, item) in navItems.withIndex()) {
                    val button = getChildAt(i)
                    val params = button.layoutParams as LinearLayout.LayoutParams
                    item.label.visibility = if (allFit || button.isSelected) VISIBLE else GONE
                    // Give long labels their measured width before distributing spare space.
                    params.width = when {
                        equalFit -> 0
                        allFit -> maxOf(minimum, item.fullWidth)
                        button.isSelected -> minOf(item.fullWidth, available - context.dp(48) * (childCount - 1)).coerceAtLeast(0)
                        else -> context.dp(48)
                    }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        populateNavigation(nav)
        navWrap.addView(nav)

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            val keyboardUp = keyboard.bottom > bars.bottom
            // A floating or fullscreen IME can be visible without reserving any bottom space.
            val typing = keyboardUp || insets.isVisible(WindowInsetsCompat.Type.ime())
            if (imeVisible != typing) {
                imeVisible = typing
                if (::updateBanner.isInitialized) updateBanner.refresh()
            }
            if (keyboardOpen != keyboardUp) {
                keyboardOpen = keyboardUp
                updateChromeVisibility()
            }
            view.setPadding(bars.left, bars.top, bars.right, if (keyboardUp) keyboard.bottom else if (shortPanel()) bars.bottom else 0)
            navWrap.setPadding(0, 0, 0, if (keyboardUp) 0 else bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        // верхняя строка: название слева, состояние связи плашкой справа
        val brand = tv(this, "PocketLink", 18f, T.text, true).apply { setSingleLine() }
        val top = object : LinearLayout(this@MainActivity) {
            init {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(8))
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // Use actual glyph widths, including large text and the buttons present on this page.
                val room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight -
                    context.dp(44 + (if (backButton.visibility == VISIBLE) 48 else 0) +
                        (if (functionSettings.visibility == VISIBLE) 44 else 0) + 44)
                val standard = when (Hub.state) {
                    Hub.State.ONLINE -> "Подключено"
                    Hub.State.CONNECTING -> "Подключаюсь…"
                    Hub.State.OFF -> "Нет связи"
                }
                // Home already shows the full computer name next to its connection type.
                val name = if (Hub.state == Hub.State.ONLINE && current != 0) Hub.pcName.trim() else ""
                val brandWidth = brand.paint.measureText(brand.text.toString()) + context.dp(10)
                val labelWidth = statusText.paint.measureText(standard)
                val showBrand = brandWidth + labelWidth <= room
                brand.visibility = if (showBrand) VISIBLE else GONE
                val available = if (showBrand) room - brandWidth else room.toFloat()
                val label = when {
                    name.isNotEmpty() && name.length <= 64 && name.none { it.isISOControl() } &&
                        statusText.paint.measureText(name) <= available -> name
                    labelWidth <= available -> standard
                    Hub.state == Hub.State.ONLINE -> "В сети"
                    Hub.state == Hub.State.CONNECTING -> "Связь…"
                    else -> standard
                }
                if (statusText.text.toString() != label) statusText.text = label
                val pillWidth = context.dp(44) + statusText.paint.measureText(label)
                statusPill.layoutParams.width =
                    kotlin.math.ceil(pillWidth).toInt().coerceAtMost(available.toInt().coerceAtLeast(0) + context.dp(44))
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        backButton=iconBtn(this,R.drawable.ic_arrow_back,40){navigateBack()}.apply{contentDescription="Назад";visibility=View.GONE}
        top.addView(backButton, lp(dp(40), dp(40), r = 8, ctx = this))
        top.addView(brand, lp(-2, -2, r = 8, ctx = this))
        val pill = hbox(this).apply {
            setPadding(dp(12), dp(7), dp(14), dp(7))
            minimumHeight = dp(40)
            background = ripple(roundBg(T.panel, 18, this@MainActivity, T.line, 1))
            setOnClickListener { showDevices() }
        }
        statusPill = pill
        dot = View(this).apply { background = roundBg(T.muted, 6, this@MainActivity) }
        pill.addView(dot, lp(dp(8), dp(8), r = 8, ctx = this))
        statusText = tv(this, "Нет связи", 13f, T.text, true).apply {
            maxLines = 2
        }
        pill.addView(statusText, lp(0, weight = 1f))
        top.addView(View(this), lp(0, 0, 1f))
        top.addView(pill, lp(-2))
        topBar = top
        val gear = iconBtn(this,R.drawable.ic_tune,40,T.accent){ (utility ?: pages.getOrNull(current))?.openSettings() }.apply{contentDescription="Настройки текущей функции"}
        functionSettings = gear
        top.addView(gear, lp(dp(40), dp(40), l = 4, ctx = this))
        top.addView(iconBtn(this,R.drawable.ic_settings,40){showSettings()}.apply{contentDescription="Общие настройки"},lp(dp(40),dp(40),l=4,ctx=this))
        root.addView(top)
        updateBanner=UpdateBanner(this)
        root.addView(updateBanner)

        content = FrameLayout(this)
        for (p in pages) content.addView(p.root, FrameLayout.LayoutParams(-1, -1).also { p.root.visibility = View.GONE })
        root.addView(content, lp(h = 0, weight = 1f))
        navigationBar = navWrap
        root.addView(navWrap)
        return root
    }

    fun refreshNavigation() = populateNavigation((navigationBar as LinearLayout).getChildAt(1) as LinearLayout)

    private fun populateNavigation(nav:LinearLayout){
        val items = listOf("Главная" to R.drawable.ic_home, "Управление" to R.drawable.ic_pointer, "Файлы" to R.drawable.ic_folder,
            "Сценарии" to R.drawable.ic_automation, "Модули" to R.drawable.ic_modules)
        navItems.clear();nav.removeAllViews()
        navTargets=DashboardPrefs.nav(this).filter{it!=3||Modules.enabled(this,"automation")}
        navTargets.forEach { i ->
            val(name,icon)=items[i]
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(2), 0, dp(2))
                minimumHeight = dp(56)
                background = ripple(roundBg(0, 14, this@MainActivity))
                contentDescription = name
                setOnClickListener { select(i) }
            }
            val pill = FrameLayout(this)
            val img = ImageView(this).apply { setImageResource(icon) }
            pill.addView(img, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            val label = tv(this, name, 11f, T.muted).apply {
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(3), dp(2), 0)
                includeFontPadding = false
            }
            col.addView(pill, LinearLayout.LayoutParams(dp(54), dp(34)))
            col.addView(label, LinearLayout.LayoutParams(-1, -2))
            navItems += NavItem(pill, img, label)
            nav.addView(col, lp(0, weight = 1f))
        }
        paintNavigation(activeTab())
    }

    // A shortcut can open the same screen as a tab. Keep the true origin for Back.
    private fun activeTab() = when {
        current >= 0 -> current
        (utility is FilesPage || utility is ClipboardEditorPage) && 2 in navTargets -> 2
        else -> utilityOrigin
    }

    private fun paintNavigation(selected:Int){
        navItems.forEachIndexed { idx,item->
            val on=navTargets[idx]==selected;val color=if(on)T.accent else T.muted
            item.img.imageTintList=ColorStateList.valueOf(color);item.label.setTextColor(color)
            item.label.typeface=if(on)UI_MEDIUM else android.graphics.Typeface.DEFAULT
            val column=item.label.parent as View
            if (column.isSelected != on) column.requestLayout()
            column.isSelected=on
            item.pill.background=if(on)roundBg(T.accentSoft,16,this)else null
        }
    }
    private fun select(i: Int) {
        pages.getOrNull(i)?.let{page->Modules.id(page)?.let{if(!Modules.allow(this,it))return}}
        utility?.let { it.onHide(); content.removeView(it.root) }
        utilityHistory.clear()
        utility = null
        if (i == current) return
        pages.getOrNull(current)?.let { it.onHide(); it.root.visibility = View.GONE }
        current = i
        pages[i].root.visibility = View.VISIBLE
        pages[i].onShow()
        updateFunctionSettings()
        if (pages[i] !is ScreenPage) setScreenImmersive(false)
    }

    fun showCommands() = if (utility is ShortcutCatalogPage) navigateBack() else openUtility(ToolsPage(this))
    fun showSettings() = openUtility(DevicePage(this))
    fun showDevices() {
        if ((utility as? DevicePage)?.showsDevices == true) {
            utility?.root?.scrollTo(0, 0)
            return
        }
        openUtility(DevicePage(this, "Устройства"))
    }
    fun navigateBack(){
        while (utilityHistory.isNotEmpty()) {
            val module = Modules.id(utilityHistory.peekLast()) ?: break
            if (Modules.available(this,module)) break
            utilityHistory.removeLast()
        }
        if(utilityHistory.isEmpty()){
            select(if (utilityOrigin==3 && !Modules.enabled(this,"automation")) 0 else utilityOrigin.coerceIn(0,4))
            return
        }
        utility?.let{it.onHide();content.removeView(it.root)}
        val previous=utilityHistory.removeLast();utility=previous
        content.addView(previous.root,FrameLayout.LayoutParams(-1,-1));previous.onShow();updateFunctionSettings()
        if(previous !is ScreenPage)setScreenImmersive(false)
    }

    fun openUtility(page: Page) {
        Modules.id(page)?.let{if(!Modules.allow(this,it))return}
        if (current >= 0) utilityOrigin = current
        pages.getOrNull(current)?.let { it.onHide(); it.root.visibility = View.GONE }
        utility?.let { it.onHide(); content.removeView(it.root) }
        utility?.let {
            // Moving to the newly selected PC replaces the old editor, so Back still leads to the clipboard.
            if (it !is ClipboardEditorPage || page !is ClipboardEditorPage) utilityHistory.addLast(it)
            while (utilityHistory.size>12) utilityHistory.removeFirst()
        }
        utility = page
        current = -1
        content.addView(page.root, FrameLayout.LayoutParams(-1, -1))
        page.onShow()
        page.root.alpha=0f;page.root.animate().alpha(1f).setDuration(140).start()
        updateFunctionSettings()
        if (page !is ScreenPage) setScreenImmersive(false)
    }

    private fun updateFunctionSettings() {
        powerConfirmation.clear()
        pointerNotice.clear()
        topBar.requestLayout()
        paintNavigation(activeTab())
        if(::backButton.isInitialized)backButton.visibility=if(utility!=null)View.VISIBLE else View.GONE
        val active=utility ?: pages.getOrNull(current)
        if (::functionSettings.isInitialized) functionSettings.visibility = if (active?.hasSettings == true && active !is HomePage) View.VISIBLE else View.GONE
    }
    private fun shortPanel() = resources.configuration.let {
        when (utility) {
            is ScreenPage -> it.screenHeightDp < 420
            is RemotePage, is ClipboardEditorPage -> it.screenHeightDp < 480 || (it.screenHeightDp <= 640 && it.fontScale >= 1.25f)
            is ToolsPage, is FunctionDirectoryPage -> it.screenHeightDp < 480
            else -> false
        }
    }

    private fun updateChromeVisibility() {
        if (!::topBar.isInitialized || !::navigationBar.isInitialized) return
        val hideBoth = updateScreenImmersive || utility is SetupPage
        // On short screens keep Back above the controls, then give the IME its own row.
        topBar.visibility = if (hideBoth || (keyboardOpen && shortPanel())) View.GONE else View.VISIBLE
        navigationBar.visibility = if (hideBoth || keyboardOpen || shortPanel()) View.GONE else View.VISIBLE
    }

    fun setScreenImmersive(enabled: Boolean, hideSystemBars: Boolean = enabled) {
        updateScreenImmersive=enabled
        if(::updateBanner.isInitialized)updateBanner.refresh()
        if (!::topBar.isInitialized || !::navigationBar.isInitialized) return
        updateChromeVisibility()
        ViewCompat.requestApplyInsets(window.decorView)
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        // In portrait the IME needs focus. Entering Android immersive mode here
        // launches the first-use tutorial over the keyboard on some phones.
        if (hideSystemBars) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun updateStatus() {
        if (!::statusText.isInitialized) return
        val color = when (Hub.state) {
            Hub.State.ONLINE -> T.ok
            Hub.State.CONNECTING -> T.accent
            Hub.State.OFF -> T.muted
        }
        (dot.background as? GradientDrawable)?.setColor(color)
        topBar.requestLayout()
        statusText.setTextColor(if (Hub.state == Hub.State.OFF) T.muted else T.text)
        statusPill.contentDescription = "PocketLink: " + when (Hub.state) {
            Hub.State.ONLINE -> "подключено" + Hub.pcName.takeIf { it.isNotBlank() }?.let { ", $it" }.orEmpty()
            Hub.State.CONNECTING -> "подключаюсь"
            Hub.State.OFF -> "нет связи с ПК"
        }
    }

    override fun onHub(ev: String, data: Any?) {
        if (ev == "state" || ev == "config") powerConfirmation.reconcile()
        if (ev == "json" && data is org.json.JSONObject && data.optString("t") == "denied" &&
            data.optString("what") == "power") powerConfirmation.clear()
        when (ev) {
            "toast" -> {
                clearFeedback()
                feedback = Toast.makeText(this, data as? String ?: "", Toast.LENGTH_SHORT).apply { show() }
            }
            "json" -> {
                val msg = data as? org.json.JSONObject
                if (msg != null && msg.optString("t") == "denied" && msg.optString("what") == "mouse" &&
                    Hub.state == Hub.State.ONLINE) {
                    val source = msg.optString("source")
                    if ((source == "remote" && (utility is RemotePage || (utility as? ScreenPage)?.padActive == true)) ||
                        (source == "screen" && utility is ScreenPage))
                        pointerProblem(msg.optString("reason"))
                }
            }
            "state" -> {
                pointerNotice.clear()
                updateStatus()
                if (Hub.state == Hub.State.ONLINE || textShare.hasPending) flushShares()
                if (Hub.state == Hub.State.ONLINE) pushLocalClipboard()
            }
            "config" -> {
                if (textShare.hasPending) flushShares()
                updateStatus()
                val module=utility?.let{Modules.id(it)}
                if(module!=null&&module!="automation"&&module!="tablet"&&!Hub.remoteModuleEnabled(module))select(0)
                else (utility?:pages.getOrNull(current)).let{if(it is ControlPage||it is ModuleHubPage||it is ScenarioHubPage)it.onShow()}
            }
            "modules" -> {
                refreshNavigation()
                if(current==3&&!Modules.enabled(this,"automation")||utility?.let{Modules.id(it)?.let{id->!Modules.enabled(this,id)}}==true)select(0)
                else (utility?:pages.getOrNull(current))?.onShow()
            }
        }
        if ((ev == "state" || ev == "config") && (Hub.state != Hub.State.ONLINE || !Hub.can("audio")))
            capturedVolumeKeys.keys.toList().forEach { capturedVolumeKeys[it] = null }
        for (p in pages) p.onHub(ev, data)
        utility?.onHub(ev, data)
    }

    // ---------- буфер обмена ----------

    private fun pushLocalClipboard() {
        if (!Prefs.clipAuto || Hub.state != Hub.State.ONLINE) return
        val text = Hub.readClipboard(clipboard) ?: return
        if (text != lastSentClip && Hub.sendClipboard(text)) lastSentClip = text
    }

    // ---------- «Поделиться» ----------

    private fun collectShare(i: Intent?) {
        i ?: return
        when (i.action) {
            Intent.ACTION_SEND -> {
                val stream = streamOf(i)
                if (stream != null) fileShares.add(listOf(stream))
                else i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { text ->
                    textShare.add(text.toString())
                    i.removeExtra(Intent.EXTRA_TEXT)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> fileShares.add(streamsOf(i))
        }
        // intent разобран: убираем, чтобы не отправить повторно при пересоздании
        i.action = null
    }

    @Suppress("DEPRECATION")
    private fun streamOf(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streamsOf(i: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)) ?: emptyList()

    private fun shareTitle(count: Int): String {
        if (count == 1) return "Куда передать файл?"
        val noun = when {
            count % 100 in 11..14 -> "файлов"
            count % 10 == 1 -> "файл"
            count % 10 in 2..4 -> "файла"
            else -> "файлов"
        }
        return "Куда передать $count\u00a0$noun?"
    }

    internal fun flushShares() {
        if (!canShowShares) return
        val uris = fileShares.current
        if (uris != null) {
            textShare.hide()
            if (shareDialog?.isShowing == true) return
            val targets = FileShareTargets(this)
            fun finishChoice(sender: android.content.DialogInterface): Boolean {
                if (shareDialog !== sender || !fileShares.finish(uris)) return false
                shareDialog = null
                if (fileShares.hasPending || textShare.hasPending) window.decorView.post { flushShares() }
                return true
            }
            shareDialog = android.app.AlertDialog.Builder(this)
                .setTitle(shareTitle(uris.size))
                .setAdapter(targets) { sender, which ->
                    if (!finishChoice(sender)) return@setAdapter
                    val choice = targets.getItem(which)
                    when {
                        choice.nearby -> startActivity(Intent(this, NearbyActivity::class.java)
                            .putParcelableArrayListExtra("nearbyUris", uris).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        choice.pc != null -> showQueuedFiles(Hub.queueSharedFiles(uris, choice.pc), uris.size)
                        else -> showDevices()
                    }
                }
                .setNegativeButton("Отмена") { dialog,_ -> dialog.cancel() }
                .setOnCancelListener { finishChoice(it) }.show()
            return
        }
        if (textShare.hasPending) textShare.show()
    }
}
