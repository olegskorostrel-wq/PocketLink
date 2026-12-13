package com.pocketlink.app

import org.json.JSONArray
import org.json.JSONObject

/** Lossless common subset only. No silent replacement of phone events, module actions or variable scopes. */
internal object ScenarioTransferFormat {
    private fun copy(input:JSONObject)=JSONObject(input.toString())
    private fun condition(node:JSONObject,events:Set<String>) {
        when(node.optString("op")) {
            "all","any"->ScenarioRules.objects(node.getJSONArray("items")).forEach{condition(it,events)}
            "not"->condition(node.getJSONObject("item"),events)
            else->{val key=node.optString("key");require(key=="day"&&events==setOf("time")||key=="state"&&events==setOf("pc.network")){"Это условие зависит от другого исполнителя. Сохраните сценарий на исходном устройстве"}}
        }
    }
    private fun common(rule:JSONObject) {
        val events=ScenarioRules.objects(rule.getJSONArray("when")).map{it.getString("type")}.toSet()
        require(events.all{it=="manual"||it=="time"||it in ScenarioRules.windowsEvents}){"Событие телефона нельзя исполнять автономно в Windows"}
        rule.optJSONObject("if")?.let{condition(it,events)}
    }
    fun toWindows(rule:JSONObject,pc:String):JSONObject {
        require(pc.matches(Regex("[a-f0-9]{64}"))){"Сначала подключитесь к ПК"};ScenarioRules.validate(rule);common(rule)
        val result=JSONObject().put("id",rule.getString("id")).put("name",rule.getString("name")).put("enabled",false).put("cooldown",rule.optInt("cooldown",60))
        result.put("when",JSONArray().apply{ScenarioRules.objects(rule.getJSONArray("when")).forEach{event->
            if(event.optString("type") in ScenarioRules.windowsEvents)require(event.optString("pc")==pc){"Событие настроено для другого ПК"}
            put(JSONObject().apply{for(key in listOf("type","process","state","at","days"))if(event.has(key))put(key,event.get(key))})
        }})
        result.put("if",rule.optJSONObject("if")?.let(::copy)?:JSONObject().put("op","all").put("items",JSONArray()))
        for(branch in listOf("then","else"))result.put(branch,JSONArray().apply{ScenarioRules.objects(rule.optJSONArray(branch)?:JSONArray()).forEach{step->
            val type=step.getString("type");val action=JSONObject()
            when(type){
                "pc.action","pc.profile"->{require(step.optString("pc")==pc){"Действие настроено для другого ПК"};action.put("type",if(type=="pc.action")"command"else"profile").put("id",step.getString("id"))}
                "pc.audio"->{require(step.optString("pc")==pc){"Звук настроен для другого ПК"};action.put("type","audio."+step.getString("operation")).put("slot",step.getString("slot"));if(step.has("percent"))action.put("percent",step.getInt("percent"))}
                "delay"->action.put("type","delay").put("ms",step.getLong("ms"))
                "notify"->action.put("type","notify").put("text",step.getString("text"))
                else->throw IllegalArgumentException("Шаг «$type» требует исходного исполнителя или связанных сценариев; автоматическая замена отменена")
            };put(action)
        }})
        return JSONObject().put("version",1).put("enabled",false).put("rules",JSONArray().put(result))
    }
    fun fromWindows(rule:JSONObject,pc:String):JSONObject {
        require(pc.matches(Regex("[a-f0-9]{64}")));common(rule)
        val result=JSONObject().put("id",java.util.UUID.randomUUID().toString().replace("-","")).put("name",rule.getString("name").take(72)+" · с ПК").put("enabled",false).put("cooldown",rule.optInt("cooldown",60))
        result.put("when",JSONArray().apply{ScenarioRules.objects(rule.getJSONArray("when")).forEach{source->val event=copy(source);if(event.optString("type") in ScenarioRules.windowsEvents)event.put("pc",pc);put(event)}})
        result.put("if",rule.optJSONObject("if")?.let(::copy)?:JSONObject().put("op","all").put("items",JSONArray()))
        for(branch in listOf("then","else"))result.put(branch,JSONArray().apply{ScenarioRules.objects(rule.optJSONArray(branch)?:JSONArray()).forEach{step->val type=step.getString("type");val action=JSONObject()
            when(type){
                "command","profile"->action.put("type",if(type=="command")"pc.action"else"pc.profile").put("id",step.getString("id")).put("pc",pc)
                "audio.duck","audio.restore"->{action.put("type","pc.audio").put("operation",type.substringAfter('.')).put("slot",step.getString("slot")).put("pc",pc);if(step.has("percent"))action.put("percent",step.getInt("percent"))}
                "delay"->action.put("type","delay").put("ms",step.getLong("ms"))
                "notify"->action.put("type","notify").put("text",step.getString("text"))
                else->throw IllegalArgumentException("Шаг «$type» нельзя перенести без изменения смысла. Сценарий оставлен на ПК")
            };put(action)
        }})
        ScenarioRules.validate(result);return result
    }
}
