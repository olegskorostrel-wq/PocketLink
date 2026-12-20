package com.pocketlink.app

import android.app.AlertDialog
import android.content.*
import android.view.View
import android.widget.*
import org.json.*
import java.util.UUID

/** Native Russian editor. It only creates bounded declarative data, never executable text. */
class ScenarioPage(act:MainActivity):Page(act) {
    private val body=vbox(act,16)
    override val root:View=ScrollView(act).apply{addView(body)}
    private var draft:JSONObject?=null
    private val scratch get()=act.getSharedPreferences("scenario-draft",Context.MODE_PRIVATE)
    override fun onShow(){Automation.init(act);render()}
    override fun onHub(ev:String,data:Any?){if(ev in listOf("scenarios","state","config")&&draft==null)act.runOnUiThread{render()}}
    private fun fresh(name:String="Новый сценарий")=JSONObject().put("id",UUID.randomUUID().toString()).put("name",name).put("enabled",false)
        .put("when",JSONArray().put(JSONObject().put("type","manual"))).put("then",JSONArray()).put("else",JSONArray()).put("cooldown",60)
    private fun change(){draft?.let{scratch.edit().putString("draft",it.toString()).apply()};render()}
    private fun choose(title:String,choices:List<String>,done:(Int)->Unit){if(choices.isEmpty()){Hub.toast("Нет доступных вариантов");return};AlertDialog.Builder(act).setTitle(title).setItems(choices.toTypedArray()){_,i->done(i)}.show()}
    private fun form(title:String,fields:List<Pair<String,String>>,done:(List<String>)->Unit){
        val box=vbox(act,18);val inputs=fields.map{(hint,value)->input(act,hint).apply{setText(value);box.addView(muted(act,hint),lp(t=8,ctx=act));box.addView(this)}}
        val dialog=AlertDialog.Builder(act).setTitle(title).setView(ScrollView(act).apply{addView(box)}).setNegativeButton("Отмена",null).setPositiveButton("Готово",null).create()
        dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{try{done(inputs.map{it.text.toString().trim()});dialog.dismiss()}catch(e:Exception){inputs.lastOrNull()?.error=e.message?:"Проверьте значения"}}};dialog.show()
    }
    private fun summary(node:JSONObject?):String {
        if(node==null)return "Без дополнительных условий"
        return when(node.optString("op")){
            "all","any"->ScenarioRules.objects(node.optJSONArray("items")?:JSONArray()).joinToString(if(node.optString("op")=="all")" И "else" ИЛИ ","(",")"){summary(it)}
            "not"->"НЕ "+summary(node.optJSONObject("item"))
            else->(ScenarioRules.fields[node.optString("key")]?:node.optString("key"))+" "+ScenarioRules.operators[node.optString("op")]+" «"+node.optString("value")+"»"
        }
    }
    private fun triggerName(a:JSONObject):String{
        val state=a.optString("state")
        if(a.optString("type")=="wifi")return when(state){
            "connected"->if(a.has("ssid"))"Подключение к Wi-Fi «${a.optString("ssid")}»" else "Подключение к любой сети Wi-Fi"
            "disconnected"->"Отключение Wi-Fi"
            else->"Изменение Wi-Fi"
        }
        val stateName=when(state){
            "connected"->"Подключено"
            "disconnected"->"Отключено"
            "ring"->"Входящий"
            "active"->"Разговор начат"
            "ended"->"Завершён"
            else->state
        }
        val values=listOf(ScenarioRules.eventNames[a.optString("type")].orEmpty(),a.optString("pkg"),
            a.optString("title"),a.optString("text"),stateName,a.optString("at"),a.optString("days"),a.optString("process"))
        return values.filter{it.isNotBlank()}.joinToString(" · ")
    }
    private fun actionName(a:JSONObject):String=when(a.optString("type")){
        "pc.profile"->"Профиль ПК: "+(ScenarioRules.objects(Hub.pcProfiles.optJSONArray("items")?:JSONArray()).find{it.optString("id")==a.optString("id")}?.optString("name")?:a.optString("id"))
        "pc.audio"->if(a.optString("operation")=="restore")"Восстановить громкость · ${a.optString("slot")}"else"Приглушить до ${a.optInt("percent")}% · ${a.optString("slot")}"
        "pc.action"->"ПК: "+(ScenarioRules.objects(Hub.commands).find{it.optString("id")==a.optString("id")}?.optString("name")?:"действие ${a.optString("id")}")
        "delay"->"Пауза ${a.optLong("ms")/1000.0} с";"variable"->"Переменная ${a.optString("key")} = ${a.optString("value")}"
        "notify"->"Уведомление: ${a.optString("text")}";"wake"->"Пробудить · "+(Prefs.pcById(a.optString("pc"))?.displayLabel()?:"выберите компьютер заново")
        "module"->"${if(a.optBoolean("enabled"))"Включить"else"Выключить"} модуль "+Modules.all.find{it.id==a.optString("id")}?.name
        "scenario"->"Сценарий: "+(Automation.rules().find{it.optString("id")==a.optString("id")}?.optString("name")?:"удалён")
        else->"Неизвестный шаг"
    }
    private fun render(){
        body.removeAllViews();val d=draft
        if(d!=null){editor(d);return}
        body.addView(pageHeading(act,"Автоматизации","Когда → Если → Тогда → Иначе"))
        body.addView(muted(act,"Условия обрабатываются на телефоне. Действия ПК требуют отдельного разрешения в Windows. Уведомления могут быть поддельными: не используйте их для опасных действий."),lp(b=12,ctx=act))
        body.addView(btn(act,"Создать сценарий",1){draft=fresh();change()})
        body.addView(actionRow(act,"Перенос между телефоном и ПК","Предварительный просмотр и выключенные копии"){act.openUtility(ScenarioTransferPage(act))},lp(t=8,ctx=act))
        if(scratch.contains("draft"))body.addView(actionRow(act,"Продолжить черновик","Несохранённые изменения"){draft=runCatching{JSONObject(scratch.getString("draft","{}"))}.getOrNull();render()},lp(t=8,ctx=act))
        body.addView(actionRow(act,"Готовые шаблоны","Уведомление, подключение и расписание"){templates()},lp(t=8,ctx=act))
        body.addView(actionRow(act,"Импорт и экспорт","JSON-файл; импортированные сценарии выключены"){choose("Сценарии",listOf("Импортировать файл","Экспортировать все")){if(it==0)act.importScenarios()else act.exportScenarios()}},lp(t=8,ctx=act))
        body.addView(actionRow(act,"Разрешения Android","Уведомления, звонки, Wi-Fi и фоновая работа"){act.showSettings()},lp(t=8,b=12,ctx=act))
        if(ScenarioSchedule.hasSchedules(act)){
            val exact=ScenarioSchedule.exactAllowed(act)
            body.addView(actionRow(act,"Расписание в фоне",if(exact)"Точные будильники разрешены · Android может ограничивать частые события"else"Без разрешения Android может задерживать события; опоздание более 5 минут пропускается"){
                AlertDialog.Builder(act).setTitle("Расписание Android").setMessage("События запланированы системным будильником вместо постоянного опроса. Для точного времени разрешите «Будильники и напоминания». Это отдельное добровольное разрешение только для сценариев. В Doze Android ограничивает частые пробуждения. После принудительной остановки откройте приложение снова. На некоторых телефонах также требуется разрешить автозапуск и фоновую работу.\n\nЕсли телефон выключен или событие задержано больше чем на 5 минут, старое действие не будет выполнено задним числом.")
                    .setNegativeButton("Закрыть",null).apply{if(android.os.Build.VERSION.SDK_INT>=31&&!exact)setPositiveButton("Разрешить точное время"){_,_->runCatching{act.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,android.net.Uri.parse("package:"+act.packageName)))}.onFailure{Hub.toast("Откройте настройки Android → Приложения → Особый доступ → Будильники")}}}.show()
            },lp(b=12,ctx=act))
        }
        val rules=Automation.rules()
        if(Automation.needsBackground()&&act.getSharedPreferences("scenario-alarm-v1",Context.MODE_PRIVATE).contains("restore-error"))
            body.addView(muted(act,"Android запретил восстановление фоновой службы. Откройте настройки батареи/автозапуска PocketLink и разрешите фоновую работу."),lp(b=12,ctx=act))
        if(rules.isEmpty())body.addView(emptyState(act,"Нет автоматизаций","Создайте сценарий или выберите шаблон. События не отслеживаются, пока все сценарии выключены."))
        rules.forEach{rule->val card=card(act,12);card.addView(switchRow(act,rule.optString("name"),ScenarioRules.objects(rule.getJSONArray("when")).joinToString(" / "){triggerName(it)},rule.optBoolean("enabled")){value->
            if(value)AlertDialog.Builder(act).setTitle("Включить сценарий?").setMessage("Телефон будет отслеживать выбранные события. Android покажет уведомление фоновой работы. Разрешённые действия Windows могут выполняться без подтверждения.")
                .setNegativeButton("Отмена"){_,_->render()}.setPositiveButton("Включить"){_,_->rule.put("enabled",true);Automation.save(rules);render()}.show()
            else{rule.put("enabled",false);Automation.save(rules);render()}})
            if(ScenarioRules.wakeSteps(rule).any{Prefs.pcById(it.optString("pc"))==null}){
                card.addView(muted(act,"В действии «Пробудить ПК» выберите компьютер заново. Без него эта ветка не выполнится."))
            }
            if(ScenarioRules.objects(rule.getJSONArray("when")).any{it.has("ssid")} && !ScenarioWifi.allowed(act)){
                card.addView(muted(act,"Для фильтра по имени Wi-Fi нужен доступ к точной геолокации. Откройте событие, чтобы выдать разрешение."))
            }
            val windows=ScenarioRules.objects(rule.getJSONArray("when")).filter{it.optString("type") in ScenarioRules.windowsEvents}
            if(rule.optBoolean("enabled")&&windows.isNotEmpty()){
                val fingerprint=Hub.connectedId
                val warning=when{Hub.state!=Hub.State.ONLINE->"Ожидает подключение к выбранному ПК";windows.none{it.optString("pc")==fingerprint}->"Ожидает другой компьютер";!Hub.supportsWindowsEvents->"Обновите PocketLink на ПК: здесь ещё нет источников событий Windows";!Hub.can("automation")->"На ПК нужно разрешить сценарии этому телефону";windows.any{it.optString("type").startsWith("pc.program.")}&&!Hub.can("processes")->"На ПК нужно разрешить доступ к процессам";else->"Источники Windows включены; короткие процессы могут быть пропущены"}
                card.addView(muted(act,warning,12f),lp(t=8,b=8,ctx=act))
            }
            card.addView(actionRow(act,"Открыть и запустить","Редактирование, проверка и копирование"){choose(rule.optString("name"),listOf("Редактировать","Запустить сейчас","Проверить без действий","Создать копию","Удалить")){choice->when(choice){
                0->{draft=JSONObject(rule.toString());change()};1->confirmRun(rule);2->Automation.manual(rule.getString("id"),true)
                3->{draft=JSONObject(rule.toString()).put("id",UUID.randomUUID().toString()).put("name",(rule.optString("name")+" — копия").take(80)).put("enabled",false);change()}
                4->AlertDialog.Builder(act).setTitle("Удалить сценарий?").setNegativeButton("Отмена",null).setPositiveButton("Удалить"){_,_->Automation.save(rules.filter{it.optString("id")!=rule.optString("id")});render()}.show()
            }}});body.addView(card,lp(t=8,ctx=act))}
        body.addView(actionRow(act,"История выполнения","Результаты и объяснения ошибок"){history()},lp(t=16,ctx=act))
    }
    private fun confirmRun(rule:JSONObject){AlertDialog.Builder(act).setTitle("Выполнить «${rule.optString("name") }»?").setMessage("Действия могут изменить состояние компьютера. Ограничение частоты повторений сохраняется.")
        .setNegativeButton("Отмена",null).setPositiveButton("Запустить"){_,_->Automation.manual(rule.getString("id"),false)}.show()}
    private fun history(){val entries=Automation.history();val message=if(entries.isEmpty())"Запусков пока нет"else entries.take(30).joinToString("\n\n"){java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(it.optLong("time")))+" · "+it.optString("rule")+"\n"+(if(it.optBoolean("ok"))"✓ "else"Ошибка: ")+it.optString("message")}
        AlertDialog.Builder(act).setTitle("История сценариев").setMessage(message).setPositiveButton("Закрыть",null).show()}
    private fun editor(d:JSONObject){
        body.addView(pageHeading(act,d.optString("name"),"Черновик сохраняется на телефоне"))
        body.addView(actionRow(act,"Название и частота","Не чаще раза в ${d.optInt("cooldown",60)} с"){form("Настройки сценария",listOf("Название" to d.optString("name"),"Минимальный интервал, секунд (5–86400)" to d.optInt("cooldown",60).toString())){v->require(v[0].length in 1..80);val seconds=v[1].toInt();require(seconds in 5..86400);d.put("name",v[0]).put("cooldown",seconds);change()}},lp(b=12,ctx=act))
        section(d,"when","Когда","Сработает любое из событий",true)
        body.addView(actionRow(act,"Если",summary(d.optJSONObject("if"))){choose("Условия",listOf("Настроить И / ИЛИ / НЕ","Убрать условия")){if(it==1){d.remove("if");change()}else conditionDialog(d.optJSONObject("if"),0){d.put("if",it);change()}}},lp(t=12,b=12,ctx=act))
        section(d,"then","Тогда","Последовательность при выполнении условий",false)
        section(d,"else","Иначе","Если дополнительные условия не выполнены",false)
        body.addView(btn(act,"Сохранить сценарий",1){try{ScenarioRules.validate(d);val list=Automation.rules().filter{it.optString("id")!=d.optString("id")};Automation.save(list+JSONObject(d.toString()));scratch.edit().remove("draft").apply();draft=null;render()}catch(e:Exception){Hub.toast(e.message?:"Проверьте сценарий")}},lp(t=20,ctx=act))
        body.addView(btn(act,"К списку (сохранить черновик)",3){draft=null;render()},lp(t=8,ctx=act))
    }
    private fun section(d:JSONObject,key:String,title:String,detail:String,trigger:Boolean){
        val box=card(act,12);box.addView(tv(act,title,18f,T.text,true));box.addView(muted(act,detail,12f),lp(t=4,b=8,ctx=act));val array=d.getJSONArray(key)
        ScenarioRules.objects(array).forEachIndexed{i,a->box.addView(actionRow(act,"${i+1}. "+if(trigger)triggerName(a)else actionName(a),"Нажмите для изменения порядка или удаления"){
            choose(title,listOf("Заменить","Выше","Ниже","Удалить")){choice->val list=ScenarioRules.objects(array).toMutableList();when(choice){
                0->{if(trigger)triggerDialog{list[i]=it;d.put(key,JSONArray(list));change()}else actionDialog{list[i]=it;d.put(key,JSONArray(list));change()};return@choose}
                1->if(i>0)java.util.Collections.swap(list,i,i-1);2->if(i<list.lastIndex)java.util.Collections.swap(list,i,i+1);3->list.removeAt(i)};d.put(key,JSONArray(list));change()}
        },lp(b=6,ctx=act))}
        box.addView(btn(act,"Добавить ${if(trigger)"событие"else"действие"}",3){if(array.length()>=(if(trigger)8 else 32)){Hub.toast("Достигнут предел шагов");return@btn};if(trigger)triggerDialog{array.put(it);change()}else actionDialog{array.put(it);change()}});body.addView(box,lp(t=8,ctx=act))
    }
    private fun wifiEvent(node:JSONObject,done:(JSONObject)->Unit){
        choose("Сеть Wi-Fi",listOf("Подключение к выбранной сети","Подключение к любой сети","Отключение Wi-Fi")){choice->
            if(choice!=0){
                done(node.put("state",if(choice==1)"connected" else "disconnected"))
                return@choose
            }
            AlertDialog.Builder(act).setTitle("Какую сеть отслеживать?")
                .setMessage("Для чтения имени сети Android требует точную геолокацию. PocketLink не запрашивает координаты. Если Android скроет имя в фоне, сценарий не запустится. Не используйте имя Wi-Fi как подтверждение личности.")
                .setNegativeButton("Отмена",null)
                .setPositiveButton("Продолжить"){_,_->
                    act.askPerms(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION,android.Manifest.permission.ACCESS_FINE_LOCATION)){
                        if(!ScenarioWifi.allowed(act)){
                            Hub.toast("Нужен доступ к точной геолокации. Событие не добавлено")
                            return@askPerms
                        }
                        val field=input(act,"Имя сети Wi-Fi").apply{setText(ScenarioWifi.currentName(act).orEmpty())}
                        val box=vbox(act,18)
                        box.addView(muted(act,"Укажите точное имя сети с учётом регистра и пробелов."))
                        box.addView(field)
                        val dialog=AlertDialog.Builder(act).setTitle("Домашняя сеть Wi-Fi").setView(box)
                            .setNegativeButton("Отмена",null).setPositiveButton("Готово",null).create()
                        dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                            val name=field.text.toString()
                            if(!ScenarioRules.validSsid(name))field.error="Введите имя сети длиной до 32 байт"
                            else { done(node.put("state","connected").put("ssid",name));dialog.dismiss() }
                        }}
                        dialog.show()
                    }
                }.show()
        }
    }
    private fun triggerDialog(done:(JSONObject)->Unit){val types=ScenarioRules.eventNames.keys.toList();choose("Когда",types.map{ScenarioRules.eventNames.getValue(it)}){index->val type=types[index];val node=JSONObject().put("type",type)
        when(type){
            "notification"->form("Новое уведомление",listOf("Пакет приложения (пусто — любое)" to "","Заголовок / отправитель содержит" to "","Текст содержит" to "")){v->node.put("pkg",v[0]).put("title",v[1]).put("text",v[2]);done(node)}
            "time"->form("Расписание",listOf("Время, ЧЧ:ММ" to "23:00","Дни: 1=пн…7=вс, через запятую" to "1,2,3,4,5,6,7")){v->require(v[0].matches(Regex("([01][0-9]|2[0-3]):[0-5][0-9]")));require(v[1].matches(Regex("[1-7](,[1-7])*")));done(node.put("at",v[0]).put("days",v[1]))}
            "wifi"->wifiEvent(node,done)
            "charging"->choose("Состояние",listOf("Подключено","Отключено")){done(node.put("state",if(it==0)"connected"else"disconnected"))}
            "call"->choose("Состояние звонка",listOf("Входящий","Разговор начат","Завершён")){done(node.put("state",listOf("ring","active","ended")[it]))}
            in ScenarioRules.windowsEvents->{
                val pcs=Prefs.pcs().filter{it.fingerprint.length==64}
                choose("Компьютер события",pcs.map{it.displayLabel()}){index->node.put("pc",pcs[index].fingerprint)
                    when(type){
                        "pc.program.started","pc.program.stopped"->form("Программа Windows",listOf("Имя EXE без пути" to "")){v->
                            require(v[0].matches(Regex("[\\p{L}\\p{N}_. -]{1,80}"))){"Нужно имя EXE без пути и аргументов"};done(node.put("process",v[0].lowercase().removeSuffix(".exe")))}
                        "pc.network"->choose("Состояние сети ПК",listOf("Любое изменение","Подключена","Отключена")){if(it>0)node.put("state",if(it==1)"connected"else"disconnected");done(node)}
                        else->AlertDialog.Builder(act).setTitle("Загрузка Windows").setMessage("Телефон должен подключиться к PocketLink вскоре после загрузки Windows. Это событие не повторяется при обычном перезапуске приложения. Проверка после сна и быстрого запуска зависит от режима загрузки Windows.").setPositiveButton("Добавить"){_,_->done(node)}.setNegativeButton("Отмена",null).show()
                    }
                }
            }
            else->done(node)
        }
    }}
    private fun conditionDialog(old:JSONObject?,depth:Int,done:(JSONObject)->Unit){
        if(depth>=5){Hub.toast("До пяти уровней условий");return}
        choose("Если",listOf("Сравнить значение","Все условия (И)","Любое условие (ИЛИ)","Отрицание (НЕ)")){kind->
            if(kind==0){val keys=ScenarioRules.fields.keys.toList()+"var.";choose("Значение",ScenarioRules.fields.values.toList()+"Переменная"){f->val key=keys[f];val ops=ScenarioRules.operators.keys.toList();choose("Сравнение",ops.map{ScenarioRules.operators.getValue(it)}){op->
                val fields=if(key=="var.")listOf("Имя переменной (латиница)" to "","Значение" to "")else listOf("Значение (логическое: true / false)" to (old?.optString("value")?:""))
                form("Условие",fields){v->val actual=if(key=="var."){require(v[0].matches(Regex("[a-zA-Z0-9_]{1,32}")));key+v[0]}else key;require(v.last().length<=256);done(JSONObject().put("op",ops[op]).put("key",actual).put("value",v.last()))}
            }}}
            else if(kind==3)conditionDialog(old?.optJSONObject("item"),depth+1){done(JSONObject().put("op","not").put("item",it))}
            else {val items=if(old?.optString("op") in listOf("all","any"))ScenarioRules.objects(old!!.getJSONArray("items")).toMutableList()else mutableListOf();groupDialog(if(kind==1)"all"else"any",items,depth,done)}
        }
    }
    private fun groupDialog(op:String,items:MutableList<JSONObject>,depth:Int,done:(JSONObject)->Unit){
        choose(if(op=="all")"Все условия (И)"else"Любое условие (ИЛИ)",items.map{summary(it)}+listOf("Добавить условие","Готово")){i->
            when {i<items.size->choose("Условие",listOf("Изменить","Удалить")){choice->if(choice==1){items.removeAt(i);groupDialog(op,items,depth,done)}else conditionDialog(items[i],depth+1){items[i]=it;groupDialog(op,items,depth,done)}}
                i==items.size->{if(items.size>=12){Hub.toast("До 12 условий");return@choose};conditionDialog(null,depth+1){items+=it;groupDialog(op,items,depth,done)}}
                else->{if(items.isEmpty()){Hub.toast("Добавьте хотя бы одно условие");return@choose};done(JSONObject().put("op",op).put("items",JSONArray(items)))} }
        }
    }
    private fun actionDialog(done:(JSONObject)->Unit){
        choose("Тогда / Иначе",listOf("Разрешённое действие Windows","Пауза","Переменная","Уведомление на телефоне","Пробудить ПК","Включить / выключить модуль","Другой сценарий","Приглушить / восстановить звук ПК","Применить профиль ПК")){kind->when(kind){
            0->{val commands=ScenarioRules.objects(Hub.commands).filter{it.optBoolean("automationAllowed")&&!it.optBoolean("confirm")&&(!Automation.commandNeedsApps(it)||Modules.available(act,"apps"))};if(commands.isEmpty())AlertDialog.Builder(act).setTitle("Нет разрешённых действий").setMessage("Подключите ПК. В Windows создайте команду и разрешите её сценариям; также включите разрешение сценариев для этого телефона. Скрипты задаются только на ПК, не в уведомлениях.").setPositiveButton("Понятно",null).show()
                else choose("Действие Windows",commands.map{it.optString("name")}){done(JSONObject().put("type","pc.action").put("id",commands[it].getString("id")).put("pc",Hub.connectedId?:"").put("requiresApps", Automation.commandNeedsApps(commands[it])))}}
            1->form("Пауза",listOf("Миллисекунды (100–60000)" to "1000")){v->val n=v[0].toLong();require(n in 100..60000);done(JSONObject().put("type","delay").put("ms",n))}
            2->form("Переменная",listOf("Имя (латиница, цифры, _)" to "","Значение" to "")){v->require(v[0].matches(Regex("[a-zA-Z0-9_]{1,32}")));require(v[1].length<=256);done(JSONObject().put("type","variable").put("key",v[0]).put("value",v[1]))}
            3->form("Уведомление",listOf("Текст уведомления" to "")){v->require(v[0].length in 1..500){"Введите текст уведомления"};done(JSONObject().put("type","notify").put("text",v[0]))}
            4->{
                val pcs=Prefs.pcs().filter{it.fingerprint.matches(Regex("[a-f0-9]{64}"))}
                if(pcs.isEmpty()) Hub.toast("Сначала подключите компьютер в разделе «Устройства»")
                else choose("Какой компьютер пробудить?",pcs.map{it.displayLabel()}){index->
                    done(JSONObject().put("type","wake").put("pc",pcs[index].fingerprint))
                }
            }
            5->{val modules=Modules.all.filter{!it.core};choose("Модуль",modules.map{it.name}){m->choose("Состояние",listOf("Включить","Выключить")){done(JSONObject().put("type","module").put("id",modules[m].id).put("enabled",it==0))}}}
            6->{val rules=Automation.rules().filter{it.optString("id")!=draft?.optString("id")};choose("Другой сценарий",rules.map{it.optString("name")}){done(JSONObject().put("type","scenario").put("id",rules[it].getString("id")))}}
            7->audioAction(done)
            8->{val profiles=ScenarioRules.objects(Hub.pcProfiles.optJSONArray("items")?:JSONArray()).filter{it.optBoolean("automationAllowed")}
                if(Hub.state!=Hub.State.ONLINE||!Hub.supportsProfiles||!Modules.enabled(act,"profiles")||!Hub.remoteModuleEnabled("profiles")||profiles.isEmpty())AlertDialog.Builder(act).setTitle("Нет разрешённых профилей").setMessage("Включите модуль «Профили ПК» на обоих устройствах. Создайте профиль в Windows и отдельно разрешите его автоматический запуск.").setPositiveButton("Понятно",null).show()
                else choose("Профиль ПК",profiles.map{it.optString("name")}){i->done(JSONObject().put("type","pc.profile").put("id",profiles[i].getString("id")).put("pc",Hub.connectedId?:"").put("requiresApps",profiles[i].optBoolean("requiresApps")))}
            }
        }}
    }
    private fun audioAction(done:(JSONObject)->Unit){
        if(Hub.state!=Hub.State.ONLINE||!Hub.supportsAutomationAudio||!listOf("automation","automationAudio","audio","commands").all{Hub.can(it)}){
            AlertDialog.Builder(act).setTitle("Разрешите сценарии громкости на ПК").setMessage("Подключите актуальную версию Windows PocketLink. В её настройках и разрешениях этого телефона включите «Сценарии телефона», «Громкость по сценариям», «Звук ПК» и «Команды». Старые версии Windows не поддерживают это действие.").setPositiveButton("Понятно",null).show();return
        }
        val pc=Hub.connectedId?:return
        choose("Звук ПК",listOf("Приглушить и сохранить прежнюю громкость","Восстановить сохранённую громкость")){operation->
            val fields=if(operation==0)listOf("Предел громкости, % (0–100)" to "20","Имя сохранения (латиница, цифры, _ или -)" to "phone_call")else listOf("Имя сохранения (как при приглушении)" to "phone_call")
            form(if(operation==0)"Приглушение"else"Восстановление",fields){values->val slot=values.last();require(slot.matches(Regex("[a-zA-Z0-9_-]{1,40}"))){"Неверное имя сохранения"}
                val action=JSONObject().put("type","pc.audio").put("pc",pc).put("operation",if(operation==0)"duck"else"restore").put("slot",slot)
                if(operation==0){val percent=values[0].toInt();require(percent in 0..100);action.put("percent",percent)};done(action)
            }
        }
    }
    private fun telegramTemplate() {
        form("Уведомление Telegram", listOf(
            "Заголовок или отправитель содержит" to "",
            "Текст уведомления содержит" to ""
        )) { (sender, text) ->
            require(sender.isNotBlank() || text.isNotBlank()) { "Заполните хотя бы одно поле" }
            require(sender.length <= 256 && text.length <= 512) { "Сократите введённый текст" }
            val trigger = JSONObject()
                .put("type", "notification")
                .put("pkg", "org.telegram.messenger")
                .put("title", sender)
                .put("text", text)
            draft = fresh("Уведомление Telegram").put("when", JSONArray().put(trigger))
            change()
        }
    }

    private fun templates(){choose("Шаблоны (выключены до настройки)",listOf("Уведомление Telegram","Подключение к ПК","Ночной режим в 23:00","Звонок: приглушить и восстановить звук ПК")){i->
        if(i==0){
            telegramTemplate()
            return@choose
        }
        if(i==3){
            if(Hub.state!=Hub.State.ONLINE||!Hub.supportsAutomationAudio){Hub.toast("Подключите актуальную версию PocketLink на ПК");return@choose}
            val pc=Hub.connectedId?:return@choose
            val first=fresh("Звонок · приглушить ПК").put("cooldown",5).put("when",JSONArray().put(JSONObject().put("type","call").put("state","ring")).put(JSONObject().put("type","call").put("state","active")))
                .put("then",JSONArray().put(JSONObject().put("type","pc.audio").put("pc",pc).put("operation","duck").put("slot","phone_call").put("percent",20)))
            val second=fresh("Звонок завершён · восстановить звук").put("cooldown",5).put("when",JSONArray().put(JSONObject().put("type","call").put("state","ended")))
                .put("then",JSONArray().put(JSONObject().put("type","pc.audio").put("pc",pc).put("operation","restore").put("slot","phone_call")))
            runCatching{Automation.save(Automation.rules()+listOf(first,second))}.onSuccess{AlertDialog.Builder(act).setTitle("Добавлены два выключенных сценария").setMessage("Включите модуль «SMS и звонки» и выдайте доступ к состоянию телефона. В Windows отдельно разрешите сценарии громкости этому телефону. Имя сохранения phone_call связывает приглушение и восстановление. При разрыве связи Windows безопасно снимает приглушение; ручные изменения громкости имеют приоритет.").setPositiveButton("Понятно",null).show();render()}.onFailure{Hub.toast(it.message?:"Не удалось добавить шаблон")}
            return@choose
        }
        val d=fresh(if(i==1)"ПК подключён" else "Ночной режим")
        val trigger=if(i==1)JSONObject().put("type","pc.connected")
            else JSONObject().put("type","time").put("at","23:00").put("days","1,2,3,4,5,6,7")
        draft=d.put("when",JSONArray().put(trigger))
        change()
    }}
}
