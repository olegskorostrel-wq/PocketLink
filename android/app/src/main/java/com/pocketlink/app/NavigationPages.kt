package com.pocketlink.app

import android.app.AlertDialog
import android.content.*
import android.view.*
import android.widget.*
import org.json.JSONArray

/** Stable destination IDs keep personalization independent from translated labels and page classes. */
object Destinations {
    data class Item(val id:String,val title:String,val detail:String,val icon:Int,val group:String,val module:String?=null)
    val all=listOf(
        Item("remote","Тачпад","Мышь и перетаскивание",R.drawable.ic_pointer,"control","remote"),
        Item("keyboard","Клавиатура","Текст и сочетания клавиш",R.drawable.ic_keyboard,"control","remote"),
        Item("media","Мультимедиа","Воспроизведение и громкость",R.drawable.ic_play,"control","remote"),
        Item("audio","Микшер","Приложения и устройства звука",R.drawable.ic_volume,"control","audio"),
        Item("screen","Экран ПК","Просмотр и управление",R.drawable.ic_display,"control","screen"),
        Item("youtube","YouTube","Поиск и управление видео",R.drawable.ic_play,"control","youtube"),
        Item("presenter","Презентации","Переключение слайдов",R.drawable.ic_presenter,"control","remote"),
        Item("bluetooth","Геймпад и Bluetooth","Беспроводной пульт",R.drawable.ic_remote,"control","bluetooth"),
        Item("shortcuts","Горячие клавиши","Свои кнопки и справочник",R.drawable.ic_tools,"control","tools"),
        Item("files","Файлы ПК","Папки и документы",R.drawable.ic_folder,"files"),
        Item("nearby","Телефон ↔ телефон","Передача рядом без интернета",R.drawable.ic_send,"files","nearby"),
        Item("transfers","Очередь передач","Прогресс и история",R.drawable.ic_download,"files"),
        Item("clipboard","Буфер обмена","Текст между устройствами",R.drawable.ic_copy,"files"),
        Item("clip.send","Отправить буфер","Телефон → ПК",R.drawable.ic_upload,"quick"),
        Item("clip.get","Получить буфер","ПК → телефон",R.drawable.ic_download,"quick"),
        Item("wake","Включить ПК","Wake-on-LAN",R.drawable.ic_power,"quick"),
        Item("shutdown","Выключить ПК","С подтверждением",R.drawable.ic_power,"quick"),
        Item("shutdown.timer","Таймер выключения","Интервал или время ПК",R.drawable.ic_timer,"quick"),
        Item("lock","Заблокировать ПК","Экран блокировки Windows",R.drawable.ic_device,"quick"),
        Item("automation","Автоматизации","События, условия и действия",R.drawable.ic_automation,"scenario","automation"),
        Item("profiles","Профили ПК","Игровой, ночной и свои наборы",R.drawable.ic_tune,"module","profiles"),
        Item("macros","Макросы","Последовательности клавиш",R.drawable.ic_tools,"scenario","automation"),
        Item("notifications","Уведомления","Зеркалирование на ПК",R.drawable.ic_bell,"module","notifications"),
        Item("communications","SMS и звонки","Сообщения и контакты",R.drawable.ic_chat,"module","communications"),
        Item("gallery","Галерея телефона","Фото и видео на ПК",R.drawable.ic_folder,"module","gallery"),
        Item("apps","Программы","Запуск установленных приложений",R.drawable.ic_tools,"module","apps"),
        Item("processes","Процессы","Список и завершение",R.drawable.ic_process,"module","apps"),
        Item("desktop","Состояние ПК","Окна, мониторы и датчики",R.drawable.ic_display,"module","desktop"),
        Item("power","Питание","Выключение и таймер",R.drawable.ic_power,"control"),
        Item("camera","Веб-камера","Телефон как камера ПК",R.drawable.ic_camera,"module","camera"),
        Item("microphone","Микрофон","Голос и Push-to-Talk",R.drawable.ic_mic,"module","microphone"),
        Item("mirror","Экран телефона","scrcpy: USB и Wi-Fi",R.drawable.ic_screen,"module","mirror"))
    fun available(act:MainActivity)=all.filter{it.module==null||Modules.enabled(act,it.module)&&(it.module=="automation"||Hub.state!=Hub.State.ONLINE||Hub.remoteModuleEnabled(it.module))}
    fun open(act:MainActivity,id:String){
        val item=all.find{it.id==id}?:return
        if(item.module!=null&&!Modules.allow(act,item.module))return
        act.window.decorView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        fun online(permission:String,run:()->Unit){if(Hub.state!=Hub.State.ONLINE)Hub.toast("Подключите компьютер")else if(!Hub.can(permission))Hub.toast("Разрешите действие в настройках ПК")else run()}
        when(id){
            "shutdown.timer"->act.openUtility(PowerTimerPage(act))
            "keyboard"->act.openUtility(RemotePage(act).apply{openSection(0)})
            "media"->act.openUtility(RemotePage(act).apply{openSection(1)})
            "presenter"->act.openUtility(RemotePage(act).apply{openSection(2)})
            "shortcuts"->act.openUtility(ToolsPage(act))
            "apps"->act.openUtility(ToolsPage(act).apply{openSection(1)})
            "processes"->act.openUtility(ToolsPage(act).apply{openSection(2)})
            "power"->act.openUtility(ToolsPage(act).apply{openSection(3)})
            "macros"->act.openUtility(MacroPage(act))
            "files"->act.openUtility(FilesPage(act))
            "transfers"->act.openUtility(FilesPage(act).apply{openTransfers()})
            "clipboard"->act.openUtility(FilesPage(act).apply{openClipboard()})
            "wake"->{val pc=Prefs.lastPc();if(pc==null)act.showSettings()else Hub.wake(pc)}
            "shutdown"->online("power"){
                AlertDialog.Builder(act).setTitle("Выключить ПК?").setMessage("Сохраните открытые документы. Выполнить выключение?")
                    .setNegativeButton("Отмена",null).setPositiveButton("Выключить"){_,_->Hub.send("power","action" to "shutdown","delay" to 0)}.show()}
            "lock"->online("power"){Hub.send("power","action" to "lock","delay" to 0)}
            "clip.get"->online("clipboard"){Hub.send("clip.pc.request")}
            "clip.send"->online("clipboard"){
                val cm=act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text=runCatching{cm.primaryClip?.getItemAt(0)?.coerceToText(act)?.toString()}.getOrNull()
                if(text.isNullOrEmpty())Hub.toast("В буфере нет текста")else Hub.sendClipboardManually(text)}
            else->Modules.open(act,id)
        }
        DashboardPrefs.recent(act,id)
    }
}

