package com.pocketlink.app

import android.app.AlertDialog
import android.content.Context
import android.view.View
import android.widget.ScrollView

class ModulesPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    override fun onShow(){render()}
    private fun render(){
        body.removeAllViews();body.addView(pageHeading(act,"Менеджер модулей","Соберите PocketLink под себя"))
        body.addView(actionRow(act,"Мастер настройки","Минимальный, рекомендуемый или свой набор"){SetupState.step(act,0);act.openUtility(SetupPage(act))},lp(b=12,ctx=act))
        body.addView(actionRow(act,"Базовые возможности","Подключение, пульт, экран ПК, файлы, буфер и питание"){AlertDialog.Builder(act).setTitle("Всегда доступны").setMessage("Базовые функции не зависят от дополнительных модулей. Используйте избранное на главной для быстрого доступа. Интернет-доступ требует настроенного посредника.").setPositiveButton("Понятно",null).show()},lp(b=12,ctx=act))
        body.addView(muted(act,"Здесь только реализованные встроенные модули. Тяжёлые компоненты Windows устанавливаются отдельно с подтверждением. Непроверенные плагины не загружаются."),lp(b=8,ctx=act))
        Modules.ordered(act).filter{!it.core}.forEach{spec->
            val enabled=Modules.enabled(act,spec.id);val box=card(act,12)
            box.addView(switchRow(act,spec.name,spec.description,enabled){value->
                val dependents=Automation.dependentNames(spec.id)
                if(!value&&dependents.isNotEmpty())AlertDialog.Builder(act).setTitle("Выключить ${spec.name}?").setMessage("Будут приостановлены без удаления:\n"+dependents.joinToString("\n"))
                    .setNegativeButton("Отмена"){_,_->render()}.setPositiveButton("Выключить"){_,_->Modules.setEnabled(act,spec.id,false);render()}.show()
                else{Modules.setEnabled(act,spec.id,value);render()}
            })
            box.addView(muted(act,if(!enabled)"Выключен · настройки сохранены"else if(Hub.state==Hub.State.ONLINE&&!Hub.remoteModuleEnabled(spec.id))"Ограничен на этом ПК · проверьте разрешения устройства"else if(spec.id=="profiles"&&Hub.state==Hub.State.ONLINE&&!Hub.supportsProfiles)"Обновите PocketLink на ПК"else when(spec.id){"automation"->if(Automation.active())"Отслеживает выбранные события"else"Готов · нет включённых правил";"camera","microphone","mirror","bluetooth"->"Готов · запускается вручную";else->if(Hub.state==Hub.State.ONLINE)"Доступен · ПК подключён"else"Включён · ожидает ПК"},12f),lp(b=8,ctx=act))
            box.isClickable=true;box.isFocusable=true;box.contentDescription=spec.name+", сведения и настройки";box.setOnClickListener{details(spec)}
            body.addView(box,lp(t=8,ctx=act))
        }
    }
    private fun details(spec:Modules.Spec){
        AlertDialog.Builder(act).setTitle(spec.name).setItems(arrayOf("Открыть функцию","Разрешения и совместимость","Настройки функции","Обновление","Очистить данные модуля")){_,choice->when(choice){
            0->Modules.open(act,spec.id)
            1->AlertDialog.Builder(act).setTitle("Разрешения и совместимость").setMessage("${spec.permissions}\n\n${spec.dependencies}\nAndroid 10+; отдельные функции зависят от возможностей устройства.\n\nРазрешения Windows задаются отдельно для каждого телефона. Системные разрешения Android выдаются при использовании. Выключение сохраняет их; отозвать можно в настройках Android.").setPositiveButton("Понятно",null).show()
            2->if(spec.id in listOf("notifications","communications","gallery"))act.openUtility(DevicePage(act,"Разрешения Android"))else Modules.open(act,spec.id)
            3->act.openUtility(UpdatesPage(act))
            4->AlertDialog.Builder(act).setTitle("Очистить ${spec.name}?").setMessage(if(spec.id=="automation")"Сценарии, макросы и история будут удалены. Сопряжения сохранятся."else"Будут сброшены только настройки этого модуля на телефоне. Доступы Android, Windows-компоненты и полученные файлы сохранятся.")
                .setNegativeButton("Отмена",null).setPositiveButton("Очистить"){_,_->clear(spec.id);render()}.show()
        }}.show()
    }
    private fun clear(id:String){
        Modules.setEnabled(act,id,false)
        if(id=="tablet")act.getSharedPreferences("second-display",Context.MODE_PRIVATE).edit().clear().apply()
        if(id=="automation"){Automation.save(emptyList());ScenarioSchedule.cancel(act);listOf("scenarios-v1","macros","scenario-draft","scenario-alarm-v1").forEach{act.getSharedPreferences(it,Context.MODE_PRIVATE).edit().clear().apply()}}
        val prefs=act.getSharedPreferences("pocketlink",Context.MODE_PRIVATE);val edit=prefs.edit()
        val keys=when(id){"camera"->setOf("camera_quality","camera_facing");"bluetooth"->prefs.all.keys.filter{it.startsWith("gamepad_button_")}.toSet();"notifications"->setOf("share_notifs");"communications"->setOf("share_sms","share_calls");"gallery"->setOf("share_photos");else->emptySet()}
        keys.forEach{edit.remove(it)};edit.apply();Hub.toast("Данные модуля очищены. Он выключен.")
    }
}
