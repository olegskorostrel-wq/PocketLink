package com.pocketlink.app

import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.ScrollView
import java.net.URI

internal object RelayConfiguration {
    data class Value(val url:String,val room:String,val token:String)
    fun openInvite(raw:String, fingerprint:String, pair:String, now:Long=System.currentTimeMillis()/1000):Value {
        require(raw.startsWith("PLR1:") && raw.length in 60..1800 && fingerprint.matches(Regex("[a-f0-9]{64}")))
        val bytes=android.util.Base64.decode(raw.substring(5),android.util.Base64.NO_WRAP)
        require(bytes.size>28)
        val secret=android.util.Base64.decode(pair,android.util.Base64.NO_WRAP)
        val key=try {
            require(secret.size==32)
            javax.crypto.Mac.getInstance("HmacSHA256").apply {
                init(javax.crypto.spec.SecretKeySpec(secret,"HmacSHA256"))
            }.doFinal(("PocketLink relay setup v1/"+fingerprint).toByteArray(Charsets.UTF_8))
        } finally { secret.fill(0) }
        val payload=try {
            javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(javax.crypto.Cipher.DECRYPT_MODE,javax.crypto.spec.SecretKeySpec(key,"AES"),
                    javax.crypto.spec.GCMParameterSpec(128,bytes,0,12))
            }.doFinal(bytes,12,bytes.size-12)
        } finally { key.fill(0) }
        val json=try { org.json.JSONObject(String(payload,Charsets.UTF_8)) } finally { payload.fill(0) }
        if(json.getLong("issued") !in (now-119)..(now+15)) throw Expired()
        return validate(json.getString("url"),json.getString("room"),json.getString("token"))
    }
    class Expired:Exception()
    fun validate(url:String,room:String,token:String):Value {
        val address=url.trim();require(address.length<=512){"Слишком длинный адрес сервера"}
        val uri=runCatching{URI(address)}.getOrNull()
        require(uri!=null&&uri.scheme=="wss"&&!uri.host.isNullOrBlank()&&uri.rawUserInfo==null&&uri.rawQuery==null&&uri.rawFragment==null&&(uri.port==-1||uri.port in 1..65535)&&uri.path in listOf("","/")){
            "Укажите wss://имя-сервера без логина, пути и параметров"
        }
        val normalizedRoom=room.trim().lowercase();val normalizedToken=token.trim().lowercase()
        require(normalizedRoom.matches(Regex("[a-f0-9]{32}"))){"Комната должна содержать 32 hex-символа из Windows"}
        require(normalizedToken.matches(Regex("[a-f0-9]{64}"))){"Ключ посредника должен содержать 64 hex-символа из Windows"}
        return Value(address.trimEnd('/'),normalizedRoom,normalizedToken)
    }
}