object DashboardPrefs {
    private fun store(ctx:Context)=ctx.getSharedPreferences("dashboard-v2",Context.MODE_PRIVATE)
    private fun read(ctx:Context,key:String,defaults:List<String>):List<String>{
        val raw=store(ctx).getString(key,null)?:return defaults
        return runCatching{val a=JSONArray(raw);(0 until a.length()).map{a.getString(it)}.distinct()}.getOrDefault(defaults)
    }
    fun favorites(ctx:Context)=read(ctx,"favorites",listOf("wake","shutdown","clip.send","clip.get")).filter{id->Destinations.all.any{it.id==id}}
    fun favorites(ctx:Context,ids:List<String>){store(ctx).edit().putString("favorites",JSONArray(ids.distinct().take(12)).toString()).apply()}
    fun recent(ctx:Context,id:String){store(ctx).edit().putString("recent",JSONArray((listOf(id)+recent(ctx)).distinct().take(5)).toString()).apply()}
    fun recent(ctx:Context)=read(ctx,"recent",emptyList())
    fun compact(ctx:Context)=store(ctx).getBoolean("compact",false)
    fun compact(ctx:Context,value:Boolean){store(ctx).edit().putBoolean("compact",value).apply()}
    fun reset(ctx:Context){store(ctx).edit().clear().apply()}
    fun nav(ctx:Context):List<Int>{val ids=read(ctx,"navigation",listOf("0","1","2","3","4")).mapNotNull{it.toIntOrNull()}.filter{it in 0..4};return (ids+(0..4)).distinct()}
    fun nav(ctx:Context,ids:List<Int>){store(ctx).edit().putString("navigation",JSONArray(ids).toString()).apply()}
}

/** Grouped landing pages keep working utilities reachable in one more tap. */
class ControlPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    override fun onShow(){body.removeAllViews();body.addView(pageHeading(act,"Управление","Пульт, звук и изображение"));destinationGrid(act,body,Destinations.available(act).filter{it.group=="control"})}
}
class ModuleHubPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    override fun onShow(){body.removeAllViews();body.addView(pageHeading(act,"Модули","Инструменты компьютера и телефона"))
        body.addView(actionRow(act,"Менеджер модулей","Включение и разрешения"){act.openUtility(ModulesPage(act))},lp(b=16,ctx=act))
        destinationGrid(act,body,Destinations.available(act).filter{it.group=="module"})}
}
class ScenarioHubPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    override fun onShow(){body.removeAllViews();body.addView(pageHeading(act,"Сценарии","Действия одной кнопкой"));destinationGrid(act,body,Destinations.available(act).filter{it.group=="scenario"})}
}

