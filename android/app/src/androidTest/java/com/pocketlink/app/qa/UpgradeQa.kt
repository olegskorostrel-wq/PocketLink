package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import com.pocketlink.app.*
import org.json.*
import java.security.MessageDigest

/** Uses only APIs shared with 1.10.0; exclusively for a disposable Android QA user. */
object UpgradeQa {
    fun run(runner:Instrumentation,options:Bundle){
        check(android.os.Build.MODEL.contains("sdk",true) || android.os.Build.FINGERPRINT.contains("generic")) { "Emulator only" }
        val ctx=runner.targetContext;Prefs.init(ctx);val phase=options.getString("phase");require(phase in listOf("seed","verify"))
        val store=ctx.getSharedPreferences("upgrade-qa",Context.MODE_PRIVATE)
        fun snapshot()=JSONObject().put("id",Prefs.deviceId).put("theme",Prefs.themeAccent).put("name",Prefs.deviceName)
            .put("pcs",JSONArray(Prefs.pcs().map{pc->JSONObject().put("host",pc.host).put("name",pc.name).put("fingerprint",pc.fingerprint)
                .put("keyHash",MessageDigest.getInstance("SHA-256").digest(pc.key.orEmpty().toByteArray()).joinToString(""){"%02x".format(it)})})).toString()
        try{
            if(phase=="seed"){
                check(Prefs.pcs().isEmpty()) { "Requires an empty test profile" }
                Prefs.autoConnect=false;Prefs.themeAccent="green";Prefs.deviceName="PocketLink upgrade QA"
                Prefs.savePc(SavedPc("192.0.2.1","Synthetic upgrade fixture",android.util.Base64.encodeToString(ByteArray(32){it.toByte()},android.util.Base64.NO_WRAP),emptyList(),"0".repeat(64)))
                Prefs.setRelay("wss://upgrade.example.invalid","a".repeat(32),"b".repeat(64),true,false)
                store.edit().putString("legacyCipher",ctx.getSharedPreferences("pocketlink",Context.MODE_PRIVATE).getString("relay_token","")).commit()
                ctx.getSharedPreferences("modules",Context.MODE_PRIVATE).edit().putBoolean("enabled_youtube",false).commit()
                store.edit().putString("snapshot",snapshot()).commit()
            }else{
                check(store.getString("snapshot","")==snapshot()){"Device identity, decrypted key hash or preferences changed"}
                check(!ctx.getSharedPreferences("modules",Context.MODE_PRIVATE).getBoolean("enabled_youtube",true));check(!Prefs.autoConnect)
                check(!ctx.getSharedPreferences("modules",Context.MODE_PRIVATE).getBoolean("enabled_profiles",false)){"New profiles must remain opt-in after upgrade"}
                // Reflection keeps the seed phase executable against the old APK, which lacks this API.
                val value=Prefs.javaClass.getDeclaredMethod("relayFor",String::class.java).invoke(Prefs,"0".repeat(64))
                check(value.javaClass.getMethod("getUrl").invoke(value)=="wss://upgrade.example.invalid")
                check(value.javaClass.getMethod("getToken").invoke(value)=="b".repeat(64))
                check(value.javaClass.getMethod("getEnabled").invoke(value)==true)
                check(ctx.getSharedPreferences("pocketlink",Context.MODE_PRIVATE).getString("relay_pc_${"0".repeat(64)}_token","")==store.getString("legacyCipher",null)){"Legacy encrypted relay token changed during migration"}
            }
            val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));runner.waitForIdleSync();Thread.sleep(300)
            runner.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/PocketLink-upgrade-$phase.png").use{android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use{input->input.readBytes()}}
            runner.runOnMainSync{act.finish()}
            @Suppress("DEPRECATION") val version=ctx.packageManager.getPackageInfo(ctx.packageName,0)
            runner.finish(Activity.RESULT_OK,Bundle().apply{putString("stream","PASS upgrade $phase: ${version.versionName}/code${version.longVersionCode}; isolated synthetic fixture, no real PC contacted; key hashes only")})
        }catch(e:Throwable){runner.finish(Activity.RESULT_CANCELED,Bundle().apply{putString("stream","FAIL upgrade $phase: ${e.message}")})}
    }
}
