package com.pocketlink.app

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.widget.ScrollView
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal class PowerTimerPage(act:MainActivity):Page(act) {
    private val body=vbox(act,16)
    private val target=Prefs.pcByHost(Hub.pcHost)?.fingerprint?:Prefs.lastPc()?.fingerprint.orEmpty()
    override val root:View=ScrollView(act).apply{addView(body)}
    private val status=muted(act,"")
    private val countdown=tv(act,"",32f,T.text,true)
    private val deadline=muted(act,"")
    private val options=vbox(act)
    private val events=vbox(act)
    private val cancel=btn(act,"Отменить таймер",2){request("cancel")}
    private var data=JSONObject()
    private var received=0L
    private var pending=""
    private var visible=false
    private var ticks=0
    private val timeout=Runnable{if(pending.isNotEmpty()){pending="";status.text="ПК не ответил. Нажмите «Обновить состояние», чтобы проверить результат";controls()}}
    private val tick=object:Runnable{override fun run(){if(!visible)return;updateCountdown();if(++ticks%5==0&&pending.isEmpty()&&available())request("get");Hub.main.postDelayed(this,1000)}}
    private fun available()=Hub.state==Hub.State.ONLINE&&Prefs.pcByHost(Hub.pcHost)?.fingerprint==target&&Hub.supportsPowerTimer&&Hub.can("power")
    private fun serverNow()=if(data.has("now"))data.optLong("now")+(SystemClock.elapsedRealtime()-received)else System.currentTimeMillis()
    private fun request(action:String,extra:JSONObject=JSONObject()){
        if(!available()){status.text="Подключите ПК, обновите PocketLink и разрешите управление питанием";controls();return}
        if(pending.isNotEmpty())return
        pending=java.util.UUID.randomUUID().toString()
        val request=JSONObject(extra.toString()).put("t","power.timer").put("action",action).put("requestId",pending)
        if(action!="get")request.put("timestamp",serverNow()).put("expectedId",data.optString("id"))
        Hub.send(request);Hub.main.removeCallbacks(timeout);Hub.main.postDelayed(timeout,12000);controls()
    }
    private fun confirm(extra:JSONObject,title:String){AlertDialog.Builder(act).setTitle(title).setMessage("Таймер сохранится при закрытии PocketLink и отключении телефона. Несохранённые данные в программах могут остановить выключение.").setPositiveButton("Установить"){_,_->request("set",extra)}.setNegativeButton("Отмена",null).show()}
    private fun minutes(value:Int){confirm(JSONObject().put("mode","minutes").put("minutes",value),"Выключить ПК через $value мин?")}
    init{
        body.addView(pageHeading(act,"Таймер выключения","Отсчёт выполняется на компьютере"))
        body.addView(card(act,16).apply{addView(countdown);addView(deadline,lp(t=6,ctx=act));addView(status,lp(t=8,ctx=act));addView(cancel,lp(t=12,ctx=act))})
        body.addView(options,lp(t=12,ctx=act))
        for(values in listOf(listOf(15,30),listOf(60,120))){val row=hbox(act);values.forEachIndexed{index,value->row.addView(btn(act,"Через $value мин"){minutes(value)},lp(0,weight=1f,r=if(index==0)6 else 0,ctx=act))};options.addView(row,lp(t=6,ctx=act))}
        options.addView(btn(act,"Свой интервал"){
            val edit=input(act,"От 1 до 1440 минут").apply{inputType=InputType.TYPE_CLASS_NUMBER;setText("30")}
            val box=vbox(act,18).apply{addView(edit)}
            val dialog=AlertDialog.Builder(act).setTitle("Через сколько минут?").setView(box).setNegativeButton("Отмена",null).setPositiveButton("Далее",null).create()
            dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{val value=edit.text.toString().toIntOrNull();if(value==null||value !in 1..1440)edit.error="Введите от 1 до 1440 минут"else{dialog.dismiss();minutes(value)}}};dialog.show()
        },lp(t=8,ctx=act))
        options.addView(btn(act,"В определённое время ПК"){
            val now=Instant.ofEpochMilli(serverNow()).atOffset(ZoneOffset.ofTotalSeconds(data.optInt("offsetMinutes")*60)).plusMinutes(30)
            TimePickerDialog(act,{_,hour,minute->val time="%02d:%02d".format(hour,minute);confirm(JSONObject().put("mode","clock").put("at",time),"Выключить в $time по времени ПК? Если время прошло — завтра")},now.hour,now.minute,true).show()
        },lp(t=8,ctx=act))
        body.addView(card(act,16).apply{
            addView(tv(act,"Выключить после…",20f,T.text,true))
            addView(muted(act,"Выберите уже начатое действие. PocketLink на ПК должен работать в трее. Перезапуск отменяет ожидание."),lp(t=8,ctx=act))
            addView(events,lp(t=8,ctx=act))
        },lp(t=14,ctx=act))
        body.addView(btn(act,"Обновить состояние"){request("get")},lp(t=12,ctx=act))
        body.addView(muted(act,"Работает, пока пользователь вошёл в Windows, в том числе при заблокированном экране. Не будит спящий ПК и не запускает пропущенное выключение после выхода или сна."),lp(t=12,ctx=act))
    }
    private fun controls(){
        val enabled=available()&&pending.isEmpty()&&data.has("now")&&data.optString("phase")!="error"
        fun enable(view:View){view.isEnabled=enabled;if(view is android.view.ViewGroup)(0 until view.childCount).forEach{enable(view.getChildAt(it))}}
        enable(options);cancel.isEnabled=enabled&&data.optBoolean("active")
        events.removeAllViews()
        val list=data.optJSONArray("events")
        if(list!=null)for(index in 0 until list.length()){
            val option=list.optJSONObject(index)?:continue
            events.addView(btn(act,option.optString("label")){
                val delays=intArrayOf(1,3,5,10)
                AlertDialog.Builder(act).setTitle("Сколько минут оставить на отмену?")
                    .setItems(delays.map{"$it мин"}.toTypedArray()){_,choice->
                        AlertDialog.Builder(act).setTitle(option.optString("label"))
                            .setMessage(option.optString("detail")+"\n\nПосле завершения начнётся отсчёт ${delays[choice]} мин. Можно отменить. PocketLink на ПК должен работать; перезапуск отменяет ожидание.")
                            .setPositiveButton("Включить"){_,_->request("set",JSONObject().put("mode","event").put("event",option.optString("event")).put("sourceToken",option.optString("sourceToken")).put("graceMinutes",delays[choice]))}
                            .setNegativeButton("Отмена",null).show()
                    }.setNegativeButton("Отмена",null).show()
            }.apply{isEnabled=enabled&&option.optBoolean("ready")},lp(t=6,ctx=act))
            events.addView(muted(act,option.optString("detail")),lp(t=4,b=6,ctx=act))
        }
    }
    private fun updateCountdown(){
        if(data.optString("phase")=="waiting")countdown.text="Ожидание события"
        else if(data.optBoolean("active")){
            val remaining=((data.optLong("deadline")-serverNow()+999)/1000).coerceAtLeast(0)
            countdown.text="%02d:%02d:%02d".format(remaining/3600,remaining/60%60,remaining%60)
        }else countdown.text=if(!data.has("now"))"Нет данных"else if(data.optString("phase")=="error")"Не удалось проверить"else"Таймер выключен"
        if(!available())status.text=if(Hub.state!=Hub.State.ONLINE)"Нет связи с ПК. Отключение телефона не отменяет таймер Windows"else if(Prefs.pcByHost(Hub.pcHost)?.fingerprint!=target)"Подключён другой ПК. Откройте его таймер заново"else"Для таймера обновите PocketLink на ПК и разрешите питание"
    }
    override fun onShow(){visible=true;request("get");Hub.main.removeCallbacks(tick);tick.run()}
    override fun onHide(){visible=false;pending="";Hub.main.removeCallbacks(tick);Hub.main.removeCallbacks(timeout)}
    override fun onHub(ev:String,value:Any?){
        if(ev=="json"&&value is JSONObject&&value.optString("t")=="power.timer.changed"){if(visible&&pending.isEmpty())request("get");return}
        if(ev=="json"&&value is JSONObject&&value.optString("t")=="power.timer"&&value.optString("requestId")==pending&&pending.isNotEmpty()){
            pending="";Hub.main.removeCallbacks(timeout);data=JSONObject(value.toString());received=SystemClock.elapsedRealtime()
            status.text=value.optString("error").ifEmpty{value.optString("message")}
            deadline.text=if(value.has("deadline"))Instant.ofEpochMilli(value.optLong("deadline")).atOffset(ZoneOffset.ofTotalSeconds(value.optInt("deadlineOffsetMinutes",value.optInt("offsetMinutes"))*60)).format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))+" · время ПК"else""
            controls();updateCountdown()
        }else if(ev=="state"||ev=="config"){controls();updateCountdown()}
    }
}
