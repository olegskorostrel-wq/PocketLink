package com.pocketlink.app

import android.app.AlertDialog
import android.view.View
import android.widget.ScrollView
import org.json.JSONObject
import java.util.UUID

/** Definitions are edited by the Windows owner; phone only selects known IDs. */
class ProfilesPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    private var state:JSONObject?=null
    private var request=""
    private var timeout:Runnable?=null
    override fun onHide(){timeout?.let{root.removeCallbacks(it)};timeout=null;request=""}
    override fun onShow(){render();if(Hub.state==Hub.State.ONLINE&&Hub.supportsProfiles&&Hub.remoteModuleEnabled("profiles"))Hub.send("profiles.get")}
    override fun onHub(ev:String,data:Any?){
        if(ev=="state"||ev=="config"){state=null;if(Hub.state!=Hub.State.ONLINE)request="";render()}
        if(ev=="json"&&data is JSONObject)when(data.optString("t")){
            "profiles.list"->{state=data;render()}
            "profiles.result"->if(data.optString("requestId")==request){request="";render();AlertDialog.Builder(act).setTitle(if(data.optBoolean("ok"))"Профиль применён"else"Профиль не завершён").setMessage(data.optString("message")).setPositiveButton("Понятно",null).show()}
        }
    }
    private fun render(){
        body.removeAllViews();body.addView(pageHeading(act,"Профили ПК","Свои наборы действий и настроек"))
        if(Hub.state!=Hub.State.ONLINE){body.addView(emptyState(act,"Нет связи с ПК","Подключитесь, чтобы получить профили этого компьютера."));return}
        if(!Hub.supportsProfiles){body.addView(emptyState(act,"Обновите PocketLink на ПК","Эта версия Windows-приложения ещё не поддерживает профили."));return}
        if(!Hub.remoteModuleEnabled("profiles")||!Hub.can("commands")){body.addView(emptyState(act,"Профили недоступны","В Windows включите модуль «Профили ПК» и разрешите этому телефону команды."));return}
        val data=state?:Hub.pcProfiles
        body.addView(muted(act,"Создание и порядок шагов: PocketLink на ПК → Профили ПК. Здесь можно применить готовый набор. Автоматический запуск разрешается отдельно владельцем ПК."),lp(b=12,ctx=act))
        if(data.optString("error").isNotBlank())body.addView(muted(act,data.optString("error")),lp(b=12,ctx=act))
        val profiles=ScenarioRules.objects(data.optJSONArray("items")?:org.json.JSONArray())
        if(profiles.isEmpty())body.addView(emptyState(act,"Профилей пока нет","Создайте игровой, ночной или индивидуальный профиль на компьютере."))
        profiles.forEach{p->val card=card(act,14);card.addView(tv(act,p.optString("name"),18f,T.text,true));card.addView(muted(act,p.optString("description").ifBlank{"Свой набор действий"}),lp(t=4,b=8,ctx=act))
            card.addView(muted(act,"Команд: ${p.optInt("steps")} · Автозапуск ${if(p.optBoolean("automationAllowed"))"разрешён"else"выключен"}"),lp(b=8,ctx=act))
            if(!p.isNull("volume"))card.addView(muted(act,"Громкость: ${p.optInt("volume")}%"),lp(b=8,ctx=act))
            val names=p.optJSONArray("stepNames");if(names!=null&&names.length()>0)card.addView(muted(act,(0 until names.length()).joinToString(" → "){names.optString(it)}),lp(b=8,ctx=act))
            if(data.optString("active")==p.optString("id"))card.addView(muted(act,"Последний применённый профиль"),lp(b=8,ctx=act))
            card.addView(btn(act,if(request.isBlank())"Применить"else"Выполняется…",1){if(request.isBlank())AlertDialog.Builder(act).setTitle("Применить «${p.optString("name") }»?").setMessage("Могут запуститься программы и измениться громкость или оформление PocketLink. При ошибке уже выполненные шаги не отменяются.")
                .setNegativeButton("Отмена",null).setPositiveButton("Применить"){_,_->request=UUID.randomUUID().toString();val sent=request;Hub.send("profiles.run","id" to p.optString("id"),"requestId" to request,"timestamp" to System.currentTimeMillis());render();timeout=Runnable{if(request==sent){request="";render();Hub.toast("Не получен результат профиля. Проверьте состояние на ПК; не запускайте повторно вслепую.")}};root.postDelayed(timeout!!,16000)}.show()})
            body.addView(card,lp(b=12,ctx=act))
        }
        body.addView(btn(act,"Обновить список",3){Hub.send("profiles.get")})
    }
}
