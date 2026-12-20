package com.pocketlink.app

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import android.graphics.Bitmap
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.Locale

class NearbyActivity:ComponentActivity(){
    override fun attachBaseContext(base:android.content.Context){
        Prefs.init(base)
        if(Prefs.themeMode=="system"){super.attachBaseContext(base);return}
        val config=android.content.res.Configuration(base.resources.configuration)
        config.uiMode=(config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if(Prefs.themeMode=="dark")android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
        super.attachBaseContext(base.createConfigurationContext(config))
    }
    private lateinit var body:LinearLayout
    private lateinit var status:TextView
    private lateinit var receiver:TextView
    private lateinit var details:TextView
    private lateinit var speed:TextView
    private lateinit var bar:ProgressBar
    private lateinit var qr:ImageView
    private lateinit var devices:LinearLayout
    private lateinit var queue:LinearLayout
    private lateinit var incomplete:LinearLayout
    private var lastIncomplete:List<NearbyInbox.Partial>?=null
    private lateinit var roles:LinearLayout
    private lateinit var progressBox:LinearLayout
    private lateinit var chooseFiles:TextView
    private lateinit var nearby:TextView
    private lateinit var manual:TextView
    private lateinit var stop:TextView
    private lateinit var heading:View
    private lateinit var help:View
    private var pickerTarget:String?=null
    private var lastQueue:List<UploadOutbox.Item>?=null
    private var lastTarget:NearbyTransfer.Invite?=null
    private var lastLocked=false
    private var lastConnected=false
    private var qrValue=""
    private var dialog:AlertDialog?=null
    private var shownOffer:NearbyTransfer.Offer?=null
    private var discovery:NearbyDiscovery?=null
    private val scanHandler=Handler(Looper.getMainLooper())
    private var scanTimeout:Runnable?=null
    private fun stopDiscovery(){
        scanTimeout?.let(scanHandler::removeCallbacks);scanTimeout=null
        val old=discovery
        discovery=null
        old?.stop()
    }
    private val found=linkedMapOf<String,String>()
    private val shared=mutableListOf<android.net.Uri>()
    private val refresh:()->Unit={render()}
    private var afterPermission:(()->Unit)?=null
    private val permissions=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
        val action=afterPermission;afterPermission=null
        if(required().all{checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED})action?.invoke() else toast("Без разрешения ближайших устройств сеть не создать. Разрешение можно выдать в настройках Android")
    }
    private val files=registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        val expected = pickerTarget
        pickerTarget = null
        if(uris.isNotEmpty())NearbyTransfer.send(uris,expected)
    }
    private val scan=registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()){result->
        if(result.contents!=null)try{
            val invite=NearbyTransfer.Invite.parse(result.contents)
            AlertDialog.Builder(this).setTitle("Получатель: ${invite.name}")
                .setMessage("Подключиться напрямую к этому телефону?\nСертификат: ${invite.fingerprint.take(12)}…\nДоверяйте QR только на экране друга.")
                .setNegativeButton("Отмена",null).setPositiveButton("Подключиться"){_,_->withPermissions{NearbyTransfer.connect(invite)}}.show()
        }catch(_:Exception){toast("Это не QR передачи PocketLink")}
    }
    private fun required()=if(Build.VERSION.SDK_INT>=33)arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION)
    private fun withPermissions(action:()->Unit){
        if(required().all{checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED})action()
        else{afterPermission=action;permissions.launch(required())}
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            toast("Для удобной фоновой передачи разрешите уведомления PocketLink")
    }
    private fun toast(text:String)=Toast.makeText(this,text,Toast.LENGTH_LONG).show()
    override fun onCreate(savedInstanceState:Bundle?){
        Prefs.init(this);setTheme(when(Prefs.themeAccent){"blue"->R.style.Theme_PocketLink_Blue;"green"->R.style.Theme_PocketLink_Green;"orange"->R.style.Theme_PocketLink_Orange;"pink"->R.style.Theme_PocketLink_Pink;"graphite"->R.style.Theme_PocketLink_Graphite;else->R.style.Theme_PocketLink})
        super.onCreate(savedInstanceState);T.update(this);NearbyTransfer.init(this)
        if(!Modules.enabled(this,"nearby")){toast("Включите модуль «Телефон ↔ телефон» в PocketLink");finish();return}
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(T.bg))
        WindowCompat.getInsetsController(window,window.decorView).apply{isAppearanceLightStatusBars=!T.dark;isAppearanceLightNavigationBars=!T.dark}
        WindowCompat.setDecorFitsSystemWindows(window,false)
        body=vbox(this,18).apply{setBackgroundColor(T.bg)}
        val width=if(resources.configuration.screenWidthDp>760) dp(760) else -1
        val scroll=ScrollView(this).apply{
            isFillViewport=true
            addView(body,FrameLayout.LayoutParams(width,-2,Gravity.CENTER_HORIZONTAL))
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll){view,insets->val b=insets.getInsets(WindowInsetsCompat.Type.systemBars());view.setPadding(b.left,b.top,b.right,b.bottom);insets}
        setContentView(scroll)
        body.addView(btn(this,"‹  Назад в PocketLink"){finish()})
        heading=pageHeading(this,"Телефон ↔ телефон","Напрямую, без интернета и сжатия")
        body.addView(heading,lp(t=14,ctx=this))
        val row=hbox(this)
        roles=row
        row.addView(btn(this,"Отправить",1){openScanner()},lp(0,weight=1f,r=8,ctx=this))
        row.addView(btn(this,"Получить"){withPermissions{
            stopDiscovery()
            NearbyTransfer.receive()
            val extras=mutableListOf<String>()
            if(Build.VERSION.SDK_INT>=31)extras.addAll(listOf(Manifest.permission.BLUETOOTH_ADVERTISE,Manifest.permission.BLUETOOTH_CONNECT))
            if(Build.VERSION.SDK_INT>=33)extras.add(Manifest.permission.POST_NOTIFICATIONS)
            val missing=extras.filter{checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED}
            if(missing.isNotEmpty())optionalPermissions.launch(missing.toTypedArray())
        }},lp(0,weight=1f,ctx=this))
        body.addView(row,lp(t=14,ctx=this))
        status=tv(this,"",15f,T.text,true)
        receiver=muted(this,"")
        qr=ImageView(this).apply {
            contentDescription="QR подключения получателя"
            setBackgroundColor(android.graphics.Color.WHITE)
        }
        val wide=resources.configuration.let { it.screenWidthDp>=570 && it.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE }
        val area=if(wide) hbox(this) else vbox(this)
        val stateBox=vbox(this)
        stateBox.addView(status)
        stateBox.addView(receiver,lp(t=6,ctx=this))
        chooseFiles=btn(this,"Выбрать файлы",1) {
            val target = NearbyTransfer.recipient ?: return@btn
            if (shared.isNotEmpty()) {
                if (NearbyTransfer.send(shared.toList(),target.fingerprint)) {
                    shared.clear()
                    render()
                }
            } else {
                pickerTarget = target.fingerprint
                files.launch(arrayOf("*/*"))
            }
        }
        stateBox.addView(chooseFiles,lp(t=12,ctx=this))
        progressBox=card(this,12)
        details=tv(this,"",15f,T.text)
        progressBox.addView(details)
        bar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=1000;progressTintList=android.content.res.ColorStateList.valueOf(T.accent)}
        progressBox.addView(bar,lp(t=10,b=6,ctx=this))
        speed=muted(this,"")
        progressBox.addView(speed)
        stateBox.addView(progressBox,lp(t=10,ctx=this))
        manual=btn(this,"Подключение вручную"){manualConnection()}
        stateBox.addView(manual,lp(t=8,ctx=this))
        stop=btn(this,"Остановить сеанс",2){NearbyTransfer.stop()}
        if (wide) stateBox.addView(stop,lp(t=8,ctx=this))
        area.addView(stateBox,if(wide)lp(w=0,weight=1f) else lp())
        val qrSize=dp(if(wide) (resources.configuration.screenHeightDp-142).coerceIn(200,280) else 260)
        area.addView(qr,LinearLayout.LayoutParams(qrSize,qrSize).apply {
            gravity=Gravity.CENTER
            if (wide) leftMargin=dp(12) else topMargin=dp(10)
        })
        body.addView(area,lp(t=12,ctx=this))
        if (!wide) body.addView(stop,lp(t=8,ctx=this))
        nearby=btn(this,"Найти телефоны рядом"){findDevices()}
        body.addView(nearby,lp(t=8,ctx=this))
        devices=vbox(this);body.addView(devices)
        queue=vbox(this);body.addView(queue)
        incomplete=vbox(this);body.addView(incomplete)
        help=muted(this,"На втором телефоне нажмите «Получить». На этом нажмите «Отправить» и отсканируйте QR. Подтвердите подключение в Android и приём файлов на втором телефоне.\n\nФайлы сохраняются в Загрузки/PocketLink. При обрыве повторите подключение к тому же телефону и нажмите «Продолжить очередь».\n\nДо 128 файлов и 8 ГиБ в очереди. Для временных копий нужна свободная память.",13f)
        body.addView(help,lp(t=16,ctx=this))
        pickerTarget=savedInstanceState?.getString("pickerTarget")
        @Suppress("DEPRECATION") val uris=if(Build.VERSION.SDK_INT>=33)intent.getParcelableArrayListExtra("nearbyUris",android.net.Uri::class.java) else intent.getParcelableArrayListExtra<android.net.Uri>("nearbyUris")
        if(savedInstanceState!=null)shared.addAll(savedInstanceState.getStringArrayList("shared").orEmpty().map(android.net.Uri::parse))else shared.addAll(uris.orEmpty())
        render()
    }
    private fun openScanner(){
        stopDiscovery()
        devices.removeAllViews()
        scan.launch(com.journeyapps.barcodescanner.ScanOptions().setDesiredBarcodeFormats("QR_CODE").setPrompt("QR на телефоне получателя").setBeepEnabled(false).setOrientationLocked(false))
    }
    private fun manualConnection(){
        val invite=NearbyTransfer.recipient ?: run{toast("Сначала сканируйте QR получателя");return}
        AlertDialog.Builder(this).setTitle("Сеть получателя")
            .setMessage("В настройках Wi-Fi подключитесь к сети без интернета:\n${invite.ssid}\nПароль: ${invite.password}\n\nПосле подключения вернитесь сюда. Сертификат телефона всё равно будет проверен.")
            .setNegativeButton("Назад",null).setNeutralButton("Открыть Wi-Fi"){_,_->startActivity(Intent(android.provider.Settings.Panel.ACTION_WIFI))}
            .setPositiveButton("Я подключился"){_,_->NearbyTransfer.useConnectedWifi(invite)}.show()
    }
    private val blePermission=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){if(blePermissions().all{checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED})startDiscovery()else discoveryHint("Поиск рядом требует Bluetooth. Можно подключиться по QR.")}
    private val optionalPermissions=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
        if(NearbyTransfer.busy)startService(Intent(this,NearbyService::class.java))
    }
    private fun blePermissions()=if(Build.VERSION.SDK_INT>=31)arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT)else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION)
    private fun findDevices(){if(blePermissions().all{checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED})startDiscovery()else blePermission.launch(blePermissions())}
    private fun discoveryHint(text:String) {
        stopDiscovery()
        found.clear()
        devices.removeAllViews()
        devices.addView(muted(this,text),lp(t=8,ctx=this))
    }
    private fun startDiscovery(){
        discoveryHint("Ищу получателей 20 секунд… На втором телефоне нажмите «Получить». Для соединения всё равно потребуется его QR.")
        val hint=devices.getChildAt(0) as TextView
        lateinit var session:NearbyDiscovery
        session=NearbyDiscovery(this,{id,name->runOnUiThread{
            if(discovery===session && !found.containsKey(id)){
                found[id]=name
                devices.addView(btn(this,"$name · сканировать QR"){openScanner()},lp(t=6,ctx=this))
            }
        }},{text->runOnUiThread{ if(discovery===session) discoveryHint(text) }})
        discovery=session
        scanTimeout=Runnable{
            if(discovery!==session)return@Runnable
            stopDiscovery()
            hint.text=if(found.isEmpty())"Телефоны не найдены. Проверьте Bluetooth и режим «Получить» у друга или сканируйте его QR." else "Поиск завершён. Выберите телефон и сканируйте его QR."
        }.also{scanHandler.postDelayed(it,20000)}
        session.scan()
    }
    override fun onStart(){
        super.onStart()
        if (!::status.isInitialized || !Modules.enabled(this,"nearby")) { finish();return }
        NearbyTransfer.observe(refresh)
        render()
    }
    override fun onStop(){
        NearbyTransfer.unobserve(refresh)
        stopDiscovery()
        if(::devices.isInitialized){ devices.removeAllViews();found.clear() }
        dialog?.dismiss();dialog=null;shownOffer=null
        super.onStop()
    }
    override fun onSaveInstanceState(outState:Bundle){
        outState.putStringArrayList("shared",ArrayList(shared.map{it.toString()}))
        outState.putString("pickerTarget",pickerTarget)
        super.onSaveInstanceState(outState)
    }
    private fun renderQueue(target: NearbyTransfer.Invite?) {
        val pending = NearbyTransfer.pending
        val locked = NearbyTransfer.queueBusy
        val connected = NearbyTransfer.hasNetwork
        if (lastQueue === pending && lastTarget === target && lastLocked == locked && lastConnected == connected) return
        lastConnected=connected
        lastQueue=pending
        lastTarget=target
        lastLocked=locked
        queue.removeAllViews()
        queue.visibility = if (pending.isEmpty()) View.GONE else View.VISIBLE
        if (pending.isEmpty()) return
        queue.addView(sectionTitle(this,"Очередь отправки · ${pending.size}"))
        val groups = pending.groupBy { it.fingerprint }.entries.sortedBy { it.key != target?.fingerprint }
        val twoColumns=resources.configuration.let { it.screenWidthDp>=720 && it.fontScale<=1.2f && groups.size>1 }
        var row:LinearLayout?=null
        for ((index,pair) in groups.withIndex()) {
            val (fp,items)=pair
            val current = fp == target?.fingerprint
            val label = if (current) target!!.name else "Телефон"
            val shortId = fp.take(12)
            val ids = items.mapTo(mutableSetOf()) { it.id }
            val group = card(this,12)
            group.addView(tv(this,"$label · $shortId…",15f,T.text,true))
            group.addView(muted(this,"Файлов · ${items.size}   •   ${size(items.sumOf { it.size })}"),lp(t=5,ctx=this))
            items.take(3).forEach { item ->
                group.addView(tv(this,item.name,14f).apply {
                    maxLines=2
                    ellipsize=android.text.TextUtils.TruncateAt.END
                },lp(t=4,ctx=this))
            }
            if (items.size>3) group.addView(muted(this,"Ещё ${items.size-3}"),lp(t=4,ctx=this))
            if (!locked) {
                if (current && connected) {
                    group.addView(btn(this,"Продолжить очередь",1) {
                        NearbyTransfer.retry(fp,ids)
                    },lp(t=10,ctx=this))
                } else group.addView(muted(this,if (current) "Продолжить можно после подключения к Wi-Fi получателя."
                    else "Чтобы продолжить, отсканируйте QR этого телефона."),lp(t=8,ctx=this))
                group.addView(btn(this,"Очистить очередь отправки",3) {
                    val summary = items.joinToString("\n") { "• ${it.name} · ${size(it.size)}" }
                    AlertDialog.Builder(this).setTitle("Удалить копии для этого телефона?")
                        .setMessage("$label · $shortId…\n\n$summary\n\nОригиналы и очереди других телефонов останутся на месте.")
                        .setNegativeButton("Назад",null)
                        .setPositiveButton("Очистить") { _,_ -> NearbyTransfer.clearQueue(fp,ids) }.show()
                }.apply { contentDescription = "Очистить очередь отправки · $label · $shortId" },lp(t=8,ctx=this))
            }
            if (twoColumns && (index%2==1 || index<groups.lastIndex)) {
                if(index%2==0)row=hbox(this).also { queue.addView(it,lp(t=6,b=6,ctx=this)) }
                row!!.addView(group,lp(w=0,weight=1f,r=if(index%2==0)10 else 0,ctx=this))
            } else queue.addView(group,lp(t=6,b=6,ctx=this))
        }
    }

    private fun renderIncomplete(hidden:Boolean) {
        val records=NearbyTransfer.unfinished
        incomplete.isVisible=!hidden && records.isNotEmpty()
        if(!incomplete.isVisible || records===lastIncomplete)return
        lastIncomplete=records
        incomplete.removeAllViews()
        incomplete.addView(sectionTitle(this,"Незавершённый приём · ${records.size}"))
        val box=card(this,12)
        box.addView(tv(this,"Временные копии · ${size(records.sumOf { it.bytes })}",15f,T.text,true))
        box.addView(muted(this,"Для докачки нажмите «Получить» и продолжите очередь на другом телефоне."),lp(t=5,ctx=this))
        records.take(3).forEach {
            box.addView(tv(this,"${it.entry.name} · ${size(it.bytes)} из ${size(it.entry.size)}",14f).apply {
                maxLines=2
                ellipsize=android.text.TextUtils.TruncateAt.END
            },lp(t=6,ctx=this))
        }
        if(records.size>3)box.addView(muted(this,"Ещё ${records.size-3}"),lp(t=4,ctx=this))
        box.addView(btn(this,"Выбрать для удаления",3) {
            val checked=BooleanArray(records.size)
            val labels=records.map { "${it.entry.name}\n${size(it.bytes)} из ${size(it.entry.size)}" }.toTypedArray()
            val chooser=AlertDialog.Builder(this).setTitle("Какие недокачанные файлы удалить?")
                .setMultiChoiceItems(labels,checked) { current,position,chosen ->
                    checked[position]=chosen
                    (current as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=checked.any { it }
                }
                .setNegativeButton("Назад",null)
                .setPositiveButton("Удалить") { _,_ ->
                    NearbyTransfer.removeIncomplete(records.filterIndexed { i,_ -> checked[i] })
                }.show()
            chooser.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=false
        },lp(t=12,ctx=this))
        incomplete.addView(box,lp(t=6,b=6,ctx=this))
    }

    private fun render(){
        if(!::status.isInitialized)return
        status.text=listOf(NearbyTransfer.status,NearbyTransfer.discoveryNotice).filter{it.isNotBlank()}.joinToString("\n")
        val target=NearbyTransfer.recipient
        val invite=NearbyTransfer.invitation
        val active=target!=null || invite!=null || NearbyTransfer.busy
        val locked=NearbyTransfer.queueBusy
        val sharedText=if(shared.isEmpty()) "" else "Файлов из «Поделиться» · ${shared.size}"
        receiver.text=listOfNotNull(target?.let{"${it.name} · сертификат ${it.fingerprint.take(12)}…"},sharedText.takeIf{it.isNotBlank()}).joinToString("\n")
        receiver.isVisible=receiver.text.isNotEmpty()
        heading.isVisible=!active
        roles.isVisible=!active
        nearby.isVisible=!active
        if (active && scanTimeout!=null) stopDiscovery()
        if (active && devices.childCount>0) { devices.removeAllViews();found.clear() }
        devices.isVisible=!active
        help.isVisible=!active
        stop.isVisible=active
        manual.isVisible=target!=null && !locked
        chooseFiles.isVisible=target!=null && NearbyTransfer.hasNetwork && !locked
        chooseFiles.text=if(shared.isEmpty())"Выбрать файлы" else "Отправить выбранные · ${shared.size}"
        qr.isVisible=invite!=null
        if(invite==null && qrValue.isNotEmpty()){qrValue="";qr.setImageDrawable(null)}
        renderQueue(target)
        renderIncomplete(active || locked)
        if(invite!=null && invite.json().toString()!=qrValue){
            qrValue=invite.json().toString();val matrix=QRCodeWriter().encode(qrValue,BarcodeFormat.QR_CODE,760,760,mapOf(com.google.zxing.EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
            val pixels=IntArray(760*760){if(matrix[it%760,it/760])android.graphics.Color.BLACK else android.graphics.Color.WHITE}
            qr.setImageBitmap(Bitmap.createBitmap(pixels,760,760,Bitmap.Config.ARGB_8888))
        }
        val currentProgress=NearbyTransfer.progress
        progressBox.isVisible=currentProgress!=null
        currentProgress?.let{p->
            details.text=details.context.getString(R.string.transfer_details, p.name, p.state, size(p.done), size(p.size))
            bar.progress=if(p.size==0L) (if(p.state=="Готово")1000 else 0) else (p.done*1000/p.size).toInt().coerceIn(0,1000)
            speed.isVisible=p.speed>0
            val seconds=if(p.speed>0)(p.size-p.done)/p.speed else -1
            speed.text=if (seconds >= 0) getString(R.string.transfer_eta, p.speed/1_000_000.0, seconds/60, seconds%60)
                else getString(R.string.transfer_speed, p.speed/1_000_000.0)
        }
        val pending=NearbyTransfer.offer
        if(pending!=null && pending!==shownOffer){
            shownOffer=pending;dialog?.dismiss()
            dialog=AlertDialog.Builder(this).setTitle("Принять от ${pending.sender}?")
                .setMessage(pending.entries.joinToString("\n"){"${it.name} · ${size(it.size)}"}+"\n\nВсего файлов · ${pending.entries.size} • ${size(pending.entries.sumOf{it.size})}")
                .setNegativeButton("Отклонить"){_,_->pending.decision.complete(false)}.setPositiveButton("Принять"){_,_->pending.decision.complete(true)}
                .setOnCancelListener{pending.decision.complete(false)}.show()
        }
        if(pending==null){dialog?.dismiss();dialog=null;shownOffer=null}
    }
    private fun size(bytes:Long) = when {
        bytes < 1000 -> "$bytes\u00a0Б"
        bytes < 1_000_000 -> String.format(Locale.getDefault(),"%.1f\u00a0КБ",bytes/1000.0)
        bytes < 1_000_000_000 -> String.format(Locale.getDefault(),"%.1f\u00a0МБ",bytes/1_000_000.0)
        else -> String.format(Locale.getDefault(),"%.2f\u00a0ГБ",bytes/1_000_000_000.0)
    }
}
