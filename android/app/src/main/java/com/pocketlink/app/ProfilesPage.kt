package com.pocketlink.app

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A confirmation belongs to one connection and one version of an owner-defined profile. */
class ProfilesPage(act:MainActivity):Page(act) {
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply {
        val width=if(resources.configuration.screenWidthDp>760) act.dp(760) else -1
        addView(body,FrameLayout.LayoutParams(width,-2,Gravity.CENTER_HORIZONTAL))
    }
    private var shown=false
    private var owner:PcConnection?=null
    private var pc:String?=null
    private var state:JSONObject?=null
    private var request=""
    private var notice=""
    private var confirmation:AlertDialog?=null
    private var selected:JSONObject?=null
    private var result:AlertDialog?=null
    private val timeout=Runnable {
        if(shown && request.isNotEmpty()){
            request=""
            notice="Нет ответа. Проверьте результат на ПК перед повторным запуском."
            render()
        }
    }

    private fun available()=shown && Hub.state==Hub.State.ONLINE && owner!=null && owner===Hub.conn &&
        pc==Hub.connectedId && owner?.isConnected==true && Hub.supportsProfiles &&
        Modules.enabled(act,"profiles") && Hub.remoteModuleEnabled("profiles") && Hub.can("commands")

    private fun restrictions(p:JSONObject)=when {
        !p.isNull("volume") && !Hub.can("audio") -> "Разрешите этому устройству управление звуком в PocketLink на ПК."
        p.optBoolean("requiresApps") && !Hub.remoteModuleEnabled("apps") -> "Включите управление программами на ПК."
        else -> ""
    }
    private fun items()=ScenarioRules.objects((state?:Hub.pcProfiles).optJSONArray("items")?:JSONArray())
    private fun current(p:JSONObject):Boolean {
        if(!available() || restrictions(p).isNotBlank())return false
        val id=p.optString("id")
        val version=p.optString("revision")
        return id.isNotBlank() && items().any { other ->
            other.optString("id")==id && restrictions(other).isBlank() &&
                if(version.isEmpty())other.toString()==p.toString() else other.optString("revision")==version
        }
    }
    private fun clearRequest() {
        root.removeCallbacks(timeout)
        request=""
    }
    private fun reset() {
        clearRequest()
        confirmation?.dismiss()
        confirmation=null
        result?.dismiss()
        result=null
        selected=null
        state=null
        notice=""
    }
    private fun sync() {
        if(owner!==Hub.conn || pc!=Hub.connectedId || Hub.state!=Hub.State.ONLINE)reset()
        owner=Hub.conn
        pc=Hub.connectedId
        state=null
        if(!available())reset()
        render()
    }
    private fun refresh() {
        if(available() && request.isEmpty())owner?.sendJson(JSONObject().put("t","profiles.get"))
    }
    override fun onHide() {
        shown=false
        reset()
        owner=null
        pc=null
    }
    override fun onShow() {
        shown=true
        sync()
        refresh()
    }
    override fun onHub(ev:String,data:Any?) {
        if(!shown)return
        if(ev=="state" || ev=="config"){sync();return}
        if(ev!="json" || data !is JSONObject || !available())return
        when(data.optString("t")){
            "profiles.list"->{state=data;notice="";render()}
            "profiles.result"->{
                if(request.isEmpty() || request!=data.optString("requestId"))return
                clearRequest()
                render()
                result?.dismiss()
                result=AlertDialog.Builder(act)
                    .setTitle(if(data.optBoolean("ok"))"Профиль применён" else "Профиль не завершён")
                    .setMessage(data.optString("message"))
                    .setPositiveButton("Понятно",null).show()
            }
            "denied"->{
                val kind=data.optString("for")
                if(!(kind.startsWith("profiles.") || kind.isBlank() && data.optString("what") in setOf("profiles","commands")))return
                clearRequest()
                confirmation?.dismiss()
                selected=null
                notice=data.optString("reason").ifBlank { "ПК отклонил запрос. Проверьте разрешения команд в PocketLink на ПК." }
                render()
            }
        }
    }
    private fun confirm(p:JSONObject,link:PcConnection) {
        if(link!==owner || request.isNotEmpty() || !current(p) || confirmation?.isShowing==true)return
        selected=p
        confirmation=AlertDialog.Builder(act)
            .setTitle("Применить «${p.optString("name")}»?")
            .setMessage("Компьютер «${Hub.pcName}».\n\nМогут запуститься программы и измениться громкость или оформление. При ошибке уже выполненные шаги не отменяются.")
            .setNegativeButton("Отмена",null)
            .setPositiveButton("Применить"){_,_->
                if(selected!==p || link!==owner || request.isNotEmpty() || !current(p))return@setPositiveButton
                request=UUID.randomUUID().toString()
                val packet=JSONObject().put("t","profiles.run").put("id",p.getString("id"))
                    .put("requestId",request).put("timestamp",System.currentTimeMillis())
                p.optString("revision").takeIf{it.isNotBlank()}?.let { packet.put("revision",it) }
                selected=null
                notice=""
                link.sendJson(packet)
                root.postDelayed(timeout,16000)
                render()
            }.setOnDismissListener { if(selected===p)selected=null }.show()
    }

