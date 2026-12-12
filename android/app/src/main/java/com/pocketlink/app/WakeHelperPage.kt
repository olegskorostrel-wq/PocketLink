package com.pocketlink.app

import android.app.AlertDialog
import android.os.Build
import android.view.View
import android.widget.ScrollView
import org.json.JSONObject

class WakeHelperPage(act:MainActivity):Page(act){
    private val rows=vbox(act)
    private val code=input(act,"Одноразовый код из pairing.json",true)
    private val status=muted(act,"Для включения выключенного ПК нужен постоянно работающий сервер в его домашней сети.")
    private var visible=false
    private var busy=false
    private var operation:WakeHelperCall?=null
    private var readOnly=true
    override val root:View=ScrollView(act).apply{
        addView(vbox(act,12).apply{
            addView(pageHeading(act,"Сервер включения ПК"));addView(status,lp(b=12,ctx=act))
            addView(card(act,16).apply{
                addView(tv(act,"Подключить помощник",16f,T.text,true))
                addView(muted(act,"Создайте одноразовый QR или код на своём HP/Debian. Не используйте код неизвестного владельца. Адрес Windows и её ключи сюда переносить не нужно."),lp(t=8,b=8,ctx=act))
                addView(btn(act,"Сканировать QR",1){act.scanHelper{if(visible)confirm(it)}},lp(b=8,ctx=act))
                addView(code)
                addView(btn(act,"Проверить и подключить"){confirm(code.text.toString())},lp(t=8,ctx=act))
            })
            addView(rows,lp(t=12,ctx=act))
        })
    }
    override fun onShow(){visible=true;render()}
    override fun onHide(){visible=false;if(readOnly)operation?.cancel()}
    private fun confirm(text:String){
        if(busy){Hub.toast("Дождитесь предыдущего запроса");return}
        val pair=try{WakeEndpoint.pairing(text)}catch(_:Exception){status.text="Код не прочитан или истёк. Получите новый pairing.json; проверьте дату и время телефона/сервера.";return}
        val (endpoint,challenge)=pair
        code.setText("")
        AlertDialog.Builder(act).setTitle("Доверять этому помощнику?")
            .setMessage("${endpoint.name}\n${endpoint.host}:${endpoint.port}\n\nSHA-256 сертификата:\n${endpoint.fingerprint}\n\nСверьте отпечаток с владельцем сервера. Если этот помощник уже подключён, обновятся только его адреса; ключ сохранится.")
            .setNegativeButton("Отмена",null).setPositiveButton("Подключить"){_,_->
                run(endpoint,false){
                    val previous=WakeHelperStore.list().firstOrNull{it.fingerprint==endpoint.fingerprint}
                    val candidate=endpoint.copy(key=previous?.key?:"")
                    val call=WakeHelperCall(candidate);operation=call
                    val reply=call.request(if(previous==null)"pair"else"status",if(previous==null)JSONObject().put("code",challenge).put("deviceId",Prefs.deviceId).put("name",Build.MODEL.take(80))else JSONObject())
                    val key=if(previous==null)reply.getString("key")else previous.key
                    val latest=WakeHelperStore.list().firstOrNull{it.fingerprint==endpoint.fingerprint}
                    WakeHelperStore.save(candidate.copy(key=key,targets=WakeEndpoint.targets(reply.getJSONArray("targets")),enabled=latest?.enabled?:true,relayOnly=endpoint.relayEnabled&&(latest?.relayOnly?:false)))
                    "Помощник подключён. Выберите разрешённый ПК или привяжите его к кнопке включения."
                };code.setText("")
            }.show()
    }
    private fun run(endpoint:WakeEndpoint,onlyRead:Boolean,work:()->String){
        if(busy){Hub.toast("Дождитесь предыдущего запроса");return}
        busy=true;readOnly=onlyRead;status.text="Связываюсь с ${endpoint.name}…"
        Hub.work.execute{
            val message=try{work()}catch(e:Exception){WakeHelperCall.explain(e)}
            operation?.close();operation=null
            Hub.main.post{busy=false;if(visible){status.text=message;render()}}
        }
    }
    private fun request(endpoint:WakeEndpoint,action:String,body:JSONObject=JSONObject()):JSONObject{
        val call=WakeHelperCall(endpoint);operation=call;return call.request(action,body)
    }
    private fun render(){
        rows.removeAllViews()
        val helpers=try{WakeHelperStore.list()}catch(_:Exception){rows.addView(card(act,16).apply{addView(muted(act,"Настройка помощника не читается. Исходные данные сохранены. Сопряжения Windows не затронуты."));addView(btn(act,"Очистить только настройки помощников",2){AlertDialog.Builder(act).setTitle("Удалить локальные настройки помощников?").setMessage("Ключи Windows и файлы останутся. На серверах доступ автоматически не отзывается.").setPositiveButton("Удалить"){_,_->WakeHelperStore.reset();render()}.setNegativeButton("Отмена",null).show()})});return}
        if(helpers.isEmpty()){rows.addView(muted(act,"Помощников пока нет. Обычный Wake-on-LAN в домашней сети продолжает работать."));return}
        helpers.forEach{helper->rows.addView(card(act,16).apply{
            addView(tv(act,helper.name,17f,T.text,true));addView(muted(act,"${helper.host}:${helper.port} · "+if(helper.enabled)"Включён"else"Отключён; настройки сохранены"),lp(t=4,b=8,ctx=act))
            addView(android.widget.Switch(act).apply{text="Использовать помощник";setTextColor(T.text);isChecked=helper.enabled;setOnCheckedChangeListener{_,checked->try{WakeHelperStore.save(helper.copy(enabled=checked));render()}catch(_:Exception){status.text="Не удалось сохранить настройку"}}})
            if(helper.relayEnabled)addView(android.widget.Switch(act).apply{text="Только через посредника";setTextColor(T.text);isChecked=helper.relayOnly;setOnCheckedChangeListener{_,checked->WakeHelperStore.save(helper.copy(relayOnly=checked));render()}})
            addView(btn(act,"Проверить сервер"){run(helper,true){val reply=request(helper,"status");val latest=WakeHelperStore.list().firstOrNull{it.fingerprint==helper.fingerprint}?:error("Помощник удалён; результат не применён");WakeHelperStore.save(latest.copy(targets=WakeEndpoint.targets(reply.getJSONArray("targets"))));"Сервер ответил. Выключенный компьютер при этом не проверялся."}},lp(t=8,ctx=act))
            helper.targets.forEach{target->
                addView(tv(act,target.name,15f,T.text,true),lp(t=14,ctx=act))
                addView(btn(act,"Отправить сигнал включения",1){if(!helper.enabled){Hub.toast("Помощник отключён");return@btn};run(helper,false){request(helper,"wake",JSONObject().put("requestId",java.util.UUID.randomUUID().toString()).put("timestamp",System.currentTimeMillis()).put("target",target.id)).optString("message")}},lp(t=6,ctx=act))
                addView(btn(act,"Привязать к кнопке включения",3){
                    val pcs=Prefs.pcs().filter{it.fingerprint.matches(Regex("[a-f0-9]{64}"))&&(target.pcFingerprint.isEmpty()||target.pcFingerprint==it.fingerprint)}
                    if(pcs.isEmpty())Hub.toast("Сначала сохраните ПК обычным сопряжением PocketLink")
                    else AlertDialog.Builder(act).setTitle("Для какого сохранённого ПК?").setItems(pcs.map{it.name}.toTypedArray()){_,index->WakeHelperStore.bind(pcs[index].fingerprint,helper,target.id);status.text="Кнопка включения ${pcs[index].name} теперь использует этот помощник"}.setNegativeButton("Отмена",null).show()
                },lp(t=6,ctx=act))
            }
            addView(muted(act,"Пакет Wake-on-LAN не подтверждает запуск. Нужны настройки BIOS/сетевой карты. Для доступа вне дома требуется развёрнутый WSS-посредник; второй VPN не используется."),lp(t=12,ctx=act))
            addView(btn(act,"Отозвать доступ этого телефона",2){AlertDialog.Builder(act).setTitle("Отозвать доступ?").setMessage("Помощник удалит только ключ этого телефона. Сопряжение с Windows сохранится.").setPositiveButton("Отозвать"){_,_->run(helper,false){request(helper,"unpair");WakeHelperStore.remove(helper.fingerprint);"Доступ этого телефона отозван"}}.setNegativeButton("Отмена",null).show()},lp(t=10,ctx=act))
            addView(btn(act,"Удалить только с телефона",3){AlertDialog.Builder(act).setTitle("Удалить локальную настройку?").setMessage("На сервере ключ останется. Для повторного сопряжения понадобится отозвать старый доступ на сервере.").setPositiveButton("Удалить"){_,_->WakeHelperStore.remove(helper.fingerprint);render()}.setNegativeButton("Отмена",null).show()},lp(t=6,ctx=act))
        },lp(t=12,ctx=act))}
    }
}
