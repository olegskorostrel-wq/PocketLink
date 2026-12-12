package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pocketlink.app.*
import org.json.*
import java.io.File
import java.util.concurrent.TimeUnit

/** Pinned HTTPS / real WSS to an isolated loopback fixture; UDP never goes to the home LAN. */
object WakeHelperQa {
    fun run(runner:Instrumentation,options:Bundle){
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic")){"Emulator only"}
        val ctx=runner.targetContext;Hub.init(ctx);val oldAuto=Prefs.autoConnect;val oldTheme=Prefs.themeMode;Prefs.autoConnect=false
        val pref=ctx.getSharedPreferences("wake-helpers-v1",Context.MODE_PRIVATE);val original=pref.all
        val mainKeys=Prefs.pcs().associate{it.fingerprint to it.key};val theme=options.getString("theme")?:"light";Prefs.themeMode=theme
        val report=mutableListOf<String>();val folder=File(ctx.getExternalFilesDir(null),"wake-helper-qa-$theme").apply{mkdirs()}
        val pairingText=String(android.util.Base64.decode(options.getString("helperCode"),android.util.Base64.DEFAULT),Charsets.UTF_8)
        lateinit var endpoint:WakeEndpoint
        var saved:WakeEndpoint?=null;var lastWake=0L
        fun ui(work:()->Unit){var fail:Throwable?=null;runner.runOnMainSync{try{work()}catch(e:Throwable){fail=e}};fail?.let{throw it}}
        fun waitFor(condition:()->Boolean){val until=System.currentTimeMillis()+25000;while(!condition()){check(System.currentTimeMillis()<until){"UI timeout"};Thread.sleep(60)}}
        fun labels(view:View):List<TextView> = (if(view is TextView&&view.isShown)listOf(view)else emptyList())+(if(view is ViewGroup)(0 until view.childCount).flatMap{labels(view.getChildAt(it))}else emptyList())
        fun shot(name:String){runner.waitForIdleSync();Thread.sleep(300);runner.uiAutomation.takeScreenshot()?.let{b->File(folder,"$name.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}}
        fun test(name:String,work:()->Unit){try{work();report+="PASS $name"}catch(e:Throwable){report+="FAIL $name: ${e.javaClass.simpleName}";File(folder,"failure-${report.size}.txt").writeText(e.stackTraceToString())};runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})}
        fun rpc(action:String,body:JSONObject=JSONObject(),value:WakeEndpoint=saved?:error("No saved fixture")):JSONObject=WakeHelperCall(value).use{it.request(action,body)}
        fun reject(status:Int,work:()->Unit){try{work();error("Operation accepted")}catch(error:WakeHelperError){check(error.status==status){"Wrong rejection status"}}}
        fun restore(){val edit=pref.edit().clear();original.forEach{(key,value)->when(value){is String->edit.putString(key,value);is Boolean->edit.putBoolean(key,value);is Int->edit.putInt(key,value);is Long->edit.putLong(key,value)}};check(edit.commit())}
        lateinit var act:MainActivity
        var activityCreated=false
        try{
            endpoint=WakeEndpoint.pairing(pairingText).first
            ui{Hub.disconnect()}
            act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            activityCreated=true
            lateinit var page:WakeHelperPage
            test("actual pairing UI, trusted fingerprint, encrypted helper key and unchanged Windows pairings"){
                ui{page=WakeHelperPage(act);act.openUtility(page)};runner.waitForIdleSync();shot("01-empty")
                ui{labels(page.root).filterIsInstance<EditText>().first().setText(pairingText);labels(page.root).first{it.text.toString()=="Проверить и подключить"}.performClick()}
                runner.waitForIdleSync();shot("02-trust-confirmation")
                val root=runner.uiAutomation.rootInActiveWindow?:error("No trust dialog");val positive=root.findAccessibilityNodeInfosByText("Подключить").first{it.text?.toString()=="Подключить"};check(positive.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                waitFor{runCatching{WakeHelperStore.list().any{it.fingerprint==endpoint.fingerprint}}.getOrDefault(false)}
                saved=WakeHelperStore.list().first{it.fingerprint==endpoint.fingerprint}
                check(!pref.getString("helpers","")!!.contains(saved!!.key)){"Raw key was persisted"}
                check(Prefs.pcs().associate{it.fingerprint to it.key}==mainKeys){"Windows key changed"}
                waitFor{var ready=false;ui{ready=labels(page.root).any{it.text.toString().startsWith("Помощник подключён")}};ready}
                ui{check(labels(page.root).filterIsInstance<EditText>().first().text.isEmpty())};shot("03-paired")
            }
            test("helper status, wrong device key, fixed-target grant, expiry and certificate mismatch"){
                check(rpc("status").getJSONArray("targets").getJSONObject(0).getString("id")=="desktop")
                reject(403){rpc("status",value=saved!!.copy(key="0".repeat(64)))}
                reject(403){rpc("wake",JSONObject().put("requestId",java.util.UUID.randomUUID().toString()).put("timestamp",System.currentTimeMillis()).put("target","foreign"))}
                reject(400){rpc("wake",JSONObject().put("requestId",java.util.UUID.randomUUID().toString()).put("timestamp",System.currentTimeMillis()-60000).put("target","desktop"))}
                var denied=false;try{rpc("status",value=saved!!.copy(fingerprint="0".repeat(64)))}catch(_:javax.net.ssl.SSLException){denied=true};check(denied){"Wrong pin accepted"}
            }
            test("real WSS with trusted fixture CA and inner pin, one loopback wake and duplicate receipt"){
                val certBytes=android.util.Base64.decode(options.getString("helperCa"),android.util.Base64.DEFAULT)
                val ca=java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(certBytes.inputStream())
                val keys=java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply{load(null,null);setCertificateEntry("fixture",ca)}
                val factory=javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply{init(keys)}
                val trust=factory.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().single()
                val ssl=javax.net.ssl.SSLContext.getInstance("TLS").apply{init(null,arrayOf(trust),null)}
                val relay={RelayTunnel{okhttp3.OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory,trust).connectTimeout(8,TimeUnit.SECONDS).pingInterval(20,TimeUnit.SECONDS).build()}}
                val remote=saved!!.copy(relayOnly=true)
                check(WakeHelperCall(remote,relay).use{it.request("status")}.getJSONArray("targets").length()==1)
                // Cooldown belongs to the target, including the previous theme's UI wake.
                // Wait in the test instead of weakening the server's real anti-repeat guard.
                Thread.sleep(10200)
                val body=JSONObject().put("requestId",java.util.UUID.randomUUID().toString()).put("timestamp",System.currentTimeMillis()).put("target","desktop")
                val first=WakeHelperCall(remote,relay).use{it.request("wake",body)};check(first.optBoolean("sent"));lastWake=System.currentTimeMillis()
                val duplicate=WakeHelperCall(remote,relay).use{it.request("wake",body)};check(duplicate.optBoolean("duplicate")&&!duplicate.optBoolean("sent"))
            }
            test("per-PC binding, independent local disable and saved-key preservation"){
                val helper=saved!!;WakeHelperStore.bind("a".repeat(64),helper,"desktop");check(WakeHelperStore.bound("a".repeat(64))?.second=="desktop");check(WakeHelperStore.bound("b".repeat(64))==null)
                check(runCatching{WakeHelperStore.bind("b".repeat(64),helper,"desktop")}.isFailure){"Another PC binding accepted"}
                WakeHelperStore.save(helper.copy(enabled=false));check(WakeHelperStore.bound("a".repeat(64))==null);WakeHelperStore.save(helper)
                check(WakeHelperStore.list().first{it.fingerprint==helper.fingerprint}.key==helper.key)
            }
            test("helper screen and actual wake button in light/dark without claiming PC power state"){
                val delay=(lastWake+10200-System.currentTimeMillis()).coerceAtLeast(0);if(delay>0)Thread.sleep(delay.coerceAtMost(10300))
                ui{page=WakeHelperPage(act);act.openUtility(page)};runner.waitForIdleSync()
                val rows=WakeHelperPage::class.java.getDeclaredField("rows").apply{isAccessible=true}.get(page) as View
                ui{(page.root as ScrollView).scrollTo(0,rows.top)};shot("04-helper-controls")
                ui{labels(page.root).first{it.text.toString()=="Отправить сигнал включения"}.performClick()}
                waitFor{var done=false;ui{done=labels(page.root).any{it.text.toString().contains("Запуск ПК не подтверждён")}};done}
                ui{(page.root as ScrollView).scrollTo(0,0)};shot("05-wake-result")
                check(rpc("status").optBoolean("ok"))
            }
            test("self-revocation denies subsequent calls and removes only helper mapping"){
                rpc("unpair");reject(403){rpc("status")};WakeHelperStore.remove(endpoint.fingerprint);saved=null
                check(WakeHelperStore.bound("a".repeat(64))==null)
                check(Prefs.pcs().associate{it.fingerprint to it.key}==mainKeys)
            }
        }catch(e:Throwable){report+="FAIL setup: ${e.javaClass.simpleName}";File(folder,"setup-error.txt").writeText(e.stackTraceToString())}
        finally{
            saved?.let{runCatching{rpc("unpair",value=it)}};restore()
            ui{Hub.disconnect();Prefs.autoConnect=oldAuto;Prefs.themeMode=oldTheme;if(activityCreated)act.finish()}
            File(folder,"report.txt").writeText(report.joinToString("\n"))
            runner.finish(if(report.size==6&&report.none{it.startsWith("FAIL")})Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply{putString("stream",report.joinToString("\n"))})
        }
    }
}
