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
    private var qrValue=""
    private var dialog:AlertDialog?=null
    private var shownOffer:NearbyTransfer.Offer?=null
    private var discovery:NearbyDiscovery?=null
    private val scanHandler=Handler(Looper.getMainLooper())
    private var scanTimeout:Runnable?=null
    private fun stopDiscovery(){
        scanTimeout?.let(scanHandler::removeCallbacks);scanTimeout=null
        discovery?.stop();discovery=null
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
        uris.forEach{runCatching{contentResolver.takePersistableUriPermission(it,Intent.FLAG_GRANT_READ_URI_PERMISSION)}}
        if(uris.isNotEmpty())NearbyTransfer.send(uris)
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
        val scroll=ScrollView(this).apply{isFillViewport=true;addView(body)}
        ViewCompat.setOnApplyWindowInsetsListener(scroll){view,insets->val b=insets.getInsets(WindowInsetsCompat.Type.systemBars());view.setPadding(b.left,b.top,b.right,b.bottom);insets}
        setContentView(scroll)
        body.addView(btn(this,"‹  Назад в PocketLink"){finish()})
        body.addView(pageHeading(this,"Телефон ↔ телефон","Любые файлы · без интернета и сжатия"),lp(t=18,ctx=this))
        val row=hbox(this)
        row.addView(btn(this,"Отправить",1){openScanner()},lp(0,weight=1f,r=8,ctx=this))
        row.addView(btn(this,"Получить"){withPermissions{
            NearbyTransfer.receive()
            val extras=mutableListOf<String>()
            if(Build.VERSION.SDK_INT>=31)extras.addAll(listOf(Manifest.permission.BLUETOOTH_ADVERTISE,Manifest.permission.BLUETOOTH_CONNECT))
            if(Build.VERSION.SDK_INT>=33)extras.add(Manifest.permission.POST_NOTIFICATIONS)
            val missing=extras.filter{checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED}
            if(missing.isNotEmpty())optionalPermissions.launch(missing.toTypedArray())
        }},lp(0,weight=1f,ctx=this))
        body.addView(row,lp(t=18,ctx=this))
        status=tv(this,"",15f,T.text,true);body.addView(status,lp(t=18,b=10,ctx=this))
        receiver=muted(this,"");body.addView(receiver)
        qr=ImageView(this).apply{contentDescription="QR подключения получателя";setBackgroundColor(android.graphics.Color.WHITE)}
        body.addView(qr,LinearLayout.LayoutParams(dp(260),dp(260)).apply{gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(12)})
        body.addView(btn(this,"Выбрать файлы",1){
            if(NearbyTransfer.recipient==null)openScanner() else if(shared.isNotEmpty()){NearbyTransfer.send(shared.toList());shared.clear()}else files.launch(arrayOf("*/*"))
        },lp(t=14,ctx=this))
        body.addView(btn(this,"Найти телефоны рядом"){findDevices()},lp(t=8,ctx=this))
        body.addView(btn(this,"Подключение вручную"){manualConnection()},lp(t=8,ctx=this))
        devices=vbox(this);body.addView(devices)
        body.addView(sectionTitle(this,"Передача"))
        details=tv(this,"Файлы ещё не выбраны",15f,T.text);body.addView(details)
        bar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=1000;progressTintList=android.content.res.ColorStateList.valueOf(T.accent)}
        body.addView(bar,lp(t=12,b=8,ctx=this));speed=muted(this,"");body.addView(speed)
        body.addView(btn(this,"Продолжить очередь"){NearbyTransfer.retry()},lp(t=12,ctx=this))
        body.addView(btn(this,"Остановить сеанс",2){NearbyTransfer.stop()},lp(t=8,ctx=this))
        body.addView(btn(this,"Очистить очередь отправки"){AlertDialog.Builder(this).setTitle("Удалить подготовленные копии?").setMessage("Оригиналы останутся на телефоне. Сначала остановите передачу.").setNegativeButton("Назад",null).setPositiveButton("Очистить"){_,_->NearbyTransfer.clearQueue()}.show()},lp(t=8,ctx=this))
        body.addView(muted(this,"Друг нажимает «Получить», вы сканируете его QR. Android попросит подключиться к созданной сети. Получатель отдельно подтверждает файлы.\n\nФайлы: Загрузки/PocketLink. При обрыве откройте сеанс с тем же телефоном и нажмите «Продолжить очередь».\n\nДо 128 файлов / 8 ГБ в очереди; для подготовки нужна свободная память. Фоновая передача видна в уведомлении; принудительная остановка Android завершает сеанс.",12f),lp(t=18,ctx=this))
        @Suppress("DEPRECATION") val uris=if(Build.VERSION.SDK_INT>=33)intent.getParcelableArrayListExtra("nearbyUris",android.net.Uri::class.java) else intent.getParcelableArrayListExtra<android.net.Uri>("nearbyUris")
        if(savedInstanceState!=null)shared.addAll(savedInstanceState.getStringArrayList("shared").orEmpty().map(android.net.Uri::parse))else shared.addAll(uris.orEmpty())
        render()
    }
    private fun openScanner(){scan.launch(com.journeyapps.barcodescanner.ScanOptions().setDesiredBarcodeFormats("QR_CODE").setPrompt("QR на телефоне получателя").setBeepEnabled(false).setOrientationLocked(false))}
    private fun manualConnection(){
        val invite=NearbyTransfer.recipient ?: run{toast("Сначала сканируйте QR получателя");return}
        AlertDialog.Builder(this).setTitle("Сеть получателя")
            .setMessage("В настройках Wi-Fi подключитесь к сети без интернета:\n${invite.ssid}\nПароль: ${invite.password}\n\nПосле подключения вернитесь сюда. Сертификат телефона всё равно будет проверен.")
            .setNegativeButton("Назад",null).setNeutralButton("Открыть Wi-Fi"){_,_->startActivity(Intent(android.provider.Settings.Panel.ACTION_WIFI))}
            .setPositiveButton("Я подключился"){_,_->NearbyTransfer.useConnectedWifi()}.show()
    }
    private val blePermission=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){if(blePermissions().all{checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED})startDiscovery()else toast("Поиск рядом требует Bluetooth. Можно подключиться по QR")}
    private val optionalPermissions=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
        if(NearbyTransfer.busy)startService(Intent(this,NearbyService::class.java))
    }
    private fun blePermissions()=if(Build.VERSION.SDK_INT>=31)arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT)else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION)
    private fun findDevices(){if(blePermissions().all{checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED})startDiscovery()else blePermission.launch(blePermissions())}
    private fun startDiscovery(){
        stopDiscovery();found.clear();devices.removeAllViews();val hint=muted(this,"Ищу получателей 20 секунд… На втором телефоне нажмите «Получить». Для соединения всё равно потребуется его QR.");devices.addView(hint)
        discovery=NearbyDiscovery(this,{id,name->runOnUiThread{if(!found.containsKey(id)){found[id]=name;devices.addView(btn(this,"$name · сканировать QR"){openScanner()},lp(t=6,ctx=this))}}},{text->runOnUiThread{toast(text)}})
        discovery?.scan();scanTimeout=Runnable{
            stopDiscovery()
            hint.text=if(found.isEmpty())"Телефоны не найдены. Проверьте Bluetooth и режим «Получить» у друга или сканируйте его QR." else "Поиск завершён. Выберите телефон и сканируйте его QR."
        }.also{scanHandler.postDelayed(it,20000)}
    }
    override fun onStart(){super.onStart();NearbyTransfer.observe(refresh);render()}
    override fun onStop(){NearbyTransfer.unobserve(refresh);stopDiscovery();dialog?.dismiss();dialog=null;shownOffer=null;super.onStop()}
    override fun onSaveInstanceState(outState:Bundle){outState.putStringArrayList("shared",ArrayList(shared.map{it.toString()}));super.onSaveInstanceState(outState)}
    private fun render(){
        if(!::status.isInitialized)return
        status.text=listOf(NearbyTransfer.status,NearbyTransfer.discoveryNotice).filter{it.isNotBlank()}.joinToString("\n")
        receiver.text=NearbyTransfer.recipient?.let{"Получатель: ${it.name} · сертификат ${it.fingerprint.take(12)}…"} ?: if(shared.isNotEmpty())"Выбрано ${shared.size} файлов из «Поделиться»" else "Передача по защищённому локальному соединению"
        val invite=NearbyTransfer.invitation;qr.visibility=if(invite==null)View.GONE else View.VISIBLE
        if(invite!=null && invite.json().toString()!=qrValue){
            qrValue=invite.json().toString();val matrix=QRCodeWriter().encode(qrValue,BarcodeFormat.QR_CODE,760,760,mapOf(com.google.zxing.EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
            val pixels=IntArray(760*760){if(matrix[it%760,it/760])android.graphics.Color.BLACK else android.graphics.Color.WHITE}
            qr.setImageBitmap(Bitmap.createBitmap(pixels,760,760,Bitmap.Config.ARGB_8888))
        }
        val currentProgress=NearbyTransfer.progress
        if(currentProgress==null){details.text="Файлы ещё не выбраны";bar.progress=0;speed.text=""}
        currentProgress?.let{p->
            details.text=details.context.getString(R.string.transfer_details, p.name, p.state, size(p.done), size(p.size))
            bar.progress=if(p.size==0L)0 else (p.done*1000/p.size).toInt().coerceIn(0,1000)
            val seconds=if(p.speed>0)(p.size-p.done)/p.speed else -1
            speed.text=if (seconds >= 0) getString(R.string.transfer_eta, p.speed/1_000_000.0, seconds/60, seconds%60)
                else getString(R.string.transfer_speed, p.speed/1_000_000.0)
        }
        val pending=NearbyTransfer.offer
        if(pending!=null && pending!==shownOffer){
            shownOffer=pending;dialog?.dismiss()
            dialog=AlertDialog.Builder(this).setTitle("Принять от ${pending.sender}?")
                .setMessage(pending.entries.take(8).joinToString("\n"){"${it.name} · ${size(it.size)}"}+"\n\nВсего ${pending.entries.size} файлов · ${size(pending.entries.sumOf{it.size})}")
                .setNegativeButton("Отклонить"){_,_->pending.decision.complete(false)}.setPositiveButton("Принять"){_,_->pending.decision.complete(true)}
                .setOnCancelListener{pending.decision.complete(false)}.show()
        }
        if(pending==null){dialog?.dismiss();dialog=null;shownOffer=null}
    }
    private fun size(bytes:Long)=if(bytes>=1_000_000_000)String.format(Locale.getDefault(),"%.2f ГБ",bytes/1_000_000_000.0)else String.format(Locale.getDefault(),"%.1f МБ",bytes/1_000_000.0)
}