/** Base connection settings, separate from optional modules. Never opens router ports or deploys a service. */
class RelaySettingsPage(act:MainActivity,fingerprint:String?=null):Page(act){
    private val selected=(if(fingerprint==null) Prefs.lastPc() else Prefs.pcById(fingerprint))?.takeIf{it.key!=null}
    internal val selectedId: String? get() = selected?.fingerprint
    private val initial=selected?.let{Prefs.relayFor(it.fingerprint)}?:Prefs.PcRelay()
    private val address=input(act,"wss://relay.example.org").apply{setText(initial.url);inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI;contentDescription="Адрес WSS-посредника"}
    private val room=input(act,"32 символа из поля «Комната» на ПК").apply{setText(initial.room);contentDescription="Комната посредника"}
    private val token=input(act,"64 символа из поля «Ключ посредника» на ПК").apply{
        inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        isSaveEnabled=false;setText(initial.token);importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO;contentDescription="Секрет посредника"
    }
    private var visible=false
    private var enabled=initial.enabled
    private var only=initial.only
    private val modeRow=switchRow(act,"Разрешить доступ через интернет","Дома в приоритете локальная сеть",enabled){enabled=it}
    private val onlyRow=switchRow(act,"Только через посредника","Для чужого Wi-Fi с таким же диапазоном IP, как дома",only){only=it}
    private val status=muted(act,"")
    override val root:View=ScrollView(act).apply{addView(vbox(act,16).apply{
        addView(pageHeading(act,"Доступ через интернет","Для уже сопряжённого компьютера"))
        addView(actionRow(act,selected?.displayLabel()?:"Выбрать компьютер","Отдельные параметры для каждого ПК"){choosePc()},lp(b=12,ctx=act))
        addView(card(act,14).apply{addView(status);addView(muted(act,"Для доступа вне дома нужен настроенный сервер. VPN на телефоне можно оставить включённым.",13f),lp(t=8,ctx=act))},lp(b=16,ctx=act))
        if(selected!=null) addView(btn(act,"Сканировать QR с ПК",1){
            act.scanHelper("На ПК откройте «Настройки» → «Доступ вне дома» → «QR для телефона»"){raw->
                if(visible) confirmInvite(raw)
            }
        },lp(b=12,ctx=act))
        addView(modeRow)
        addView(onlyRow)
        fun label() = "Трафик вне дома · " + InternetPolicy.current.name
        lateinit var quality:android.widget.TextView
        quality = btn(act,label()) {
            val descriptions = arrayOf("Экономный · слабая сеть","Баланс · обычное использование","Высокое качество · быстрый интернет")
            AlertDialog.Builder(act).setTitle("Экран, камера и файлы")
                .setSingleChoiceItems(descriptions,Prefs.internetQuality) { dialog,index ->
                    Prefs.internetQuality=index
                    quality.text=label()
                    dialog.dismiss()
                }.setNegativeButton("Отмена",null).show()
        }
        addView(quality,lp(t=8,ctx=act))
        addView(muted(act,"Для новых передач через посредника на этом телефоне. Качество в домашней сети не меняется."),lp(t=6,b=12,ctx=act))
        addView(sectionTitle(act,"Параметры посредника"))
        addView(tv(act,"Адрес сервера",14f,T.text,true));addView(address,lp(t=6,b=12,ctx=act))
        addView(tv(act,"Комната",14f,T.text,true));addView(room,lp(t=6,b=12,ctx=act))
        addView(tv(act,"Ключ посредника",14f,T.text,true));addView(token,lp(t=6,b=16,ctx=act))
        addView(btn(act,"Сохранить параметры",1){save()},lp(b=10,ctx=act))
        addView(actionRow(act,"Переподключиться сейчас","Использовать сохранённые параметры"){reconnect()},lp(b=10,ctx=act))
        addView(actionRow(act,"Что понадобится","Сервер, WSS и первоначальное сопряжение"){
            AlertDialog.Builder(act).setTitle("Настройка посредника").setMessage("1. Сопрягите телефон с ПК в домашней сети.\n2. Подготовьте PocketLink Relay на доступном сервере; инструкция есть в исходниках.\n3. На ПК задайте WSS-адрес. Нажмите «Экспорт для сервера» и добавьте запись с хешем в реестр. Для телефона откройте «QR для телефона» и отсканируйте его здесь.\n4. Проверьте подключение через мобильную сеть.\n\nПосредник передаёт зашифрованный TLS-поток. Открывать управляющий порт Windows на роутере не нужно. Для пробуждения выключенного ПК нужен отдельный помощник в домашней сети. При VPN домашняя сеть должна быть разрешена его настройками.").setPositiveButton("Понятно",null).show()
        },lp(b=16,ctx=act))
        addView(btn(act,"Сбросить посредника",3){AlertDialog.Builder(act).setTitle("Удалить параметры посредника?").setMessage("Сопряжения, ключи устройств, файлы и темы сохранятся. Активное интернет-соединение будет закрыто.").setNegativeButton("Отмена",null).setPositiveButton("Сбросить"){_,_->
            val pc=selected;if(pc==null){act.showDevices();return@setPositiveButton}
            runCatching{Prefs.setRelayFor(pc.fingerprint,Prefs.PcRelay())}.onSuccess{
                if(isSelectedOnline()&&Hub.conn?.viaRelay==true)Hub.disconnect();address.setText("");room.setText("");token.setText("");enabled=false
                ((modeRow as android.view.ViewGroup).getChildAt(1) as android.widget.Switch).isChecked=false;updateStatus()
                only=false;((onlyRow as android.view.ViewGroup).getChildAt(1) as android.widget.Switch).isChecked=false
            }.onFailure{Hub.toast("Не удалось удалить параметры: "+it.javaClass.simpleName)}
        }.show()})
    })}
    private fun confirmInvite(raw:String) {
        val pc=selected ?: return
        val paired=Prefs.pcById(pc.fingerprint)?.key
        if(paired==null || paired!=pc.key){Hub.toast("Сопряжение изменилось. Выберите ПК заново");return}
        val value=try { RelayConfiguration.openInvite(raw,pc.fingerprint,paired) }
            catch(_:RelayConfiguration.Expired){Hub.toast("Срок QR истёк. Проверьте часы и откройте новый код на ПК");return}
            catch(_:Exception){Hub.toast("Этот QR не подходит. Выберите тот же ПК и создайте код для этого телефона");return}
        AlertDialog.Builder(act).setTitle("Применить данные QR?")
            .setMessage("Компьютер\n${pc.displayLabel()}\n\nСервер\n${value.url}\n\nАдрес, комната и ключ в форме будут заменены. Для применения нажмите «Сохранить параметры».")
            .setNegativeButton("Отмена",null).setPositiveButton("Заполнить"){_,_->
                if(!visible || Prefs.pcById(pc.fingerprint)?.key!=paired) return@setPositiveButton
                if(runCatching{RelayConfiguration.openInvite(raw,pc.fingerprint,paired)}.isFailure){
                    Hub.toast("Откройте свежий QR на ПК");return@setPositiveButton
                }
                address.setText(value.url);room.setText(value.room);token.setText(value.token)
                status.setText(R.string.relay_qr_filled)
                root.post{(root as ScrollView).smoothScrollTo(0,(address.top-address.height).coerceAtLeast(0))}
            }.show()
    }
    override fun onShow(){visible=true;updateStatus()}
    override fun onHide(){visible=false}
    override fun onHub(ev:String,data:Any?){if(ev in listOf("state","config"))updateStatus()}
    private fun isSelectedOnline()=selected!=null&&Hub.state==Hub.State.ONLINE&&Hub.connectedId==selected.fingerprint
    private fun updateStatus() {
        status.text = when {
            selected == null -> "Сначала сопрягите устройства дома"
            isSelectedOnline() -> "Подключено · ${Hub.connectionLabel}"
            Hub.connectingTo(selected.fingerprint) -> Hub.lastError.ifBlank { "Подключаюсь к выбранному ПК…" }
            Prefs.relayFor(selected.fingerprint).enabled -> "Интернет-маршрут разрешён · соединения пока нет"
            else -> "Интернет-маршрут выключен"
        }
    }
    private fun choosePc(){
        val pcs=Prefs.pcs().filter{it.key!=null};if(pcs.isEmpty()){act.showDevices();return}
        AlertDialog.Builder(act).setTitle("Компьютер для интернет-доступа").setItems(pcs.map{it.displayLabel()}.toTypedArray()){_,index->
            val next=pcs[index];if(next.fingerprint!=selected?.fingerprint)AlertDialog.Builder(act).setTitle("Открыть другой ПК?").setMessage("Несохранённые изменения формы будут потеряны. Параметры остальных компьютеров не меняются.").setNegativeButton("Отмена",null).setPositiveButton("Открыть"){_,_->act.openUtility(RelaySettingsPage(act,next.fingerprint))}.show()
        }.setNegativeButton("Отмена",null).show()
    }
    private fun save(confirmedChange:Boolean=false){
        val pc=selected;if(pc==null){act.showDevices();return}
        if(Prefs.pcById(pc.fingerprint)?.key!=pc.key){Hub.toast("Сопряжение изменилось. Выберите ПК заново");return}
        val stored=Prefs.relayFor(pc.fingerprint)
        if(!confirmedChange && stored.token.isNotEmpty() && stored.token==token.text.toString().trim().lowercase() &&
            !address.text.toString().trim().trimEnd('/').equals(stored.url.trimEnd('/'),ignoreCase=true)){
            AlertDialog.Builder(act).setTitle("Изменить сервер?")
                .setMessage("При подключении новый сервер получит ключ текущей комнаты. Продолжайте только для доверенного адреса.\n\n"+address.text.toString().trim())
                .setNegativeButton("Отмена",null).setPositiveButton("Изменить"){_,_->if(visible)save(true)}.show()
            return
        }
        val config=try{if(enabled)RelayConfiguration.validate(address.text.toString(),room.text.toString(),token.text.toString())else null}catch(e:IllegalArgumentException){Hub.toast(e.message?:"Проверьте параметры");return}
        fun persist():Boolean=runCatching{
            check(Prefs.pcById(pc.fingerprint)?.key==pc.key)
            Prefs.setRelayFor(pc.fingerprint,Prefs.PcRelay(config?.url?:address.text.toString().trim(),config?.room?:room.text.toString().trim(),config?.token?:token.text.toString().trim(),enabled,only));updateStatus();Hub.toast("Параметры сохранены");true}
            .getOrElse{Hub.toast("Не удалось сохранить параметры: "+it.javaClass.simpleName);false}
        if(isSelectedOnline()&&Hub.conn?.viaRelay==true)AlertDialog.Builder(act).setTitle("Применить и переподключиться?").setMessage("Текущее интернет-соединение будет закрыто. Дождитесь окончания активного управления; очередь файлов сохранится.").setNegativeButton("Отмена",null).setPositiveButton("Применить"){_,_->if(persist()){Hub.disconnect();Hub.connectSaved(pc)}}.show()
        else persist()
    }
    private fun reconnect(){val pc=selected;if(pc==null){act.showDevices();return};AlertDialog.Builder(act).setTitle("Переподключиться к «${pc.name}»?").setMessage("Активное управление прервётся; очередь файлов сохранится. Используются последние сохранённые параметры выбранного компьютера.").setNegativeButton("Отмена",null).setPositiveButton("Подключить"){_,_->Hub.connectSaved(pc)}.show()}
}
