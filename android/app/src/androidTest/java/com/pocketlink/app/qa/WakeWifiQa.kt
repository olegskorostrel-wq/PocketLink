package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.pocketlink.app.*
import org.json.*

internal object WakeWifiQa {
    fun run(runner:Instrumentation, seed:Boolean){
        check(android.os.Build.MODEL.contains("sdk",true)){"Emulator only"}
        val results=mutableListOf<String>()
        fun test(title:String, verify:()->Unit){
            runCatching(verify).fold({results+="PASS $title"},{results+="FAIL $title ${it.message}"})
        }
        val a=SavedPc("192.0.2.1","Первый",null,emptyList(),"a".repeat(64))
        val b=SavedPc("192.0.2.2","Второй",null,emptyList(),"b".repeat(64))
        fun wake()=JSONObject().put("type","wake")
        fun wifi(name:String?)=JSONObject().put("type","wifi").put("state","connected").put("ssid",name)
        fun rule(action:JSONObject)=JSONObject().put("id","test").put("name","Тест")
            .put("when",JSONArray().put(wifi("Дом"))).put("then",JSONArray().put(action)).put("else",JSONArray())
        test("wake pinned by fingerprint in either order"){
            val action=wake().put("pc",a.fingerprint)
            ScenarioRules.validate(rule(action))
            check(ScenarioRules.wakeTarget(action,listOf(b,a))===a)
            check(ScenarioRules.wakeTarget(action,listOf(a,b))===a)
        }
        test("deleted, duplicate, malformed and ambiguous targets never fall back"){
            val action=wake().put("pc",a.fingerprint)
            check(runCatching{ScenarioRules.wakeTarget(action,listOf(b))}.isFailure)
            check(runCatching{ScenarioRules.wakeTarget(action,listOf(a,a))}.isFailure)
            check(runCatching{ScenarioRules.wakeTarget(wake(),listOf(b,a))}.isFailure)
            check(runCatching{ScenarioRules.validate(rule(wake().put("pc","bad")))}.isFailure)
        }
        test("legacy migration keeps both branches and never rebinds"){
            val action=wake()
            val alternate=wake()
            val rules=listOf(rule(action).put("else",JSONArray().put(alternate)))
            check(!ScenarioRules.bindLegacyWake(rules,listOf(a,b),b.fingerprint))
            check(!ScenarioRules.bindLegacyWake(rules,listOf(a),b.fingerprint))
            check(!action.has("pc")&&!alternate.has("pc"))
            check(ScenarioRules.bindLegacyWake(rules,listOf(a),a.fingerprint))
            check(!ScenarioRules.bindLegacyWake(rules,listOf(b),b.fingerprint))
            check(action.getString("pc")==a.fingerprint&&alternate.getString("pc")==a.fingerprint)
        }
        test("SSID exact, case sensitive and unavailable fail closed"){
            val trigger=wifi("Дом")
            check(ScenarioRules.matches(trigger,wifi("Дом")))
            for(name in listOf("дом"," Дом","Дом 5","Дом ","<unknown ssid>",null))check(!ScenarioRules.matches(trigger,wifi(name)))
            check(!ScenarioRules.matches(trigger,wifi("Дом").put("state","disconnected")))
            check(ScenarioRules.matches(wifi(null),wifi(null)))
        }
        test("SSID validation and Android quoted format"){
            check(ScenarioWifi.decode("\"Дом 5 ГГц\"")=="Дом 5 ГГц")
            check(ScenarioWifi.decode("<unknown ssid>")==null)
            check(ScenarioWifi.decode("0x0123")==null)
            check(!ScenarioRules.validSsid("я".repeat(17)))
            check(ScenarioRules.validSsid("я".repeat(16)))
            val invalid=rule(wake()).put("when",JSONArray().put(wifi("")))
            check(runCatching{ScenarioRules.validate(invalid)}.isFailure)
        }
        if(seed) test("two PC fixture saved on empty emulator"){
            Prefs.init(runner.targetContext)
            check(Prefs.pcs().isEmpty()){"Requires empty disposable AVD"}
            Prefs.savePc(a)
            Prefs.savePc(b)
            // Wait for pending apply() writes before the instrumentation process exits.
            check(runner.targetContext.getSharedPreferences("pocketlink",android.content.Context.MODE_PRIVATE).edit().commit())
            check(Prefs.pcs().map{it.fingerprint}.toSet()==setOf(a.fingerprint,b.fingerprint))
        }
        runner.finish(if(results.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply{putString("stream",results.joinToString("\n")+"\n")})
    }
}
