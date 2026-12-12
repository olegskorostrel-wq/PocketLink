package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import java.io.File

object RelayQa {
    fun run(runner:Instrumentation){
        val context=runner.targetContext;Hub.init(context)
        val store=context.getSharedPreferences("pocketlink",Context.MODE_PRIVATE)
        fun related(key:String)=key.startsWith("relay_")||key=="use_relay"
        val original=store.all.filterKeys{related(it)};val originalAuto=Prefs.autoConnect
        val pc=Prefs.pcByHost("127.0.0.1")?:error("No dedicated QA PC")
        val other=if(pc.fingerprint.startsWith("0"))"1".repeat(64)else"0".repeat(64)
        val pairs=Prefs.pcs().map{listOf(it.host,it.key,it.fingerprint)}
        val report=mutableListOf<String>();val folder=File(context.getExternalFilesDir(null),"relay-qa").apply{mkdirs()}
        fun ui(action:()->Unit)=runner.runOnMainSync(action)
        fun test(name:String,action:()->Unit){try{action();report+="PASS $name"}catch(e:Throwable){report+="FAIL $name: ${e.message}"};runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})}
        fun removeRelay(){val edit=store.edit();store.all.keys.filter{related(it)}.forEach{edit.remove(it)};check(edit.commit())}
        val act=runner.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(350);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,name+".png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        try{
            ui{Prefs.autoConnect=false;Hub.disconnect()}
            test("WSS configuration normalizes room/token and rejects unsafe addresses"){
                val value=RelayConfiguration.validate(" wss://relay.example.org/ ","A".repeat(32),"B".repeat(64));check(value.url=="wss://relay.example.org"&&value.room=="a".repeat(32)&&value.token=="b".repeat(64))
                for(url in listOf("ws://relay.example.org","https://relay.example.org","wss://user:password@relay.example.org","wss://relay.example.org?token=bad","wss://relay.example.org/path","wss://relay.example.org:0"))check(runCatching{RelayConfiguration.validate(url,value.room,value.token)}.isFailure)
                check(runCatching{RelayConfiguration.validate(value.url,"short",value.token)}.isFailure)
                check(runCatching{RelayConfiguration.validate(value.url,value.room,"bad")}.isFailure)
            }
            test("legacy relay binds only to last paired PC and retains encrypted bytes"){
                removeRelay();Prefs.setRelay("wss://relay.example.org","a".repeat(32),"b".repeat(64),true,false)
                val encrypted=store.getString("relay_token","")
                check(Prefs.lastPc()?.fingerprint==pc.fingerprint)
                check(!Prefs.relayFor(other).enabled&&Prefs.relayFor(other).token.isEmpty())
                val migrated=Prefs.relayFor(pc.fingerprint);check(migrated.enabled&&migrated.token=="b".repeat(64))
                check(store.getString("relay_pc_${pc.fingerprint.lowercase()}_token","")==encrypted&&encrypted!="b".repeat(64))
                check(Prefs.pcs().map{listOf(it.host,it.key,it.fingerprint)}==pairs)
            }
            test("two PC relay configurations stay independent and encrypted"){
                val first=Prefs.relayFor(pc.fingerprint)
                val second=Prefs.PcRelay("wss://second.example.org","c".repeat(32),"d".repeat(64),true,true)
                Prefs.setRelayFor(other,second);check(Prefs.relayFor(other)==second&&Prefs.relayFor(pc.fingerprint)==first)
                check(store.getString("relay_pc_${other}_token","")!="d".repeat(64))
                Prefs.setRelayFor(other,Prefs.PcRelay());check(!Prefs.relayFor(other).enabled&&Prefs.relayFor(pc.fingerprint)==first)
            }
            test("relay settings identify selected PC and mask credential offline"){
                lateinit var page:RelaySettingsPage;ui{page=RelaySettingsPage(act,pc.fingerprint);act.openUtility(page)}
                fun fields(v:View):List<EditText> = (if(v is EditText)listOf(v)else emptyList())+(if(v is ViewGroup)(0 until v.childCount).flatMap{fields(v.getChildAt(it))}else emptyList())
                check(fields(page.root).first{it.contentDescription=="Секрет посредника"}.transformationMethod is android.text.method.PasswordTransformationMethod);shot("relay-settings-per-pc")
            }
            test("LAN stays preferred when selected PC has relay configured"){
                check(pc.key!=null);Prefs.setRelayFor(pc.fingerprint,Prefs.PcRelay("wss://must-not-be-contacted.invalid","a".repeat(32),"b".repeat(64),true,false))
                ui{Hub.connect("127.0.0.1",null)};val end=System.currentTimeMillis()+18000
                while(Hub.state!=Hub.State.ONLINE&&System.currentTimeMillis()<end)Thread.sleep(100)
                check(Hub.state==Hub.State.ONLINE);check(Hub.conn?.viaRelay==false);shot("relay-local-priority-per-pc");ui{Hub.disconnect()}
            }
            test("clearing one relay does not resurrect legacy secrets or modify pairing"){
                Prefs.setRelayFor(pc.fingerprint,Prefs.PcRelay());check(Prefs.relayFor(pc.fingerprint)==Prefs.PcRelay())
                check(Prefs.pcs().map{listOf(it.host,it.key,it.fingerprint)}==pairs)
            }
        }finally{
            ui{Hub.disconnect();act.finish()};runner.waitForIdleSync();removeRelay()
            val edit=store.edit();original.forEach{(key,value)->when(value){is String->edit.putString(key,value);is Boolean->edit.putBoolean(key,value)}};check(edit.commit());Prefs.autoConnect=originalAuto
        }
        File(folder,"report.txt").writeText(report.joinToString("\n")+"\nOnly isolated QA connectivity tested; no mobile network, physical devices or VPN tested.\n")
        runner.finish(if(report.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",report.joinToString("\n"))})
    }
}
