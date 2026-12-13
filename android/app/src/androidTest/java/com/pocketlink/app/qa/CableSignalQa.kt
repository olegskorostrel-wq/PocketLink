package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.pocketlink.app.*
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sin

object CableSignalQa {
    fun run(runner: Instrumentation, options: Bundle) {
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic"))
        Hub.init(runner.targetContext)
        val replies=LinkedBlockingQueue<JSONObject>()
        val observer=object:Hub.Observer {
            override fun onHub(ev:String,data:Any?) { if(ev=="json"&&data is JSONObject)replies.offer(data) }
        }
        var result=""
        try {
            runner.runOnMainSync {
                Hub.observe(observer)
                Hub.connect("127.0.0.1",if(Prefs.pcByHost("127.0.0.1")?.key!=null)null else options.getString("pairing"))
            }
            val until=android.os.SystemClock.elapsedRealtime()+8000
            while(Hub.state!=Hub.State.ONLINE&&android.os.SystemClock.elapsedRealtime()<until)Thread.sleep(50)
            check(Hub.state==Hub.State.ONLINE)
            fun receive(type:String):JSONObject {
                val deadline=android.os.SystemClock.elapsedRealtime()+5000
                while(android.os.SystemClock.elapsedRealtime()<deadline){
                    val value=replies.poll(300,TimeUnit.MILLISECONDS)
                    if(value?.optString("t")==type)return value
                }
                error("No reply: "+type)
            }
            runner.runOnMainSync { Hub.send("microphone.devices") }
            val devices=receive("microphone.devices").getJSONArray("items")
            check((0 until devices.length()).any{devices.getJSONObject(it).optBoolean("recommended")}){"VB-CABLE unavailable"}
            runner.runOnMainSync { Hub.send("microphone.start") }
            val ready=receive("microphone.ready")
            check(ready.optBoolean("ok")){ready.optString("message")}
            val connection=checkNotNull(Hub.conn)
            val tone=ByteBuffer.allocate(1920).order(ByteOrder.LITTLE_ENDIAN).apply {
                for(i in 0 until 960)putShort((8192*sin(2*Math.PI*i/48)).toInt().toShort())
            }.array()
            val start=android.os.SystemClock.elapsedRealtime()
            for(i in 0 until 200){
                val delay=start+i*20-android.os.SystemClock.elapsedRealtime()
                if(delay>0)Thread.sleep(delay)
                connection.sendMicrophone(tone)
            }
            Thread.sleep(400)
            result="PASS Android sent 4 seconds of 1 kHz PCM at 48 kHz / 16-bit mono through the normal microphone connection"
        }catch(e:Throwable){result="FAIL "+e.message}
        finally{runner.runOnMainSync { Hub.send("microphone.stop");Hub.unobserve(observer);Hub.disconnect() }}
        runner.finish(if(result.startsWith("PASS"))Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply{putString("stream",result+"\n")})
    }
}
