package com.pocketlink.app

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** Phone-owned keyboard sequences, compatible with the existing Windows key protocol. */
internal object MacroSyntax {
    data class Step(val key:String="",val mods:List<String> = emptyList(),val wait:Int=0)
    fun parse(text:String):List<Step>{
        val lines=text.lines().map{it.trim()}.filter{it.isNotEmpty()};require(lines.size in 1..32){"Нужно от 1 до 32 шагов"}
        return lines.map{line->
            if(line.startsWith("wait ",true)){
                val ms=line.substring(5).trim().toIntOrNull();require(ms!=null&&ms in 100..10000){"Пауза: wait 100…10000 (мс)"};Step(wait=ms)
            }else{
                val parts=line.lowercase(Locale.ROOT).split('+').map{it.trim()};val key=parts.last();val mods=parts.dropLast(1)
                require(mods.distinct().size==mods.size&&mods.all{it in listOf("ctrl","alt","shift","win")}){"Модификаторы: Ctrl, Alt, Shift, Win"}
                require(key.matches(Regex("[a-z0-9]|f([1-9]|1[0-9]|2[0-4])"))||key in setOf("enter","tab","esc","space","backspace","delete","home","end","pageup","pagedown","left","right","up","down","playpause","next","prev","volup","voldown","mute")){"Неизвестная клавиша: $key"}
                Step(key,mods)
            }
        }
    }
}

class MacroPage(act:MainActivity):Page(act){
    private val store=act.getSharedPreferences("macros",Context.MODE_PRIVATE)
    private val body=vbox(act,16)
    private val handler=Handler(Looper.getMainLooper())
    private var running=false
    private var next:Runnable?=null
    private var progressText=""
    private var connectedPc=""
    override val root:View=ScrollView(act).apply{addView(body)}
    private fun items():List<JSONObject>{val a=runCatching{JSONArray(store.getString("items","[]"))}.getOrDefault(JSONArray());return (0 until a.length()).mapNotNull{a.optJSONObject(it)}}
    private fun save(items:List<JSONObject>){store.edit().putString("items",JSONArray(items).toString()).apply();render()}
    override fun onShow(){render()}
    override fun onHide(){cancel();super.onHide()}
    override fun onHub(ev:String,data:Any?){if(ev=="state"&&running&&(Hub.state!=Hub.State.ONLINE||Hub.connectedId!=connectedPc)){cancel();render()}}
    private fun cancel(){next?.let(handler::removeCallbacks);next=null;running=false;progressText="Макрос остановлен"}
    private fun render(){
        body.removeAllViews();body.addView(pageHeading(act,"Мои макросы","Несколько сочетаний клавиш одной кнопкой"))
        body.addView(muted(act,"Макросы хранятся на телефоне. Выполняются только в открытом экране, с подтверждением и разрешением клавиатуры на ПК. При уходе или обрыве останавливаются."))
        if(progressText.isNotEmpty())body.addView(infoBanner(act,progressText),lp(t=10,ctx=act))
        if(running)body.addView(btn(act,"Остановить макрос",2){cancel();render()},lp(t=10,ctx=act))
        body.addView(btn(act,"+ Новый макрос",1){edit(null)},lp(t=12,ctx=act))
        val list=items()
        if(list.isEmpty())body.addView(muted(act,"Например: Ctrl + C → пауза → Alt + Tab → Ctrl + V"),lp(t=16,ctx=act))
        list.forEach{item->val box=card(act,14)
            box.addView(tv(act,item.optString("name"),17f,T.text,true))
            box.addView(muted(act,item.optString("steps"),12f),lp(t=6,ctx=act))
            box.addView(btn(act,"Запустить"){confirm(item)},lp(t=8,ctx=act))
            box.addView(actionRow(act,"Изменить","Шаги и название"){edit(item)},lp(t=4,ctx=act))
            body.addView(box,lp(t=10,ctx=act))}
    }
    private fun edit(old:JSONObject?){
        if(running){Hub.toast("Сначала остановите макрос");return}
        if(old==null&&items().size>=40){Hub.toast("Можно сохранить до 40 макросов");return}
        val box=vbox(act,18);val name=input(act,"Название").apply{setText(old?.optString("name")?:"")}
        val steps=input(act,"Шаги, каждый с новой строки").apply{isSingleLine=false;minLines=5;maxLines=12;setText(old?.optString("steps")?:"ctrl + c\nwait 500\nalt + tab\nwait 500\nctrl + v")}
        box.addView(name);box.addView(muted(act,"Сочетание на строку. Пауза: wait 500 (мс). До 32 шагов; пауза 100–10000 мс."),lp(t=8,ctx=act));box.addView(steps,lp(t=8,ctx=act))
        val builder=AlertDialog.Builder(act).setTitle(if(old==null)"Новый макрос" else "Изменить макрос").setView(ScrollView(act).apply{addView(box)}).setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null)
        if(old!=null)builder.setNeutralButton("Удалить"){_,_->save(items().filter{it.optString("id")!=old.optString("id")})}
        val dialog=builder.create();dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            if(name.text.isBlank()){name.error="Укажите название";return@setOnClickListener}
            try{MacroSyntax.parse(steps.text.toString())}catch(e:IllegalArgumentException){steps.error=e.message;return@setOnClickListener}
            val id=old?.optString("id")?:UUID.randomUUID().toString();val entry=JSONObject().put("id",id).put("name",name.text.toString().trim().take(60)).put("steps",steps.text.toString().trim())
            save(items().filter{it.optString("id")!=id}+entry);dialog.dismiss()
        }};dialog.show()
    }
    private fun confirm(item:JSONObject){
        if(running){Hub.toast("Сначала остановите текущий макрос");return}
        if(Hub.state!=Hub.State.ONLINE||!Hub.can("keyboard")){Hub.toast("Подключите ПК и разрешите клавиатуру");return}
        val selected = Hub.connectedId ?: return
        AlertDialog.Builder(act).setTitle(item.optString("name")).setMessage("Выполнить шаги в активном окне ПК?\n\n"+item.optString("steps"))
            .setNegativeButton("Отмена",null).setPositiveButton("Выполнить"){_,_->
                val steps=runCatching{MacroSyntax.parse(item.optString("steps"))}.getOrElse{Hub.toast("Проверьте шаги макроса");return@setPositiveButton}
                connectedPc=selected;running=true;runStep(steps,0)
            }.show()
    }
    private fun runStep(steps:List<MacroSyntax.Step>,index:Int){
        if(!running)return
        if(Hub.state!=Hub.State.ONLINE||Hub.connectedId!=connectedPc||!Hub.can("keyboard")||!Modules.enabled(act,"tools")){cancel();render();return}
        if(index==steps.size){running=false;next=null;progressText="Все шаги отправлены на ПК";render();return}
        val step=steps[index];progressText="Шаг ${index+1} из ${steps.size}";render()
        if(step.wait==0)Hub.send(JSONObject().put("t","key").put("k",step.key).put("m",JSONArray(step.mods)))
        next=Runnable{runStep(steps,index+1)}.also{handler.postDelayed(it,if(step.wait>0)step.wait.toLong()else 120L)}
    }
}