    private fun render(){
        if(selected?.let{!current(it)}==true) {
            confirmation?.dismiss()
            selected=null
            notice="Настройки изменились. Проверьте профиль и подтвердите ещё раз."
        }
        body.removeAllViews()
        body.addView(pageHeading(act,"Профили ПК",Hub.pcName.ifBlank { "Свои наборы действий и настроек" }))
        if(Hub.state!=Hub.State.ONLINE || owner?.isConnected!=true){
            body.addView(emptyState(act,"Нет связи с ПК","Подключитесь, чтобы получить профили этого компьютера."))
            return
        }
        if(!Hub.supportsProfiles){
            body.addView(emptyState(act,"Обновите PocketLink на ПК","Эта версия PocketLink для Windows ещё не поддерживает профили."))
            return
        }
        if(!available()){
            body.addView(emptyState(act,"Профили недоступны","Включите «Профили ПК» и разрешите этому устройству команды в Windows."))
            return
        }
        val link=owner?:return
        val data=state?:Hub.pcProfiles
        body.addView(muted(act,"Настройте шаги в разделе «Профили ПК» на компьютере. Разрешение на автозапуск выдаётся отдельно."),lp(b=12,ctx=act))
        val message=notice.ifBlank { data.optString("error") }
        if(message.isNotBlank())body.addView(muted(act,message),lp(b=12,ctx=act))
        val profiles=items()
        if(profiles.isEmpty() && message.isBlank())
            body.addView(emptyState(act,"Профилей пока нет","Создайте игровой, ночной или индивидуальный профиль на компьютере."))
        for(p in profiles){
            val panel=card(act,14)
            panel.addView(tv(act,p.optString("name"),18f,T.text,true))
            panel.addView(muted(act,p.optString("description").ifBlank{"Свой набор действий"}),lp(t=4,b=8,ctx=act))
            val auto=if(p.optBoolean("automationAllowed"))"разрешён" else "выключен"
            panel.addView(muted(act,"Команд · ${p.optInt("steps")}  •  Автозапуск $auto"),lp(b=8,ctx=act))
            if(!p.isNull("volume"))panel.addView(muted(act,"Громкость · ${p.optInt("volume")}%"),lp(b=8,ctx=act))
            val names=p.optJSONArray("stepNames")
            if(names!=null && names.length()>0)panel.addView(muted(act,(0 until names.length()).joinToString(" → "){names.optString(it)}),lp(b=8,ctx=act))
            if(data.optString("active")==p.optString("id"))panel.addView(muted(act,"Последний применённый профиль"),lp(b=8,ctx=act))
            val reason=restrictions(p)
            if(reason.isNotBlank())panel.addView(muted(act,reason))
            else panel.addView(btn(act,if(request.isBlank())"Применить" else "Выполняется…",1) {
                confirm(p,link)
            }.apply { isEnabled=request.isBlank() })
            body.addView(panel,lp(b=12,ctx=act))
        }
        body.addView(btn(act,"Обновить список",3){if(link===owner)refresh()}.apply { isEnabled=request.isEmpty() })
    }
}
