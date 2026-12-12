package com.pocketlink.app

import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.ScrollView
import java.net.URI

internal object RelayConfiguration {
    data class Value(val url:String,val room:String,val token:String)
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
    private val selected=Prefs.pcs().firstOrNull{it.fingerprint==fingerprint&&it.key!=null}?:Prefs.lastPc()?.takeIf{it.key!=null}
    private val initial=selected?.let{Prefs.relayFor(it.fingerprint)}?:Prefs.PcRelay()
    private val address=input(act,"wss://relay.example.org").apply{setText(initial.url);inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI;contentDescription="Адрес WSS-посредника"}
    private val room=input(act,"32 символа из поля «Комната» на ПК").apply{setText(initial.room);contentDescription="Комната посредника"}
    private val token=input(act,"64 символа из поля «Ключ посредника» на ПК").apply{
        inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setText(initial.token);importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO;contentDescription="Секрет посредника"
    }
    private var enabled=initial.enabled
    private var only=initial.only
    private val modeRow=switchRow(act,"Разрешить интернет-маршрут","Дома сначала используется локальная сеть",enabled){enabled=it}
    private val onlyRow=switchRow(act,"Только через посредника","Для чужого Wi-Fi с таким же диапазоном IP, как дома",only){only=it}
    private val status=muted(act,"")
    override val root:View=ScrollView(act).apply{addView(vbox(act,16).apply{
        addView(pageHeading(act,"Доступ через интернет","Для уже сопряжённого компьютера"))
        addView(actionRow(act,selected?.name?:"Выбрать компьютер","Отдельные параметры для каждого ПК"){choosePc()},lp(b=12,ctx=act))
        addView(card(act,14).apply{addView(status);addView(muted(act,"PocketLink использует обычное WSS-соединение и не занимает VPN-слот Android. Сначала подключите устройства дома. Сервер-посредник нужно настроить отдельно.",13f),lp(t=8,ctx=act))},lp(b=16,ctx=act))
        addView(modeRow)
        addView(onlyRow)
        addView(sectionTitle(act,"Параметры из Windows → Настройки → Доступ вне дома"))
        addView(tv(act,"Адрес сервера",14f,T.text,true));addView(address,lp(t=6,b=12,ctx=act))
        addView(tv(act,"Комната",14f,T.text,true));addView(room,lp(t=6,b=12,ctx=act))
        addView(tv(act,"Ключ посредника",14f,T.text,true));addView(token,lp(t=6,b=16,ctx=act))
        addView(btn(act,"Сохранить параметры",1){save()},lp(b=10,ctx=act))
        addView(actionRow(act,"Переподключиться сейчас","Использовать сохранённые параметры"){reconnect()},lp(b=10,ctx=act))
        addView(actionRow(act,"Что понадобится","Сервер, WSS и первоначальное сопряжение"){
            AlertDialog.Builder(act).setTitle("Настройка посредника").setMessage("1. Сопрягите телефон с ПК в домашней сети.\n2. Подготовьте PocketLink Relay на доступном сервере; инструкция есть в исходниках.\n3. На ПК задайте WSS-адрес. Комнату и ключ из Windows перенесите в эту форму и в разрешённый реестр сервера.\n4. Проверьте подключение через мобильную сеть.\n\nПосредник передаёт зашифрованный TLS-поток. Открывать управляющий порт Windows на роутере не нужно. Если ПК выключен, текущий посредник сам его не разбудит. При VPN домашняя сеть должна быть разрешена его настройками.").setPositiveButton("Понятно",null).show()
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
    override fun onShow(){updateStatus()}
    override fun onHub(ev:String,data:Any?){if(ev in listOf("state","config"))updateStatus()}
    private fun isSelectedOnline()=selected!=null&&Hub.state==Hub.State.ONLINE&&Prefs.pcByHost(Hub.pcHost)?.fingerprint==selected.fingerprint
    private fun updateStatus(){status.text=when{selected==null->"Сначала сопрягите устройства дома";isSelectedOnline()&&Hub.conn?.viaRelay==true->"Подключено через WSS-посредник";isSelectedOnline()->"Подключено по локальной сети";Prefs.relayFor(selected.fingerprint).enabled->"Интернет-маршрут разрешён · соединения пока нет";else->"Интернет-маршрут выключен"}}
    private fun choosePc(){
        val pcs=Prefs.pcs().filter{it.key!=null};if(pcs.isEmpty()){act.showDevices();return}
        AlertDialog.Builder(act).setTitle("Компьютер для интернет-доступа").setItems(pcs.map{it.name+" · "+it.host}.toTypedArray()){_,index->
            val next=pcs[index];if(next.fingerprint!=selected?.fingerprint)AlertDialog.Builder(act).setTitle("Открыть другой ПК?").setMessage("Несохранённые изменения формы будут потеряны. Параметры остальных компьютеров не меняются.").setNegativeButton("Отмена",null).setPositiveButton("Открыть"){_,_->act.openUtility(RelaySettingsPage(act,next.fingerprint))}.show()
        }.setNegativeButton("Отмена",null).show()
    }
    private fun save(){
        val pc=selected;if(pc==null){act.showDevices();return}
        val config=try{if(enabled)RelayConfiguration.validate(address.text.toString(),room.text.toString(),token.text.toString())else null}catch(e:IllegalArgumentException){Hub.toast(e.message?:"Проверьте параметры");return}
        fun persist():Boolean=runCatching{Prefs.setRelayFor(pc.fingerprint,Prefs.PcRelay(config?.url?:address.text.toString().trim(),config?.room?:room.text.toString().trim(),config?.token?:token.text.toString().trim(),enabled,only));updateStatus();Hub.toast("Параметры сохранены");true}
            .getOrElse{Hub.toast("Не удалось сохранить параметры: "+it.javaClass.simpleName);false}
        if(isSelectedOnline()&&Hub.conn?.viaRelay==true)AlertDialog.Builder(act).setTitle("Применить и переподключиться?").setMessage("Текущее интернет-соединение будет закрыто. Дождитесь окончания активного управления; очередь файлов сохранится.").setNegativeButton("Отмена",null).setPositiveButton("Применить"){_,_->if(persist()){Hub.disconnect();Hub.connect(pc.host,null)}}.show()
        else persist()
    }
    private fun reconnect(){val pc=selected;if(pc==null){act.showDevices();return};AlertDialog.Builder(act).setTitle("Переподключиться к «${pc.name}»?").setMessage("Активное управление прервётся; очередь файлов сохранится. Используются последние сохранённые параметры выбранного компьютера.").setNegativeButton("Отмена",null).setPositiveButton("Подключить"){_,_->Hub.connect(pc.host,null)}.show()}
}
