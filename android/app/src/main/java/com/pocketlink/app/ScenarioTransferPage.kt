package com.pocketlink.app

import android.app.AlertDialog
import android.view.View
import android.widget.ScrollView
import org.json.JSONObject
import org.json.JSONArray

internal class ScenarioTransferPage(act:MainActivity):Page(act) {
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    private val target=Prefs.pcByHost(Hub.pcHost)?.fingerprint.orEmpty()
    private var document=JSONObject().put("rules",JSONArray())
    private var offers=JSONArray()
    private var message=""
    private var pending=""
    private val timeout=Runnable{if(pending.isNotEmpty()){pending="";message="ПК не ответил. Проверьте подключение и версии PocketLink";render()}}
    private fun available()=Hub.state==Hub.State.ONLINE&&Prefs.pcByHost(Hub.pcHost)?.fingerprint==target&&Hub.supportsScenarioTransfer&&Hub.can("automation")&&Hub.can("scenarioTransfer")&&Hub.remoteModuleEnabled("automation")
    private fun request(action:String,data:JSONObject=JSONObject()){
        if(!available()){message="Подключите нужный ПК, обновите PocketLink и разрешите сценарии этому телефону в Windows";render();return}
        if(pending.isNotEmpty())return
        pending=java.util.UUID.randomUUID().toString();message="Запрос к ПК…";Hub.send(data.put("t","scenarios.transfer.$action").put("requestId",pending));Hub.main.removeCallbacks(timeout);Hub.main.postDelayed(timeout,12000);render()
    }
    private fun render(){
        body.removeAllViews();body.addView(pageHeading(act,"Перенос сценариев","Телефон ↔ Windows"))
        body.addView(muted(act,"Создаются выключенные копии. Перед включением на новом устройстве отключите исходный сценарий. Расписание использует часы устройства-исполнителя. Несовместимые события, переменные и связанные сценарии не заменяются автоматически."),lp(b=12,ctx=act))
        if(message.isNotEmpty())body.addView(muted(act,message),lp(b=10,ctx=act))
        body.addView(btn(act,"Обновить список ПК"){request("get")}.apply{isEnabled=pending.isEmpty()},lp(b=12,ctx=act))
        if(!available()){body.addView(muted(act,"Нужно защищённое подключение к выбранному ПК и разрешение «Сценарии». Исходные данные телефона сохранены."));return}
        body.addView(sectionTitle(act,"С ТЕЛЕФОНА НА ПК"))
        val local=Automation.rules()
        if(local.isEmpty())body.addView(muted(act,"Сценариев телефона пока нет"))
        local.forEach{rule->
            val result=runCatching{ScenarioTransferFormat.toWindows(rule,target)}
            body.addView(actionRow(act,rule.optString("name"),if(result.isSuccess)"Отправить на проверку владельцу Windows"else result.exceptionOrNull()?.message.orEmpty()){
                if(result.isFailure){Hub.toast(result.exceptionOrNull()?.message?:"Сценарий несовместим");return@actionRow}
                AlertDialog.Builder(act).setTitle("Предложить сценарий ПК?").setMessage("В Windows он появится только после просмотра и принятия. Копия будет выключена. Исходный сценарий телефона останется.").setPositiveButton("Предложить"){_,_->request("offer",JSONObject().put("document",result.getOrThrow()))}.setNegativeButton("Отмена",null).show()
            },lp(t=8,ctx=act))
        }
        body.addView(sectionTitle(act,"С ПК НА ТЕЛЕФОН"),lp(t=18,ctx=act))
        val remote=ScenarioRules.objects(document.optJSONArray("rules")?:JSONArray())
        if(remote.isEmpty())body.addView(muted(act,"Сценариев ПК нет или список ещё не получен"))
        remote.forEach{rule->body.addView(actionRow(act,rule.optString("name"),"Создать выключенную копию на телефоне"){
            try{
                val copy=ScenarioTransferFormat.fromWindows(rule,target);require(Automation.rules().size<40){"На телефоне уже40 сценариев"}
                AlertDialog.Builder(act).setTitle("Импортировать выключенную копию?").setMessage("Исходный сценарий ПК сохранится. Перед включением копии отключите его на ПК, чтобы избежать двойного выполнения.").setPositiveButton("Импортировать"){_,_->
                    runCatching{Automation.save(Automation.rules()+copy)}.onSuccess{message="Копия сохранена и выключена";render()}.onFailure{Hub.toast(it.message?:"Не удалось сохранить")}
                }.setNegativeButton("Отмена",null).show()
            }catch(e:Exception){Hub.toast(e.message?:"Сценарий несовместим")}
        },lp(t=8,ctx=act))}
        if(offers.length()>0){body.addView(sectionTitle(act,"СТАТУС ПРЕДЛОЖЕНИЙ"),lp(t=18,ctx=act));ScenarioRules.objects(offers).forEach{offer->body.addView(muted(act,when(offer.optString("status")){"accepted"->"Принято на ПК: добавлены выключенные копии";"rejected"->"Предложение отклонено; исходник сохранён";else->"Ожидает просмотра в Windows → Сценарии"}),lp(t=8,ctx=act))}}
    }
    override fun onShow(){render();if(available())request("get")}
    override fun onHide(){pending="";Hub.main.removeCallbacks(timeout)}
    override fun onHub(ev:String,data:Any?){
        if(ev=="json"&&data is JSONObject&&data.optString("t")=="scenarios.transfer"&&pending.isNotEmpty()&&data.optString("requestId")==pending){
            pending="";Hub.main.removeCallbacks(timeout)
            if(data.optString("error").isNotEmpty())message=data.optString("error")
            else if(data.optString("fingerprint")!=target){message="Ответил другой ПК. Закройте экран и выберите нужное устройство"}
            else{data.optJSONObject("document")?.let{document=it};offers=data.optJSONArray("offers")?:JSONArray();message=if(data.has("proposal"))"Предложение сохранено на ПК. Просмотрите его в разделе «Сценарии» Windows"else"Список обновлён"}
            render()
        }else if(ev=="state"||ev=="config")render()
    }
}
