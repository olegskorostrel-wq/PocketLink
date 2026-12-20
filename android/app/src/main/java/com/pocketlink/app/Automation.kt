package com.pocketlink.app

import android.content.*
import android.os.*
import android.service.notification.StatusBarNotification
import android.app.Notification
import org.json.*
import java.util.UUID
import java.util.Calendar
import java.util.concurrent.*

/** Local event processing. Only IDs explicitly approved on Windows cross the control connection. */
internal object Automation {
    private lateinit var context: android.app.Application
    private val handler=Handler(Looper.getMainLooper())
    private val executor=ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,ArrayBlockingQueue(32))
    private val replies=ConcurrentHashMap<String,CompletableFuture<JSONObject>>()
    private var receiver:BroadcastReceiver?=null
    @Volatile private var generation=0
    private var oldOnline=false
    private var oldBattery=-1
    private var oldCharging:Boolean?=null
    private var windowsSubscription:String?=null
    private val observer=object:Hub.Observer{override fun onHub(ev:String,data:Any?){
        if(ev=="state"||ev=="config"){
            val connected=Hub.state==Hub.State.ONLINE
            if(!connected)windowsSubscription=null
            if((!connected||ev=="config")&&connected!=oldOnline){oldOnline=connected;event(JSONObject().put("type",if(connected)"pc.connected"else"pc.disconnected"))}
            if(ev=="config")subscribeWindows()
        }
        if(ev=="json"&&data is JSONObject&&data.optString("t")=="automation.event")windowsEvent(data)
        if(ev=="json"&&data is JSONObject&&data.optString("t")=="automation.source.status")log("События Windows",data.optString("message").take(200),false)
        if(ev=="json"&&data is JSONObject&&data.optString("t")=="automation.result")replies[data.optString("requestId")]?.complete(data)
        if(ev=="json"&&data is JSONObject&&data.optString("t")=="module.disabled")pauseForWindowsModule(data.optString("id"))
    }}
    fun init(ctx:Context){synchronized(this){if(::context.isInitialized)return;context=ctx.applicationContext as android.app.Application
        val prefs=store()
        if(!prefs.getBoolean("wake-target-v1",false)){
            val before=prefs.getString("rules","[]")?:"[]"
            val list=rules()
            val edit=prefs.edit()
            if(list.any{ScenarioRules.wakeSteps(it).isNotEmpty()} &&
                ScenarioRules.bindLegacyWake(list,Prefs.pcs(),Prefs.lastPc()?.fingerprint)){
                val after=JSONArray(list).toString()
                if(after.length<=256000 && JSONArray(before).length()==list.size)edit.putString("rules",after)
            }
            edit.putBoolean("wake-target-v1",true).apply()
        }
        Hub.observe(observer);refresh()}}
    private fun subscribeWindows(){
        if(Hub.state!=Hub.State.ONLINE)return
        if(!Hub.can("automation")||!Hub.supportsWindowsEvents){windowsSubscription=null;return}
        val pc=Hub.connectedId?:return
        val events=if(active()&&Hub.can("automation"))rules().filter{it.optBoolean("enabled")}.flatMap{ScenarioRules.objects(it.getJSONArray("when"))}
            .filter{it.optString("type") in ScenarioRules.windowsEvents&&it.optString("pc")==pc&&(!it.optString("type").startsWith("pc.program.")||Modules.available(context,"apps")&&Hub.can("processes"))}
            .map{JSONObject().put("type",it.getString("type")).put("process",it.optString("process"))}.distinctBy{it.toString()}.take(320)else emptyList()
        val payload=JSONArray(events);val signature=pc+payload.toString()
        if(events.isEmpty()&&windowsSubscription==null||signature==windowsSubscription)return
        windowsSubscription=if(events.isEmpty())null else signature
        Hub.send("automation.subscribe","events" to payload)
    }
    private fun windowsEvent(message:JSONObject){
        if(!active()||!Hub.can("automation"))return
        val now=System.currentTimeMillis();val stamp=message.optLong("timestamp");if(stamp<now-30000||stamp>now+30000){log("События Windows","Событие устарело или часы устройств расходятся. Проверьте автоматическую настройку времени.",false);return}
        val id=message.optString("eventId");if(!id.matches(Regex("[a-fA-F0-9-]{36}")))return
        val data=message.optJSONObject("event")?:return;if(data.optString("type") !in ScenarioRules.windowsEvents)return
        val pc=Hub.connectedId?:return
        synchronized(this){val seen=runCatching{JSONObject(store().getString("windows-receipts","{}") ?: "{}")}.getOrDefault(JSONObject())
            seen.keys().asSequence().toList().filter{seen.optLong(it)<now-90000}.forEach{seen.remove(it)}
            if(seen.has(id)||seen.length()>=1024)return
            seen.put(id,now);if(!store().edit().putString("windows-receipts",seen.toString()).commit())return}
        event(JSONObject(data.toString()).put("pc",pc))
    }
    private fun store()=context.getSharedPreferences("scenarios-v1",Context.MODE_PRIVATE)
    fun rules():List<JSONObject>{val a=runCatching{JSONArray(store().getString("rules","[]"))}.getOrDefault(JSONArray());return ScenarioRules.objects(a)}
    @Synchronized fun save(rules:List<JSONObject>){require(rules.size<=40);rules.forEach(ScenarioRules::validate);val text=JSONArray(rules).toString();require(text.length<=256000);store().edit().putString("rules",text).apply();refresh();Hub.emit("scenarios")}
    fun history():List<JSONObject> = ScenarioRules.objects(runCatching{JSONArray(store().getString("history","[]"))}.getOrDefault(JSONArray()))
    @Synchronized private fun log(rule:String,message:String,ok:Boolean){
        val item=JSONObject().put("rule",rule.take(80)).put("message",message.take(500)).put("ok",ok).put("time",System.currentTimeMillis())
        store().edit().putString("history",JSONArray((listOf(item)+history()).take(100)).toString()).apply();Hub.emit("scenarios")
    }
    fun active()=::context.isInitialized&&Modules.enabled(context,"automation")&&rules().any{it.optBoolean("enabled")}
    fun commandNeedsApps(command:JSONObject) = command.optString("type") in listOf("file","shell","sequence")
    private fun needsApps(action:JSONObject):Boolean {
        if (action.optString("type") == "pc.action" && action.optString("pc") == Hub.connectedId) {
            ScenarioRules.objects(Hub.commands).find { it.optString("id") == action.optString("id") }
                ?.let { return commandNeedsApps(it) }
        }
        return action.optBoolean("requiresApps")
    }

    fun dependencies(rule:JSONObject):Set<String> = buildSet {
        for (trigger in ScenarioRules.objects(rule.optJSONArray("when") ?: JSONArray())) {
            val type=trigger.optString("type")
            if (type=="call") add("communications")
            if (type.startsWith("pc.program.")) add("apps")
        }
        for (branch in listOf("then","else")) for (a in ScenarioRules.objects(rule.optJSONArray(branch) ?: JSONArray())) {
            when(a.optString("type")) {
                "module" -> add(a.optString("id"))
                "pc.profile" -> { add("profiles"); if(needsApps(a)) add("apps") }
                "pc.action" -> if(needsApps(a)) add("apps")
            }
        }
    }
    fun dependentNames(id:String)=if(!::context.isInitialized)emptyList()else rules().filter{it.optBoolean("enabled")&&id in dependencies(it)}.map{it.optString("name")}
    private fun pauseForWindowsModule(module:String){
        if(module !in listOf("automation","apps","profiles")||!::context.isInitialized)return
        val pc=Hub.connectedId?:return;val rules=rules();var changed=false
        rules.filter{it.optBoolean("enabled")}.forEach{rule->
            val uses=listOf("then","else").flatMap{ScenarioRules.objects(rule.optJSONArray(it)?:JSONArray())}.any{a->
                a.optString("pc")==pc && when (a.optString("type")) {
                    "pc.profile" -> module=="automation" || module=="profiles" || module=="apps" && needsApps(a)
                    "pc.action" -> module=="automation" || module=="apps" && needsApps(a)
                    "pc.audio" -> module=="automation"
                    else -> false
                }
            }
            val source=ScenarioRules.objects(rule.getJSONArray("when")).any{it.optString("pc")==pc&&it.optString("type") in ScenarioRules.windowsEvents&&(module=="automation"||module=="apps"&&it.optString("type").startsWith("pc.program."))}
            if(uses||source){rule.put("enabled",false).put("pausedBy","windows.$module");log(rule.optString("name"),"Приостановлен: модуль $module выключен на ПК",false);changed=true}
        };if(changed)save(rules)
    }
    fun pauseDependingOn(id:String){if(!::context.isInitialized)return;val rules=rules();var changed=false
        rules.filter{it.optBoolean("enabled")&&id in dependencies(it)}.forEach{it.put("enabled",false).put("pausedBy",id);log(it.optString("name"),"Приостановлен: выключен модуль $id",false);changed=true}
        if(changed)save(rules)
    }
    fun needsNotifications()=active()&&rules().any{it.optBoolean("enabled")&&ScenarioRules.objects(it.getJSONArray("when")).any{t->t.optString("type")=="notification"}}
    fun needsBackground()=active()&&rules().filter{it.optBoolean("enabled")}.any{ScenarioRules.objects(it.getJSONArray("when")).any{t->t.optString("type")!="manual"}}
    fun scheduleError(error:Throwable){log("Расписание","Не удалось настроить будильник Android: "+error.javaClass.simpleName,false)}
    fun scheduled(at:Long){
        if(!active())return
        if(System.currentTimeMillis()-at !in 0..300000){log("Расписание","Событие задержано более чем на 5 минут и пропущено. Проверьте точные будильники и ограничения батареи Android.",false);return}
        val now=Calendar.getInstance().apply{timeInMillis=at}
        event(JSONObject().put("type","time").put("at",String.format(java.util.Locale.ROOT,"%02d:%02d",now.get(Calendar.HOUR_OF_DAY),now.get(Calendar.MINUTE)))
            .put("day",(now.get(Calendar.DAY_OF_WEEK)+5)%7+1).put("_scheduled",at))
    }
    fun refresh(){handler.post{
        generation++
        receiver?.let{runCatching{context.unregisterReceiver(it)}};receiver=null
        replies.values.forEach{it.completeExceptionally(IllegalStateException("Сценарии остановлены"))};replies.clear();executor.queue.clear()
        subscribeWindows()
        runCatching{ScenarioSchedule.reconcile(context)}.onFailure{scheduleError(it)}
        if(!active()){context.stopService(Intent(context,AutomationService::class.java));PlNotificationListener.refresh(context);return@post}
        val triggers=rules().filter{it.optBoolean("enabled")}.flatMap{ScenarioRules.objects(it.getJSONArray("when"))}
        val requiresSsid=triggers.any{it.optString("type")=="wifi"&&it.has("ssid")}
        val types=triggers.map{it.optString("type")}.toSet()-"manual"
        var previousWifiState:String?=null
        if(types.isEmpty()){context.stopService(Intent(context,AutomationService::class.java));PlNotificationListener.refresh(context);return@post}
        val r=object:BroadcastReceiver(){override fun onReceive(c:Context,i:Intent){
            when(i.action){
                Intent.ACTION_BATTERY_CHANGED->{val level=i.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);val charging=i.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)>0
                    val had=oldBattery>=0;val changed=oldBattery!=level;val powerChanged=oldCharging!=charging;oldBattery=level;oldCharging=charging
                    if(had&&changed)event(JSONObject().put("type","battery").put("battery",level))
                    if(had&&powerChanged)event(JSONObject().put("type","charging").put("state",if(charging)"connected"else"disconnected"))}
                "android.net.wifi.STATE_CHANGE"->{
                    @Suppress("DEPRECATION")
                    val info=i.getParcelableExtra<android.net.NetworkInfo>("networkInfo")?:return
                    @Suppress("DEPRECATION")
                    val state=when(info.state){
                        android.net.NetworkInfo.State.CONNECTED->"connected"
                        android.net.NetworkInfo.State.DISCONNECTED->"disconnected"
                        else->return
                    }
                    val name=if(requiresSsid && state=="connected")ScenarioWifi.currentName(c) else null
                    val signature=state+":"+name.orEmpty()
                    if(signature==previousWifiState)return
                    previousWifiState=signature
                    event(JSONObject().put("type","wifi").put("state",state).put("wifi",state=="connected").put("ssid",name))
                }
                "android.intent.action.PHONE_STATE"->{val state=i.getStringExtra("state").orEmpty();event(JSONObject().put("type","call").put("state",when(state){"RINGING"->"ring";"OFFHOOK"->"active";else->"ended"}))}
            }
        }}
        val filter=IntentFilter().apply{if(types.any{it in listOf("battery","charging")})addAction(Intent.ACTION_BATTERY_CHANGED);if("wifi" in types)addAction("android.net.wifi.STATE_CHANGE");if("call" in types&&Features.hasCalls())addAction("android.intent.action.PHONE_STATE")}
        // These broadcasts are system-protected. Notification/app content is treated as untrusted below.
        if(filter.countActions()>0){receiver=r;if(Build.VERSION.SDK_INT>=33)context.registerReceiver(r,filter,Context.RECEIVER_EXPORTED)else context.registerReceiver(r,filter)}
        PlNotificationListener.refresh(context)
        runCatching{context.startForegroundService(Intent(context,AutomationService::class.java))}.onFailure{log("Сценарии","Откройте PocketLink, чтобы разрешить фоновую работу Android",false)}
    }}
    fun notification(ctx:Context,sbn:StatusBarNotification){
        init(ctx);if(!active()||sbn.packageName==ctx.packageName)return
        if(sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY!=0||sbn.notification.flags and Notification.FLAG_ONGOING_EVENT!=0)return
        val now=System.currentTimeMillis();if(now-sbn.postTime !in 0..60000)return
        val id=sbn.packageName+":"+sbn.key+":"+sbn.postTime
        val receipt=java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString(""){"%02x".format(it)}
        synchronized(this){val seen=runCatching{JSONObject(store().getString("notification-receipts","{}") ?: "{}")}.getOrDefault(JSONObject())
            seen.keys().asSequence().toList().filter{seen.optLong(it)<now-90000}.forEach{seen.remove(it)}
            if(seen.has(receipt)||seen.length()>=1024)return
            seen.put(receipt,now);store().edit().putString("notification-receipts",seen.toString()).apply()}
        val extras=sbn.notification.extras
        event(JSONObject().put("type","notification").put("pkg",sbn.packageName).put("title",extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().take(256))
            .put("text",(extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?:extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty().take(2000)))
    }
    fun event(event:JSONObject){if(!active())return;val epoch=generation;if(!event.has("_created"))event.put("_created",System.currentTimeMillis());try{executor.execute{
        val data=eventContext(event)
        for(rule in rules().filter{it.optBoolean("enabled")}){
            if(System.currentTimeMillis()-event.optLong("_created")>60000){log("Очередь","Событие устарело и пропущено",false);break}
            val events=ScenarioRules.objects(rule.getJSONArray("when"))
            val matched=events.any{ScenarioRules.matches(it,data)}
            if(!matched && data.optString("type")=="wifi" && data.optString("state")=="connected" &&
                !data.has("ssid") && events.any{it.has("ssid")}){
                log(rule.optString("name"),"Пропуск. Android скрыл имя Wi-Fi. Проверьте точную геолокацию и доступ приложения к ней. В фоне имя сети может быть недоступно.",false)
            }
            if(matched&&
                (!event.has("_scheduled")||ScenarioSchedule.claim(context,rule.optString("id"),event.getLong("_scheduled"))))run(rule,data,false,epoch,emptySet())
        }
    }}catch(_:RejectedExecutionException){log("Очередь","Слишком много событий, новое событие пропущено",false)}}
    private fun eventContext(event:JSONObject):JSONObject=JSONObject(event.toString()).put("online",Hub.state==Hub.State.ONLINE).also{data->
        val battery=Features.batteryJson();data.put("battery",battery.optInt("level")).put("charging",battery.optBoolean("charging"))
        val manager=context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        data.put("wifi",manager.allNetworks.any{manager.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)==true})
        val vars=runCatching{JSONObject(store().getString("variables","{}"))}.getOrDefault(JSONObject());vars.keys().forEach{data.put("var.$it",vars.optString(it))}
    }
    fun manual(id:String,dry:Boolean){val rule=rules().find{it.optString("id")==id}?:return;val epoch=generation;val created=System.currentTimeMillis()
        try{executor.execute{if(System.currentTimeMillis()-created>60000)log(rule.optString("name"),"Ручной запуск устарел в очереди",false)else run(rule,eventContext(JSONObject().put("type","manual")),dry,epoch,emptySet())}}catch(_:RejectedExecutionException){log(rule.optString("name"),"Очередь занята",false)}}
    private fun run(rule:JSONObject,data:JSONObject,dry:Boolean,epoch:Int,path:Set<String>):Boolean{
        val name=rule.optString("name");val id=rule.optString("id")
        try{
            check(Modules.enabled(context,"automation")){"Модуль сценариев выключен"};check(epoch==generation){"Настройки изменились"}
            check(id !in path&&path.size<4){"Обнаружен цикл сценариев"};ScenarioRules.validate(rule)
            if(!dry){val last=store().getLong("last_$id",0);if(System.currentTimeMillis()-last<rule.optInt("cooldown",60)*1000L){log(name,"Пропуск: ограничение частоты",true);return false};store().edit().putLong("last_$id",System.currentTimeMillis()).apply()}
            val passed=ScenarioRules.condition(rule.optJSONObject("if"),data)
            val actions=ScenarioRules.objects(rule.optJSONArray(if(passed)"then"else"else")?:JSONArray())
            // Check every wake target before performing any step, even in a dry run.
            actions.filter{it.optString("type")=="wake"}.forEach{ScenarioRules.wakeTarget(it,Prefs.pcs())}
            if(dry){log(name,"Проверка без действий: условия ${if(passed)"выполнены"else"не выполнены"}, шагов ${actions.size}. Подключение и результат Windows проверяются при реальном запуске.",true);return true}
            for(a in actions){check(epoch==generation&&Modules.enabled(context,"automation")){"Выполнение остановлено"}
                when(a.getString("type")){
                    "pc.profile"->{check(Hub.state==Hub.State.ONLINE&&Hub.supportsProfiles&&Hub.can("automation")&&Hub.can("commands")){"Подключите ПК и разрешите сценарии/команды"}
                        check(a.optString("pc")==Hub.connectedId){"Подключён другой компьютер"};check(Modules.enabled(context,"profiles")&&Hub.remoteModuleEnabled("profiles")){"Модуль профилей выключен"}
                        val profile=ScenarioRules.objects(Hub.pcProfiles.optJSONArray("items")?:JSONArray()).find{it.optString("id")==a.optString("id")&&it.optBoolean("automationAllowed")};check(profile!=null){"Профиль удалён или не разрешён для автоматического запуска"}
                        check(profile.isNull("volume")||Hub.can("audio")&&Hub.can("automationAudio")){"Разрешите в Windows громкость по сценариям этому телефону"}
                        check(!profile.optBoolean("requiresApps")||Modules.enabled(context,"apps")&&Hub.remoteModuleEnabled("apps")){"Профилю нужен модуль программ и процессов"}
                        val requestId=UUID.randomUUID().toString();val reply=CompletableFuture<JSONObject>();replies[requestId]=reply
                        try{Hub.send("automation.profile","id" to a.getString("id"),"requestId" to requestId,"timestamp" to System.currentTimeMillis());val result=reply.get(15,TimeUnit.SECONDS);check(result.optBoolean("ok")){result.optString("message","Ошибка профиля")};log(name,result.optString("message"),true)}finally{replies.remove(requestId)}}
                    "pc.audio"->{check(Hub.state==Hub.State.ONLINE&&Hub.supportsAutomationAudio){"Подключите ПК с поддержкой сценариев громкости"}
                        check(a.optString("pc")==Hub.connectedId){"Подключён другой компьютер. Заново выберите целевой ПК"}
                        check(listOf("automation","automationAudio","audio","commands").all{Hub.can(it)}){"В Windows разрешите этому телефону сценарии громкости, звук и команды"}
                        val requestId=UUID.randomUUID().toString();val reply=CompletableFuture<JSONObject>();replies[requestId]=reply
                        try{Hub.send("automation.audio","operation" to a.getString("operation"),"slot" to a.getString("slot"),"percent" to a.optInt("percent",0),"requestId" to requestId,"timestamp" to System.currentTimeMillis());val result=reply.get(15,TimeUnit.SECONDS);check(result.optBoolean("ok")){result.optString("message","Ошибка звука ПК")};log(name,result.optString("message","Действие звука принято"),true)}finally{replies.remove(requestId)}}
                    "delay"->{var left=a.getLong("ms");while(left>0){check(epoch==generation);val part=minOf(500,left);Thread.sleep(part);left-=part}}
                    "pc.action"->{check(Hub.state==Hub.State.ONLINE&&Hub.can("automation")){"Нет подключения или разрешения сценариев на ПК"}
                        check(a.optString("pc")==Hub.connectedId){"Подключён другой компьютер. Заново выберите действие для нужного ПК"}
                        check(!needsApps(a) || Modules.available(context,"apps")){"Действию нужен модуль программ и процессов"}
                        val approved=ScenarioRules.objects(Hub.commands).any{it.optString("id")==a.getString("id")&&it.optBoolean("automationAllowed")&&!it.optBoolean("confirm")};check(approved){"Действие не разрешено для автоматизации на ПК"}
                        val requestId=UUID.randomUUID().toString();val reply=CompletableFuture<JSONObject>();replies[requestId]=reply
                        try{Hub.send("automation.run","actionId" to a.getString("id"),"requestId" to requestId,"timestamp" to System.currentTimeMillis());val result=reply.get(15,TimeUnit.SECONDS);check(result.optBoolean("ok")){result.optString("message","Ошибка действия ПК")}}finally{replies.remove(requestId)}}
                    "variable"->{val vars=runCatching{JSONObject(store().getString("variables","{}"))}.getOrDefault(JSONObject());check(vars.length()<64||vars.has(a.getString("key")));vars.put(a.getString("key"),a.optString("value"));store().edit().putString("variables",vars.toString()).apply();data.put("var."+a.getString("key"),a.optString("value"))}
                    "notify"->Notifier.info(context,name,a.getString("text"))
                    "wake"->Hub.wake(ScenarioRules.wakeTarget(a,Prefs.pcs()))
                    "module"->{val result=CompletableFuture<Boolean>();handler.post{runCatching{Modules.setEnabled(context,a.getString("id"),a.optBoolean("enabled"));result.complete(true)}.onFailure{result.completeExceptionally(it)}};check(result.get(5,TimeUnit.SECONDS))}
                    "scenario"->{val target=rules().find{it.optString("id")==a.getString("id")&&it.optBoolean("enabled")};check(target!=null){"Другой сценарий выключен или удалён"};check(run(target,data,false,epoch,path+id)){"Вложенный сценарий не выполнен"}}
                }
            }
            val detail=if(actions.any{it.optString("type")=="wake"})". Пробуждение запрошено. Включение ПК пока не подтверждено." else ""
            log(name,"Выполнено шагов: ${actions.size}$detail",true)
            return true
        }catch(e:Exception){log(name,e.cause?.message?:e.message?:"Не удалось выполнить сценарий",false);return false}
    }
}
