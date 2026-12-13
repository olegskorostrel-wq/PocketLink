package com.pocketlink.app

import android.content.Context
import android.view.View
import android.widget.*
import org.json.JSONArray

object SetupState {
    private fun store(ctx:Context)=ctx.getSharedPreferences("setup-v1",Context.MODE_PRIVATE)
    fun complete(ctx:Context)=store(ctx).getBoolean("complete",false)
    fun finish(ctx:Context){store(ctx).edit().putBoolean("complete",true).remove("selection").remove("step").apply()}
    fun upgrade(ctx:Context)=Prefs.pcs().isNotEmpty()||ctx.getSharedPreferences("modules",Context.MODE_PRIVATE).all.isNotEmpty()||ctx.getSharedPreferences("pocketlink",Context.MODE_PRIVATE).all.keys.any{it !in setOf("device_id")}
    fun step(ctx:Context)=store(ctx).getInt("step",0)
    fun step(ctx:Context,value:Int){store(ctx).edit().putInt("step",value).apply()}
    fun selection(ctx:Context):Set<String>{val raw=store(ctx).getString("selection",null)?:return if(upgrade(ctx))Modules.all.filter{!it.core&&Modules.enabled(ctx,it.id)}.map{it.id}.toSet()else recommended
        return runCatching{val a=JSONArray(raw);(0 until a.length()).map{a.getString(it)}.toSet()}.getOrDefault(recommended)}
    fun selection(ctx:Context,ids:Set<String>){store(ctx).edit().putString("selection",JSONArray(ids.toList()).toString()).apply()}
    val recommended=setOf("youtube","apps","notifications","gallery")
    fun apply(ctx:Context,selected:Set<String>){Modules.all.filter{!it.core}.forEach{if(Modules.enabled(ctx,it.id)!=(it.id in selected))Modules.setEnabled(ctx,it.id,it.id in selected)}}
}

class SetupPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{isFillViewport=true;addView(body)}
    private var step=SetupState.step(act).coerceIn(0,3)
    private var selected=SetupState.selection(act).toMutableSet()
    override fun onShow(){render()}
    private fun next(){SetupState.selection(act,selected);step++;SetupState.step(act,step);render()}
    private fun done(apply:Boolean){if(apply)SetupState.apply(act,selected);SetupState.finish(act);act.recreate()}
    private fun render(){
        body.removeAllViews()
        val emblem=ImageView(act).apply{setImageResource(if(step==0)R.drawable.ic_modules else if(step==3)R.drawable.ic_device else R.drawable.ic_automation);imageTintList=android.content.res.ColorStateList.valueOf(T.accent)}
        body.addView(emblem,lp(act.dp(36),act.dp(36),t=8,b=12,ctx=act))
        body.addView(muted(act,if(step==0)"POCKETLINK · ПОД ВАШИ ЗАДАЧИ"else"ШАГ $step ИЗ 3",12f),lp(b=8,ctx=act))
        when(step){
            0->{body.addView(pageHeading(act,if(SetupState.upgrade(act))"Настройте PocketLink"else"Ваш PocketLink","Выберите нужное. Остальное можно включить позже."))
                body.addView(muted(act,"Пульт, клавиатура, звук, экран ПК, файлы, буфер и питание входят в базу. Дополнительные модули работают только по вашему выбору. Устройства и ключи сохраняются."),lp(t=12,b=24,ctx=act))
                body.addView(btn(act,"Настроить под себя",1){next()})
                body.addView(btn(act,"Пока пропустить",3){if(!SetupState.upgrade(act))selected.clear();done(!SetupState.upgrade(act))},lp(t=10,ctx=act))}
            1->{body.addView(pageHeading(act,"С чего начнём?","Одна конфигурация вместо десятков вопросов"))
                val presets=listOf(Triple("Минимальный","Только базовое управление и обмен файлами",emptySet()),Triple("Рекомендуемый","База, уведомления, галерея, YouTube и программы",SetupState.recommended),Triple("Расширенный","Все готовые модули. Разрешения — по запросу",Modules.all.filter{!it.core}.map{it.id}.toSet()))
                presets.forEach{(title,detail,ids)->body.addView(actionRow(act,title+(if(selected==ids)" · выбран"else""),detail){selected=ids.toMutableSet();SetupState.selection(act,selected);render()},lp(t=10,ctx=act))}
                body.addView(actionRow(act,"Индивидуальный","Выберите модули на следующем шаге"){next()},lp(t=10,ctx=act));body.addView(btn(act,"Продолжить",1){next()},lp(t=24,ctx=act))}
            2->{body.addView(pageHeading(act,"Ваши возможности","${selected.size} дополнительных модулей · база всегда доступна"))
                body.addView(muted(act,"Модуль включается в интерфейсе. Камера, микрофон, отладка и системные доступы запрашиваются только при использовании. Драйверы автоматически не устанавливаются."),lp(b=12,ctx=act))
                Modules.all.filter{!it.core}.forEach{spec->body.addView(switchRow(act,spec.name,spec.description,spec.id in selected){value->if(value)selected+=spec.id else selected-=spec.id;SetupState.selection(act,selected)})}
                body.addView(btn(act,"Сохранить выбор",1){SetupState.apply(act,selected);next()},lp(t=20,ctx=act))}
            3->{body.addView(pageHeading(act,"Подключите устройство","Сканирование QR или поиск компьютера в сети"))
                body.addView(muted(act,"На Windows запустите PocketLink и откройте подключение телефона. Сканируйте QR-код. Подтверждайте только свои устройства. Для передачи между телефонами компьютер не нужен."),lp(t=12,b=20,ctx=act))
                body.addView(btn(act,"Подключить компьютер",1){act.showDevices()})
                body.addView(btn(act,"Начать пользоваться",3){done(false)},lp(t=10,ctx=act))
                body.addView(muted(act,"Выбор можно изменить в разделе «Модули». Повторный запуск мастера — в настройках."),lp(t=24,ctx=act))}
        }
        if(step>0)body.addView(btn(act,"Назад",3){step--;SetupState.step(act,step);render()},lp(t=12,ctx=act))
    }
}