fun destinationGrid(act:MainActivity,body:LinearLayout,items:List<Destinations.Item>){
    val config=act.resources.configuration
    val columns=((config.screenWidthDp-32)/(150f*config.fontScale.coerceAtLeast(1f))).toInt()
        .coerceIn(1,if(config.screenWidthDp>=700)3 else 2)
    items.chunked(columns).forEach{group->val row=hbox(act)
        group.forEachIndexed{index,item->val tile=card(act,14).apply{
            minimumHeight=act.dp(if(DashboardPrefs.compact(act))94 else 116);isClickable=true;isFocusable=true
            contentDescription=item.title+", "+item.detail
            val icon=ImageView(act).apply{setImageResource(item.icon);imageTintList=android.content.res.ColorStateList.valueOf(T.accent)}
            addView(icon,lp(act.dp(24),act.dp(24),b=8,ctx=act));addView(tv(act,item.title,16f,T.text,true))
            if(!DashboardPrefs.compact(act))addView(muted(act,item.detail,12f),lp(t=4,ctx=act))
            setOnClickListener{Destinations.open(act,item.id)}
            setOnLongClickListener{
                val favorites=DashboardPrefs.favorites(act).toMutableList();val selected=item.id in favorites
                AlertDialog.Builder(act).setTitle(item.title).setItems(arrayOf(if(selected)"Убрать из избранного"else"В избранное","Настроить главную")){_,choice->
                    if(choice==1)act.openUtility(DashboardEditorPage(act))else{if(selected)favorites.remove(item.id)else favorites.add(item.id);DashboardPrefs.favorites(act,favorites);Hub.toast("Избранное сохранено")}}
                    .show();true}
        };row.addView(tile,lp(0,weight=1f,r=if(index<group.lastIndex)10 else 0,ctx=act))}
        // An empty WRAP_CONTENT View can consume the remaining ScrollView height.
        if(group.size<columns)row.addView(View(act),lp(0,0,weight=(columns-group.size).toFloat()))
        body.addView(row,lp(b=10,ctx=act))
    }
}

class DashboardEditorPage(act:MainActivity):Page(act){
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    override fun onShow(){render()}
    private fun render(){
        body.removeAllViews();body.addView(pageHeading(act,"Моя главная","Избранное и расположение"))
        body.addView(switchRow(act,"Компактные карточки","Меньше подсказок, больше места",DashboardPrefs.compact(act)){DashboardPrefs.compact(act,it)})
        body.addView(muted(act,"Удерживайте строку и перетащите на другую. Доступны также команды «Выше» и «Ниже»."),lp(t=12,b=12,ctx=act))
        val favorites=DashboardPrefs.favorites(act)
        favorites.forEachIndexed{index,id->val item=Destinations.all.find{it.id==id}?:return@forEachIndexed
            val row=actionRow(act,item.title,"Избранное · ${index+1}"){
                AlertDialog.Builder(act).setTitle(item.title).setItems(arrayOf("Выше","Ниже","Убрать")){_,which->val list=DashboardPrefs.favorites(act).toMutableList()
                    val target=index+if(which==0)-1 else 1
                    if(which==2)list.remove(id)else if(target in list.indices)java.util.Collections.swap(list,index,target)
                    DashboardPrefs.favorites(act,list);render()}.show()}
            row.setOnLongClickListener{row.startDragAndDrop(ClipData.newPlainText("PocketLink favorite",id),View.DragShadowBuilder(row),id,0);true}
            row.setOnDragListener{_,event->when(event.action){DragEvent.ACTION_DRAG_STARTED->event.localState is String
                DragEvent.ACTION_DROP->{val from=event.localState as? String;val list=DashboardPrefs.favorites(act).toMutableList();if(from in list&&from!=id){list.remove(from);list.add(list.indexOf(id).coerceAtLeast(0),from!!);DashboardPrefs.favorites(act,list);render()};true}
                else->true}}
            body.addView(row,lp(b=8,ctx=act))
        }
        body.addView(btn(act,"Добавить действие",1){val choices=Destinations.available(act).filter{it.id !in favorites};AlertDialog.Builder(act).setTitle("В избранное").setItems(choices.map{it.title}.toTypedArray()){_,index->DashboardPrefs.favorites(act,favorites+choices[index].id);render()}.show()},lp(t=8,ctx=act))
        body.addView(actionRow(act,"Порядок разделов","Удержание здесь не требуется"){val names=listOf("Главная","Управление","Файлы","Сценарии","Модули");val order=DashboardPrefs.nav(act)
            AlertDialog.Builder(act).setTitle("Переместить раздел в начало").setItems(order.map{names[it]}.toTypedArray()){_,i->val selected=order[i];DashboardPrefs.nav(act,listOf(selected)+order.filter{it!=selected});act.recreate()}.show()},lp(t=16,ctx=act))
        body.addView(btn(act,"Стандартное расположение",3){AlertDialog.Builder(act).setTitle("Сбросить главную?").setMessage("Сопряжения, модули и макросы сохранятся.").setNegativeButton("Отмена",null).setPositiveButton("Сбросить"){_,_->DashboardPrefs.reset(act);act.recreate()}.show()},lp(t=16,ctx=act))
    }
}
