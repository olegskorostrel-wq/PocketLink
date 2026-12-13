package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.pocketlink.app.PcConnection
import java.io.File
import java.io.OutputStream
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object MicrophoneSenderQa {
    fun run(runner:Instrumentation){
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.FINGERPRINT.contains("generic"))
        val report=mutableListOf<String>()
        fun test(total:Int,expected:List<Int>){
            val entered=CountDownLatch(1);val release=CountDownLatch(1);val received=java.util.Collections.synchronizedList(mutableListOf<Int>())
            val listener=Proxy.newProxyInstance(PcConnection.Listener::class.java.classLoader,arrayOf(PcConnection.Listener::class.java)){_,_,_->null} as PcConnection.Listener
            val connection=PcConnection(listener)
            val output=object:OutputStream(){
                override fun write(value:Int)=error("Unexpected scalar write")
                override fun write(bytes:ByteArray){
                    if(received.isEmpty()){entered.countDown();check(release.await(5,TimeUnit.SECONDS))}
                    check(bytes.size==1925);received.add(bytes[5].toInt())
                }
            }
            PcConnection::class.java.getDeclaredField("out").apply{isAccessible=true;set(connection,output)}
            PcConnection::class.java.getDeclaredField("isConnected").apply{isAccessible=true;setBoolean(connection,true)}
            try{
                connection.sendMicrophone(ByteArray(1920){1});check(entered.await(5,TimeUnit.SECONDS))
                for(value in 2..total)connection.sendMicrophone(ByteArray(1920){value.toByte()})
                release.countDown();val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
                while(received.size<expected.size&&System.nanoTime()<end)Thread.sleep(10)
                check(received.toList()==expected){"Wrong microphone backlog: $received"}
                report+="PASS blocked TLS writer: $total packets -> $expected; bounded voice backlog, no audio device or network"
            }finally{release.countDown();connection.disconnect()}
        }
        try{test(3,listOf(1,2,3));test(10,listOf(1,8,9,10))}catch(e:Throwable){report+="FAIL ${e.javaClass.simpleName}: ${e.message}"}
        val folder=File(runner.targetContext.getExternalFilesDir(null),"microphone-sender-qa").apply{mkdirs()}
        File(folder,"report.txt").writeText(report.joinToString("\n"))
        runner.finish(if(report.size==2&&report.none{it.startsWith("FAIL")})Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply{putString("stream",report.joinToString("\n"))})
    }
}
