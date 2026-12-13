package com.pocketlink.app

import org.json.JSONArray
import org.json.JSONObject

/** Declarative, bounded data. Notification text is never interpreted as an action or script. */
internal object ScenarioRules {
    val windowsEvents=setOf("pc.program.started","pc.program.stopped","pc.network","pc.boot")
    val eventNames=linkedMapOf("manual" to "Нажатие кнопки","notification" to "Новое уведомление","pc.connected" to "Подключение к ПК","pc.disconnected" to "Отключение ПК","battery" to "Изменение заряда","charging" to "Подключение зарядки","time" to "Время и день недели","wifi" to "Изменение Wi-Fi","call" to "Телефонный звонок","pc.program.started" to "Запуск программы Windows","pc.program.stopped" to "Закрытие программы Windows","pc.network" to "Изменение сети Windows","pc.boot" to "Загрузка Windows")
    val fields=linkedMapOf("pkg" to "Приложение уведомления","title" to "Заголовок / отправитель","text" to "Текст уведомления","online" to "ПК подключён","battery" to "Заряд телефона","charging" to "Телефон заряжается","wifi" to "Wi-Fi подключён","state" to "Состояние события","day" to "День недели (1–7)")
    val operators=linkedMapOf("eq" to "равно","contains" to "содержит","gte" to "не меньше","lte" to "не больше")
    fun objects(a:JSONArray)= (0 until a.length()).mapNotNull{a.optJSONObject(it)}
    fun wakeTarget(action:JSONObject, pcs:List<SavedPc>):SavedPc {
        val id=action.optString("pc")
        require(id.matches(Regex("[a-f0-9]{64}"))){"Откройте сценарий и выберите компьютер для пробуждения"}
        return pcs.singleOrNull { it.fingerprint==id }
            ?: throw IllegalStateException("Компьютер для пробуждения удалён или изменился. Выберите его заново")
    }
    fun wakeSteps(rule:JSONObject)=listOf("then","else").flatMap{objects(rule.optJSONArray(it)?:JSONArray())}
        .filter{it.optString("type")=="wake"}
    fun bindLegacyWake(rules:List<JSONObject>, pcs:List<SavedPc>, lastId:String?):Boolean {
        // Only migrate an unambiguous original installation. Never bind imports by last-used device.
        val unique=pcs.singleOrNull()?.takeIf{it.fingerprint==lastId && it.fingerprint.matches(Regex("[a-f0-9]{64}"))}
        if(unique==null)return false
        val unbound=rules.flatMap(::wakeSteps).filterNot{it.has("pc")}
        unbound.forEach{it.put("pc",unique.fingerprint)}
        return unbound.isNotEmpty()
    }
    fun validSsid(name:String)=name.isNotBlank() && name.toByteArray(Charsets.UTF_8).size<=32 &&
        name!="<unknown ssid>" && name.none{it.isISOControl()}
    fun validate(rule:JSONObject){
        require(rule.toString().length<=24000){"Слишком большой сценарий"}
        require(rule.getString("id").matches(Regex("[a-zA-Z0-9_-]{1,64}")))
        require(rule.getString("name").length in 1..80)
        val triggers=rule.getJSONArray("when");require(triggers.length() in 1..8)
        objects(triggers).forEach{require(it.getString("type") in eventNames);require(it.optString("pkg").length<=180);require(it.optString("title").length<=256&&it.optString("text").length<=512)
            if(it.has("ssid"))require(it.optString("type")=="wifi" && it.optString("state")=="connected" &&
                it.opt("ssid") is String && validSsid(it.getString("ssid"))){"Проверьте имя сети Wi-Fi"}
            if(it.optString("type") in windowsEvents){require(it.optString("pc").matches(Regex("[a-f0-9]{64}"))){"Выберите целевой компьютер"};if(it.optString("type").startsWith("pc.program."))require(it.optString("process").matches(Regex("[\\p{L}\\p{N}_. -]{1,80}"))){"Имя EXE без пути и аргументов"}}
            if(it.optString("type")=="time"){require(it.optString("at").matches(Regex("([01][0-9]|2[0-3]):[0-5][0-9]"))){"Укажите время ЧЧ:ММ"};require(it.optString("days","1,2,3,4,5,6,7").matches(Regex("[1-7](,[1-7])*"))){"Дни недели: 1–7 через запятую"}}}
        require(objects(triggers).size==triggers.length())
        fun condition(node:JSONObject,depth:Int){
            require(depth<=5&&node.toString().length<=6000)
            when(node.optString("op")){
                "all","any"->{val children=node.getJSONArray("items");require(children.length()<=12&&objects(children).size==children.length());objects(children).forEach{condition(it,depth+1)}}
                "not"->condition(node.getJSONObject("item"),depth+1)
                else->{require(node.getString("op") in operators);require(node.getString("key") in fields||node.getString("key").matches(Regex("var\\.[a-zA-Z0-9_]{1,32}")));require(node.optString("value").length<=256)}
            }
        }
        rule.optJSONObject("if")?.let{condition(it,0)}
        for(branch in listOf("then","else")){
            val actions=rule.optJSONArray(branch)?:JSONArray();require(actions.length()<=32)
            require(objects(actions).size==actions.length())
            objects(actions).forEach{a->when(a.getString("type")){
                "pc.profile"->{require(a.optString("pc").matches(Regex("[a-f0-9]{64}"))){"Выберите целевой компьютер"};require(a.optString("id").matches(Regex("[a-zA-Z0-9_-]{1,64}"))){"Выберите профиль ПК"}}
                "pc.audio"->{require(a.optString("pc").matches(Regex("[a-f0-9]{64}"))){"Выберите целевой компьютер"};require(a.optString("operation") in listOf("duck","restore"));require(a.optString("slot").matches(Regex("[a-zA-Z0-9_-]{1,40}"))){"Имя сохранения: латиница, цифры, _ или -"};if(a.optString("operation")=="duck")require(a.getInt("percent") in 0..100)}
                "pc.action"->{require(a.getString("id").matches(Regex("[a-zA-Z0-9_-]{1,64}")));require(a.optString("pc").matches(Regex("[a-f0-9]{64}"))){"Заново выберите действие и целевой ПК"}}
                "scenario"->require(a.getString("id").matches(Regex("[a-zA-Z0-9_-]{1,64}")))
                "delay"->require(a.getLong("ms") in 100..60000)
                "variable"->{require(a.getString("key").matches(Regex("[a-zA-Z0-9_]{1,32}")));require(a.optString("value").length<=256)}
                "notify"->require(a.getString("text").length in 1..500)
                "wake"->if(a.has("pc"))require(a.optString("pc").matches(Regex("[a-f0-9]{64}"))){"Выберите компьютер для пробуждения"}
                "module"->require(Modules.all.any{it.id==a.getString("id")&&!it.core})
                else->throw IllegalArgumentException("Неизвестное действие")
            }}
        }
        require(rule.optInt("cooldown",60) in 5..86400)
    }
    fun matches(trigger:JSONObject,event:JSONObject):Boolean{
        if(trigger.optString("type")!=event.optString("type"))return false
        if(trigger.has("ssid") && (!validSsid(trigger.optString("ssid")) ||
            event.optString("state")!="connected" || trigger.optString("ssid")!=event.optString("ssid")))return false
        for(key in listOf("pkg","title","text","state","pc","process")){
            val wanted=trigger.optString(key);if(wanted.isNotEmpty()){
                val matches=when(key){"pkg","state","pc"->event.optString(key)==wanted;"process"->wanted.lowercase().removeSuffix(".exe")==event.optString(key).lowercase().removeSuffix(".exe");else->event.optString(key).contains(wanted,true)}
                if(!matches)return false
            }
        }
        if(event.optString("type")=="time"){
            if(trigger.optString("at")!=event.optString("at"))return false
            val days=trigger.optString("days","1,2,3,4,5,6,7").split(',');if(event.optString("day") !in days)return false
        }
        return true
    }
    fun condition(node:JSONObject?,context:JSONObject):Boolean{
        if(node==null)return true
        return when(node.optString("op")){
            "all"->objects(node.optJSONArray("items")?:JSONArray()).all{condition(it,context)}
            "any"->objects(node.optJSONArray("items")?:JSONArray()).any{condition(it,context)}
            "not"->!condition(node.optJSONObject("item"),context)
            "eq"->context.optString(node.optString("key"))==node.optString("value")
            "contains"->context.optString(node.optString("key")).contains(node.optString("value"),true)
            "gte"->(context.optString(node.optString("key")).toDoubleOrNull()?:return false)>=(node.optString("value").toDoubleOrNull()?:return false)
            "lte"->(context.optString(node.optString("key")).toDoubleOrNull()?:return false)<=(node.optString("value").toDoubleOrNull()?:return false)
            else->false
        }
    }
}
