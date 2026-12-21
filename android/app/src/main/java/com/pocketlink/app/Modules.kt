package com.pocketlink.app

import android.app.AlertDialog
import android.content.Context
import android.view.View
import android.widget.ScrollView
import org.json.JSONArray

/** Local built-in modules. Core pairing, permissions, files and updates stay independent. */
object Modules {
    data class Spec(val id:String,val name:String,val description:String,val icon:Int,val core:Boolean=false,val permissions:String="Не требуются",val dependencies:String="Встроен в APK")
    val all=listOf(
        Spec("profiles","Профили ПК","Наборы действий, громкости и оформления",R.drawable.ic_tune,permissions="Разрешённые команды ПК; для автозапуска — сценарии",dependencies="Windows PocketLink с модулем профилей"),
        Spec("automation","Сценарии","Локальные события и автоматизация",R.drawable.ic_automation,permissions="Уведомления и звонки по выбору. Точная геолокация нужна только для фильтра по имени Wi-Fi."),
        Spec("remote","Пульт","Тачпад, клавиатура и мультимедиа",R.drawable.ic_pointer,true),
        Spec("tools","Клавиши и питание","Горячие клавиши и питание ПК",R.drawable.ic_tools,true),
        Spec("apps","Программы и процессы","Запуск программ и управление процессами",R.drawable.ic_tools),
        Spec("notifications","Уведомления","Просмотр, ответы и закрытие с ПК",R.drawable.ic_bell,permissions="Доступ к уведомлениям Android"),
        Spec("communications","SMS и звонки","Сообщения, контакты и телефонные звонки",R.drawable.ic_chat,permissions="SMS, контакты и телефон — отдельно по запросу"),
        Spec("gallery","Галерея телефона","Фото и видео телефона на ПК",R.drawable.ic_folder,permissions="Фото и видео Android"),
        Spec("screen","Экран ПК","Просмотр и управление",R.drawable.ic_display,true),
        Spec("tablet","Второй экран","Планшет как отдельный монитор Windows",R.drawable.ic_second_display,
            permissions="Доступ к экрану на ПК. Для ввода разрешите мышь и клавиатуру.",
            dependencies="Windows с Virtual Display Driver. Для USB также нужны ADB и отладка по USB. Для Wi-Fi достаточно одной локальной сети."),
        Spec("youtube","YouTube","Поиск видео и пульт",R.drawable.ic_display),
        Spec("audio","Микшер","Приложения и выход звука",R.drawable.ic_device,true),
        Spec("desktop","Окна и состояние ПК","Мониторы и датчики",R.drawable.ic_display),
        Spec("mirror","Экран телефона","scrcpy через USB или Wi-Fi",R.drawable.ic_display),
        Spec("camera","Веб-камера","Камера телефона для ПК",R.drawable.ic_camera,permissions="Камера Android",dependencies="На Windows 10 x64 от версии 2004 нужен PocketLink для ПК 1.14.24 или новее и программа с поддержкой DirectShow. На Windows 10 и 11 установите компонент в разделе «Веб-камера» на ПК."),
        Spec("microphone","Микрофон","Голос и Push-to-Talk",R.drawable.ic_mic,permissions="Микрофон Android",dependencies="Windows: VB-CABLE"),
        Spec("bluetooth","Bluetooth","Пульт и геймпад",R.drawable.ic_pointer,permissions="Bluetooth Android"),
        Spec("nearby","Телефон ↔ телефон","Передача рядом без интернета",R.drawable.ic_folder,true))
    private fun store(ctx:Context)=ctx.getSharedPreferences("modules",Context.MODE_PRIVATE)
    fun enabled(ctx:Context,id:String):Boolean {
        val spec=all.find{it.id==id}?:return false;if(spec.core)return true
        val legacy=when(id){"profiles","tablet"->false;"apps"->store(ctx).getBoolean("enabled_tools",true);"notifications"->Prefs.shareNotifs;"communications"->Prefs.shareSms||Prefs.shareCalls;"gallery"->Prefs.sharePhotos;else->true}
        return store(ctx).getBoolean("enabled_$id",legacy)
    }
    fun available(ctx:Context,id:String) = enabled(ctx,id) &&
        (id=="automation" || id=="tablet" || Hub.state!=Hub.State.ONLINE || Hub.remoteModuleEnabled(id))
    fun onHome(ctx:Context,id:String)=store(ctx).getBoolean("home_$id",true)
    fun show(ctx:Context,id:String,value:Boolean){store(ctx).edit().putBoolean("home_$id",value).apply()}
    fun ordered(ctx:Context):List<Spec>{
        val saved=runCatching{JSONArray(store(ctx).getString("order","[]"))}.getOrDefault(JSONArray())
        val ids=(0 until saved.length()).map{saved.optString(it)}.distinct()
        return ids.mapNotNull{id->all.find{it.id==id}}+all.filter{it.id !in ids}
    }
    fun move(ctx:Context,id:String,direction:Int){
        val list=ordered(ctx).map{it.id}.toMutableList();val index=list.indexOf(id);val target=index+direction
        if(index<0 || target !in list.indices)return
        java.util.Collections.swap(list,index,target);store(ctx).edit().putString("order",JSONArray(list).toString()).apply()
    }
    fun setEnabled(ctx:Context,id:String,value:Boolean){
        require(all.any{it.id==id&&!it.core})
        store(ctx).edit().putBoolean("enabled_$id",value).apply()
        if(!value)when(id){
            "camera"->{PhoneCameraService.stop(ctx);Hub.send("camera.stop")}
            "microphone"->PhoneMicrophoneService.stop(ctx)
            "nearby"->{NearbyTransfer.init(ctx);NearbyTransfer.stop()}
            "tablet"->Hub.closeTabletUsb()
            "mirror"->Hub.send("mirror.stop")
        }
        if(!value)Automation.pauseDependingOn(id)
        if(id=="automation"){Automation.init(ctx);Automation.refresh()}
        if (id in listOf("notifications","communications","gallery")) Features.sharingChanged()
        else if(Hub.state==Hub.State.ONLINE) Hub.sendCapabilities()
        Hub.emit("modules",id)
    }
    fun id(page:Page):String?=when(page){
        is ScenarioPage->"automation";is ProfilesPage->"profiles"
        is MacroPage->"automation";is ToolsPage->page.moduleId;is DesktopPage->"desktop";is TabletPage->"tablet";is ScreenPage->null
        is YouTubePage->"youtube";is MixerPage->"audio";is MirrorHelpPage->"mirror"
        is WebcamPage->"camera";is MicrophonePage->"microphone";is BluetoothPage->"bluetooth";else->null
    }
    fun allow(act:MainActivity,id:String):Boolean{
        if(enabled(act,id)){
            if(id!="automation"&&id!="tablet"&&Hub.state==Hub.State.ONLINE&&!Hub.remoteModuleEnabled(id)){
                AlertDialog.Builder(act).setTitle("Модуль недоступен на этом ПК").setMessage("В PocketLink на компьютере откройте «Модули» или разрешения этого телефона. Настройки на телефоне сохранены.").setPositiveButton("Понятно",null).show();return false
            }
            return true
        }
        AlertDialog.Builder(act).setTitle("Модуль выключен").setMessage("Включите его в разделе «Модули». Настройки функции сохранены.")
            .setNegativeButton("Закрыть",null).setPositiveButton("Модули"){_,_->act.openUtility(ModulesPage(act))}.show();return false
    }
    fun open(act:MainActivity,id:String){
        if(!allow(act,id))return
        if(id=="nearby"){act.startActivity(android.content.Intent(act,NearbyActivity::class.java));return}
        val page=when(id){"profiles"->ProfilesPage(act);"automation"->ScenarioPage(act);"remote"->RemotePage(act);"tools"->ToolsPage(act);"apps"->ToolsPage(act).apply{openSection(1)};"screen"->ScreenPage(act);"youtube"->YouTubePage(act)
            "tablet"->TabletPage(act)
            "audio"->MixerPage(act);"desktop"->DesktopPage(act);"mirror"->MirrorHelpPage(act);"camera"->WebcamPage(act)
            "microphone"->MicrophonePage(act);"bluetooth"->BluetoothPage(act);"notifications","communications","gallery"->DevicePage(act,"Обмен с телефоном");else->return}
        act.openUtility(page)
    }
}
