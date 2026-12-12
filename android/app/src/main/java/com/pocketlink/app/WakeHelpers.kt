package com.pocketlink.app

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

internal data class WakeTarget(val id:String,val name:String,val pcFingerprint:String)
internal data class WakeEndpoint(val name:String,val host:String,val port:Int,val fingerprint:String,val key:String="",val relayUrl:String="",val room:String="",val relayToken:String="",val relayEnabled:Boolean=false,val relayOnly:Boolean=false,val enabled:Boolean=true,val targets:List<WakeTarget> = emptyList()) {
    fun validate(){
        require(name.length in 1..80&&host.length<=15&&host.split('.').size==4&&host.split('.').all{part->part.toIntOrNull()?.let{it in 0..255&&it.toString()==part}==true}){"Проверьте имя и IPv4-адрес помощника"}
        require(host=="127.0.0.1"||host.startsWith("10.")||host.startsWith("192.168.")||host.startsWith("172.")&&host.split('.')[1].toInt() in 16..31){"Помощник должен иметь адрес локальной сети; для интернета используйте посредника"}
        require(port in 1024..65535&&fingerprint.matches(Regex("[a-f0-9]{64}"))&&(key.isEmpty()||key.matches(Regex("[a-f0-9]{64}")))){"Неверный порт, отпечаток или ключ помощника"}
        if(relayEnabled){val uri=java.net.URI(relayUrl);require(relayUrl.length<=512&&uri.scheme=="wss"&&uri.host!=null&&uri.rawUserInfo==null&&uri.rawQuery==null&&uri.rawFragment==null&&(uri.port==-1||uri.port in 1..65535)&&room.matches(Regex("[a-f0-9]{32}"))&&relayToken.matches(Regex("[a-f0-9]{64}"))){"Посреднику нужны WSS-адрес, отдельная комната и ключ"}}
        require(!relayOnly||relayEnabled){"Сначала настройте посредника"}
        require(targets.size<=32&&targets.map{it.id}.distinct().size==targets.size&&targets.all{it.id.matches(Regex("[a-zA-Z0-9_-]{1,48}"))&&it.id !in listOf("__proto__","constructor","prototype")&&it.name.length in 1..80&&(it.pcFingerprint.isEmpty()||it.pcFingerprint.matches(Regex("[a-f0-9]{64}")))}){"Неверный список разрешённых ПК"}
    }
    fun wire()=JSONObject().put("name",name).put("host",host).put("port",port).put("fingerprint",fingerprint)
        .put("relayUrl",relayUrl).put("room",room).put("relayEnabled",relayEnabled).put("relayOnly",relayOnly).put("enabled",enabled)
        .put("targets",JSONArray().apply{targets.forEach{put(JSONObject().put("id",it.id).put("name",it.name).put("pcFingerprint",it.pcFingerprint))}})
    companion object {
        fun targets(value:JSONArray?):List<WakeTarget> {require(value!=null&&value.length()<=32){"Нет списка разрешённых ПК"};return (0 until value.length()).map{val row=value.getJSONObject(it);WakeTarget(row.getString("id"),row.getString("name"),row.optString("pcFingerprint"))}}
        fun pairing(text:String):Pair<WakeEndpoint,String>{
            require(text.toByteArray().size<=4096){"Код помощника слишком большой"};val o=JSONObject(text)
            require(o.optString("type")=="pocketlink-helper-v1"){"Это не код сервера включения PocketLink"}
            val until=o.getLong("until");val now=System.currentTimeMillis();require(until>now&&until-now<=15*60*1000){"Код истёк или часы телефона/сервера не совпадают"}
            val relay=o.getJSONObject("relay");val code=o.getString("code");require(code.matches(Regex("[a-f0-9]{64}"))){"Неверный одноразовый код"}
            val endpoint=WakeEndpoint(o.getString("name"),o.getString("host"),o.getInt("port"),o.getString("fingerprint"),relayUrl=relay.optString("url"),room=relay.optString("room"),relayToken=relay.optString("token"),relayEnabled=relay.optBoolean("enabled"));endpoint.validate();return endpoint to code
        }
    }
}
internal object WakeHelperStore {
    private val sp get()=Hub.app.getSharedPreferences("wake-helpers-v1",Context.MODE_PRIVATE)
    @Synchronized fun list():List<WakeEndpoint>{
        val text=sp.getString("helpers","[]")?:"[]";require(text.length<=65536){"Повреждены настройки помощников"};val rows=JSONArray(text);require(rows.length()<=8)
        return (0 until rows.length()).map{val o=rows.getJSONObject(it)
            val key=SecretStore.read(o.getString("key"))?:error("Ключ помощника не расшифрован. Исходная настройка сохранена; потребуется повторное сопряжение")
            val relayToken=SecretStore.read(o.getString("relayToken"))?:error("Ключ посредника не расшифрован; настройка сохранена")
            WakeEndpoint(o.getString("name"),o.getString("host"),o.getInt("port"),o.getString("fingerprint"),key,o.optString("relayUrl"),o.optString("room"),relayToken,o.optBoolean("relayEnabled"),o.optBoolean("relayOnly"),o.optBoolean("enabled",true),WakeEndpoint.targets(o.getJSONArray("targets"))).also{it.validate()}
        }.also{require(it.map{v->v.fingerprint}.distinct().size==it.size)}
    }
    @Synchronized fun save(endpoint:WakeEndpoint){endpoint.validate();require(endpoint.key.isNotEmpty());val all=list().filter{it.fingerprint!=endpoint.fingerprint}+endpoint;require(all.size<=8){"Не более8 помощников"};write(all);if(!endpoint.enabled)WakeHelperCall.cancelFor(endpoint.fingerprint)}
    private fun write(all:List<WakeEndpoint>){val rows=JSONArray();all.forEach{rows.put(it.wire().put("key",SecretStore.protect(it.key)).put("relayToken",SecretStore.protect(it.relayToken)))};check(sp.edit().putString("helpers",rows.toString()).commit()){"Не удалось сохранить помощник"}}
    @Synchronized fun remove(fingerprint:String){write(list().filter{it.fingerprint!=fingerprint});val bindings=bindings();for(key in bindings.keys().asSequence().toList())if(bindings.getJSONObject(key).optString("helper")==fingerprint)bindings.remove(key);check(sp.edit().putString("bindings",bindings.toString()).commit())}
    private fun bindings():JSONObject {val text=sp.getString("bindings","{}")?:"{}";require(text.length<=20000);return JSONObject(text).also{require(it.length()<=64)}}
    @Synchronized fun bind(pc:String,helper:WakeEndpoint,target:String){require(pc.matches(Regex("[a-f0-9]{64}"))&&helper.targets.any{it.id==target&&(it.pcFingerprint.isEmpty()||it.pcFingerprint==pc)}){"Этот сервер разрешён для другого ПК"};val value=bindings();value.put(pc,JSONObject().put("helper",helper.fingerprint).put("target",target));require(value.length()<=64);check(sp.edit().putString("bindings",value.toString()).commit())}
    @Synchronized fun bound(pc:String):Pair<WakeEndpoint,String>? {if(!sp.contains("bindings"))return null;val row=bindings().optJSONObject(pc)?:return null;val helper=list().firstOrNull{it.fingerprint==row.optString("helper")&&it.enabled}?:return null;val target=row.getString("target");if(helper.targets.none{it.id==target&&(it.pcFingerprint.isEmpty()||it.pcFingerprint==pc)})return null;return helper to target}
    fun reset(){check(sp.edit().clear().commit())}
}
internal object WakeHelpers {
    fun tryWake(pc:SavedPc):Boolean {
        val binding=try{WakeHelperStore.bound(pc.fingerprint)}catch(_:Exception){Hub.toast("Настройка сервера включения недоступна. Проверьте её в функциях PocketLink");return true}?:return false
        Hub.work.execute{try{check(WakeHelperStore.bound(pc.fingerprint)?.first?.fingerprint==binding.first.fingerprint){"Помощник отключён или привязка изменена; сигнал не отправлялся"};WakeHelperCall(binding.first).use{val reply=it.request("wake",JSONObject().put("requestId",java.util.UUID.randomUUID().toString()).put("timestamp",System.currentTimeMillis()).put("target",binding.second));Hub.toast(reply.optString("message","Сигнал отправлен; запуск ПК не подтверждён"))}}catch(e:Exception){Hub.toast(WakeHelperCall.explain(e))}}
        return true
    }
}
