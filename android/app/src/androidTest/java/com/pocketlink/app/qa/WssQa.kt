package com.pocketlink.app.qa

import android.app.*
import android.content.*
import android.os.Bundle
import android.util.Base64
import com.pocketlink.app.*
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

/** Local WSS integration, ephemeral certificate trust exists only in this test APK. */
object WssQa {
    internal fun testTunnel(fixture:JSONObject):RelayTunnel{
        val trust=object:X509TrustManager{
            override fun getAcceptedIssuers():Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain:Array<out X509Certificate>,authType:String){throw java.security.cert.CertificateException()}
            override fun checkServerTrusted(chain:Array<out X509Certificate>,authType:String){
                val cert=chain.firstOrNull()?:throw java.security.cert.CertificateException();cert.checkValidity()
                val actual=MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(""){"%02x".format(it.toInt()and 255)}
                if(actual!=fixture.getString("certificateHash"))throw java.security.cert.CertificateException()
            }
        }
        val tls=SSLContext.getInstance("TLS").apply{init(null,arrayOf(trust),null)}
        return RelayTunnel{OkHttpClient.Builder().sslSocketFactory(tls.socketFactory,trust).connectTimeout(8,TimeUnit.SECONDS).pingInterval(20,TimeUnit.SECONDS).build()}
    }

    fun run(runner:Instrumentation,options:Bundle){
        val ctx=runner.targetContext;Hub.init(ctx)
        val fixture=JSONObject(File(options.getString("fixture")?:error("No QA fixture")).readText())
        val folder=File(ctx.getExternalFilesDir(null),"wss-qa").apply{mkdirs()};val report=mutableListOf<String>()
        val media = options.getString("mediaFixture")=="true"
        if (media) {
            check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic"))
            if (Prefs.pcByHost("127.0.0.1")==null) {
                val pairActivity=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                try {
                    Hub.connect("127.0.0.1",fixture.getString("qaPairing"))
                    val until=System.currentTimeMillis()+18000
                    while(Hub.state!=Hub.State.ONLINE){check(System.currentTimeMillis()<until){"QA pairing timeout"};Thread.sleep(100)}
                } finally { runner.runOnMainSync{Hub.disconnect();pairActivity.finish()} }
                runner.waitForIdleSync()
            }
        }
        val screenFrames=java.util.concurrent.atomic.AtomicInteger()
        val pc=Prefs.pcByHost("127.0.0.1")?:error("Dedicated QA pairing missing")
        val original=Prefs.relayFor(pc.fingerprint)
        val wrongPin=if(pc.fingerprint.startsWith("0"))"1".repeat(64)else"0".repeat(64)
        val originalWrong=Prefs.relayFor(wrongPin)
        val originalAuto=Prefs.autoConnect;val pairs=Prefs.pcs().map{listOf(it.host,it.key,it.fingerprint)}
        val messages=LinkedBlockingQueue<JSONObject>();val outcomes=LinkedBlockingQueue<String>();var connection:PcConnection?=null
        var breakTransfer=false;var interrupted=false;var resumedOffset=0L
        fun ui(action:()->Unit)=runner.runOnMainSync(action)
        fun waitFor(label:String,seconds:Int=25,predicate:()->Boolean){val until=System.currentTimeMillis()+seconds*1000;while(!predicate()){check(System.currentTimeMillis()<until&&!outcomes.any{it.startsWith("closed:")||it=="transfer:failed"}){"$label; final outcomes=$outcomes"};Thread.sleep(100)}}
        fun test(name:String,action:()->Unit){if(options.getString("fileOnly")=="true"&&!name.startsWith("actual Android")&&!name.startsWith("8 MiB")&&!name.startsWith("Media fixture"))return;try{action();report+="PASS $name"}catch(e:Throwable){report+="FAIL $name: ${e.javaClass.simpleName}: ${e.message?.replace(fixture.getString("token"),"[credential]")?.take(240)}"};File(folder,"report.txt").writeText(report.joinToString("\n"));runner.sendStatus(0,Bundle().apply{putString("stream",report.last()+"\n")})}
        val act=runner.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun makeTunnel()=testTunnel(fixture)
        fun connect(pin:String=pc.fingerprint,key:ByteArray=Base64.decode(pc.key,Base64.NO_WRAP),token:String=fixture.getString("token")):PcConnection{
            connection?.disconnect();Thread.sleep(3500);messages.clear();outcomes.clear()
            Prefs.setRelayFor(pc.fingerprint,Prefs.PcRelay(fixture.getString("url"),fixture.getString("room"),token,true,true))
            if(pin!=pc.fingerprint)Prefs.setRelayFor(pin,Prefs.PcRelay(fixture.getString("url"),fixture.getString("room"),token,true,true))
            val listener=object:PcConnection.Listener{
                override fun onConnected(host:String){outcomes.offer("online")}
                override fun onDisconnected(reason:String){
                    val tunnel=connection?.let{PcConnection::class.java.getDeclaredField("tunnel").apply{isAccessible=true}.get(it)}
                    val failure=tunnel?.let{RelayTunnel::class.java.getDeclaredField("failure").apply{isAccessible=true}.get(it)}
                    outcomes.offer("closed:"+(failure?:reason))
                }
                override fun onAuthFailed(reason:Int){outcomes.offer("auth")}
                override fun onClipboard(text:String){}
                override fun onJson(msg:JSONObject){messages.offer(msg)}
                override fun onScreen(jpeg:ByteArray){
                    if (media && android.graphics.BitmapFactory.decodeByteArray(jpeg,0,jpeg.size)?.also{it.recycle()}!=null)
                        screenFrames.incrementAndGet()
                }
                override fun openIncomingFile(name:String,size:Long):IncomingTarget?=null
                override fun onTransfer(t:Transfer){
                    if(t.done>0&&t.done<t.size){resumedOffset=maxOf(resumedOffset,t.done);if(t.done>=512*1024&&breakTransfer&&!interrupted){interrupted=true;connection?.invalidate("QA stream loss")}}
                    if(t.state in listOf("done","failed","cancelled"))outcomes.offer("transfer:"+t.state)
                }
            }
            return PcConnection(listener,::makeTunnel).also{connection=it;it.connect(pc.host,Proto.AUTH_KEY,key,Prefs.deviceId,Prefs.deviceName,pin)}
        }
        fun reply(request:JSONObject,type:String):JSONObject{
            messages.clear();connection!!.sendJson(request);val until=System.currentTimeMillis()+20000
            while(System.currentTimeMillis()<until){val msg=messages.poll(1,TimeUnit.SECONDS)?:continue;if(msg.optString("t")==type)return msg};error("No reply")
        }
        try{
            ui{Prefs.autoConnect=false;Hub.disconnect()};Thread.sleep(500)
            test("shipping transport rejects untrusted outer WSS certificate"){
                val rejected=runCatching{RelayTunnel().connect(fixture.getString("url"),fixture.getString("room"),fixture.getString("token"))}.isFailure;check(rejected)
            }
            test("actual Android WSS relay and Windows connector authenticate inner pinned TLS"){
                connect();check(outcomes.poll(25,TimeUnit.SECONDS)=="online");check(connection!!.viaRelay)
                check(!reply(JSONObject().put("t","desktop.get"),"desktop.state").has("error"))
                reply(JSONObject().put("t","fs.list"),"fs.list")
            }
            test("relay does not bypass wrong PC certificate pin"){
                connect(pin=wrongPin);check(outcomes.poll(25,TimeUnit.SECONDS)?.startsWith("closed:")==true);check(!connection!!.isConnected)
            }
            test("relay does not bypass revoked or wrong device key"){
                connect(key=ByteArray(32){7});check(outcomes.poll(25,TimeUnit.SECONDS)=="auth");check(!connection!!.isConnected)
            }
            test("relay refuses wrong room credential"){
                connect(token=if(fixture.getString("token").startsWith("0"))"1".repeat(64)else"0".repeat(64));check(outcomes.poll(25,TimeUnit.SECONDS)?.startsWith("closed:")==true)
            }
            test("fresh relay session recovers and persistent automation replay is denied"){
                connect();check(outcomes.poll(25,TimeUnit.SECONDS)=="online")
                val command=JSONObject().put("t","automation.run").put("actionId","qa-auto").put("requestId",UUID.randomUUID().toString()).put("timestamp",System.currentTimeMillis())
                check(reply(command,"automation.result").optBoolean("ok"));check(!reply(command,"automation.result").optBoolean("ok"))
            }
            if (media) test("Media fixture: encrypted screen, reverse camera JPEG and control response") {
                val c=connection!!
                check(c.viaRelay)
                val frame=android.graphics.Bitmap.createBitmap(640,480,android.graphics.Bitmap.Config.ARGB_8888)
                frame.eraseColor(0xff5084bc.toInt())
                val bytes=java.io.ByteArrayOutputStream().also{frame.compress(android.graphics.Bitmap.CompressFormat.JPEG,75,it)}.toByteArray()
                frame.recycle()
                check(reply(JSONObject().put("t","camera.prepare"),"webcam.state").getBoolean("ready"))
                try {
                    reply(JSONObject().put("t","screen.start").put("w",960).put("fps",10).put("q",60)
                        .put("budgetKiB",InternetPolicy.current.screenKiB),"screen.info")
                    repeat(10){c.sendCamera(bytes,0,false);Thread.sleep(110)}
                    val received=reply(JSONObject().put("t","qa.camera.stats"),"qa.camera.stats")
                    check(received.getLong("frames")>0 && received.getInt("width")==640 && received.getInt("height")==480)
                    waitFor("Screen did not arrive",8){screenFrames.get()>=2}
                    check(c.isConnected)
                }finally{c.sendJson(JSONObject().put("t","screen.stop"));c.sendJson(JSONObject().put("t","camera.stop"))}
            }
            test("8 MiB resumable file crosses WSS interruption with SHA-256 integrity"){
                val bytes=ByteArray(8*1024*1024){(it%251).toByte()};val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt()and 255)}
                val id=UUID.randomUUID().toString().replace("-","");val name="QA WSS $id.bin";breakTransfer=true;interrupted=false;resumedOffset=0
                outcomes.clear();connection!!.upload(id,name,bytes.size.toLong(),hash){object:java.io.ByteArrayInputStream(bytes){override fun read(b:ByteArray,off:Int,len:Int):Int{Thread.sleep(5);return super.read(b,off,len)}}};waitFor("No interruption",30){interrupted};waitFor("Not disconnected"){!connection!!.isConnected}
                breakTransfer=false;connect();check(outcomes.poll(25,TimeUnit.SECONDS)=="online")
                var actualSkipped=0L
                connection!!.upload(id,name,bytes.size.toLong(),hash){object:java.io.ByteArrayInputStream(bytes){override fun skip(n:Long):Long=super.skip(n).also{actualSkipped+=it}}}
                waitFor("Upload incomplete; outcomes=$outcomes",60){outcomes.contains("transfer:done")};check(actualSkipped>0&&actualSkipped<bytes.size){"Resume skipped $actualSkipped bytes"}
                File(folder,"file.json").writeText(JSONObject().put("name",name).put("size",bytes.size).put("sha256",hash).toString())
            }
            test("relay test leaves saved PC identities and keys unchanged"){
                check(Prefs.pcs().map{listOf(it.host,it.key,it.fingerprint)}==pairs)
            }
        }finally{
            connection?.disconnect();Prefs.setRelayFor(pc.fingerprint,original);Prefs.setRelayFor(wrongPin,originalWrong);Prefs.autoConnect=originalAuto;ui{act.finish()}
        }
        File(folder,"report.txt").writeText(report.joinToString("\n")+"\nLocal loopback WSS with test-only exact outer certificate pin; actual inner PC pin/proof unchanged. No mobile network, NAT, VPN or physical Wi-Fi speed tested.\n")
        runner.finish(if(report.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,Bundle().apply{putString("stream",report.joinToString("\n"))})
    }
}
