package com.pocketlink.app

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

internal class WakeHelperError(val status:Int,message:String):IOException(message)
internal class WakeHelperCall(private val endpoint:WakeEndpoint,private val relayFactory:()->RelayTunnel={RelayTunnel()}):Closeable {
    private val closed=AtomicBoolean(false)
    @Volatile private var socket:Socket?=null
    @Volatile private var tunnel:RelayTunnel?=null
    private var sent=false
    fun request(action:String,body:JSONObject=JSONObject()):JSONObject {
        require(action in listOf("pair","status","wake","unpair"));endpoint.validate();check(!closed.get())
        require(action=="pair"||endpoint.key.matches(Regex("[a-f0-9]{64}"))){"Нет ключа помощника"}
        active.compute(endpoint.fingerprint){_,calls->(calls?:java.util.concurrent.CopyOnWriteArraySet()).also{it.add(this)}}
        val watchdog=Runnable{cancel()};Hub.main.postDelayed(watchdog,25000)
        try{
            val secure=open();if(closed.get())throw IOException("Запрос отменён")
            val payload=body.toString().toByteArray(Charsets.UTF_8);require(payload.size<=8192)
            val auth=if(action=="pair")"" else "Authorization: Bearer ${endpoint.key}\r\nX-PocketLink-Device: ${Prefs.deviceId}\r\n"
            val headers="POST /v1/$action HTTP/1.1\r\nHost: ${endpoint.host}:${endpoint.port}\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n$auth\r\n"
            sent=true;secure.getOutputStream().apply{write(headers.toByteArray(Charsets.US_ASCII));write(payload);flush()}
            val input=DataInputStream(secure.getInputStream());val header=ByteArrayOutputStream();var marker=0
            while(marker!=0x0d0a0d0a){val byte=input.read();if(byte<0)throw IOException("Помощник закрыл соединение без ответа");header.write(byte);if(header.size()>8192)throw IOException("Ответ помощника слишком большой");marker=(marker shl 8)or byte}
            val lines=header.toString("US-ASCII").split("\r\n");val status=Regex("HTTP/1\\.[01] ([0-9]{3}) .*").matchEntire(lines[0])?.groupValues?.get(1)?.toInt()?:throw IOException("Неверный HTTP-ответ помощника")
            val fields=lines.drop(1).filter{it.contains(':')}.associate{it.substringBefore(':').lowercase() to it.substringAfter(':').trim()}
            val length=fields["content-length"]?.toIntOrNull()?:throw IOException("Неизвестный размер ответа");if(length !in 0..32768||fields.containsKey("transfer-encoding")||fields.containsKey("content-encoding")||fields["content-type"]?.startsWith("application/json")!=true)throw IOException("Неподдерживаемый ответ помощника")
            val bytes=ByteArray(length);input.readFully(bytes);val reply=JSONObject(String(bytes,Charsets.UTF_8))
            if(status!=200||!reply.optBoolean("ok"))throw WakeHelperError(status,reply.optString("message","Помощник отклонил запрос").take(500))
            return reply
        }finally{Hub.main.removeCallbacks(watchdog);active.computeIfPresent(endpoint.fingerprint){_,calls->calls.remove(this);calls.takeIf{it.isNotEmpty()}};close()}
    }
    private fun open():Socket {
        var localError:Exception?=null
        if(!endpoint.relayOnly&&(LocalNetwork.hasLocalRoute(endpoint.host)||!endpoint.relayEnabled)){
            try{
                val raw=LocalNetwork.socket(endpoint.host);socket=raw;raw.soTimeout=5000;raw.tcpNoDelay=true;raw.connect(InetSocketAddress(endpoint.host,endpoint.port),2500)
                return PinnedTls.connect(raw,endpoint.host,endpoint.fingerprint).also{it.soTimeout=6000;socket=it}
            }catch(e:Exception){localError=e;socket?.let{runCatching{it.close()}};socket=null;if(closed.get())throw IOException("Запрос отменён");if(e is javax.net.ssl.SSLException||e is java.security.cert.CertificateException)throw e}
        }
        if(!endpoint.relayEnabled)throw localError?:IOException("Сервер не находится в этой сети. Для доступа вне дома настройте WSS-посредника")
        if(sent||closed.get())throw IOException("Запрос отменён; повторное выполнение не отправлялось")
        val relay=relayFactory();tunnel=relay
        val raw=relay.connect(endpoint.relayUrl,endpoint.room,endpoint.relayToken);socket=raw;raw.soTimeout=5000
        return PinnedTls.connect(raw,endpoint.host,endpoint.fingerprint).also{it.soTimeout=6000;socket=it}
    }
    fun cancel(){if(closed.compareAndSet(false,true))kotlin.concurrent.thread(name="pl-helper-close",isDaemon=true){release()}}
    private fun release(){runCatching{socket?.close()};socket=null;runCatching{tunnel?.close()};tunnel=null}
    override fun close(){closed.set(true);release()}
    companion object {
        private val active=java.util.concurrent.ConcurrentHashMap<String,java.util.concurrent.CopyOnWriteArraySet<WakeHelperCall>>()
        fun cancelFor(fingerprint:String){active[fingerprint]?.forEach{it.cancel()}}
        fun explain(error:Exception):String=when(error){
            is WakeHelperError->error.message?:"Помощник отклонил запрос"
            is javax.net.ssl.SSLException,is java.security.cert.CertificateException->"Сертификат сервера включения не подтверждён. Проверьте дату и время; при смене сервера получите новый QR у владельца"
            is java.net.SocketTimeoutException->"Помощник не ответил вовремя. Проверьте сервер, локальную сеть и WSS-адрес"
            is java.net.ConnectException->"Не удалось подключиться к помощнику. Проверьте, запущена ли служба, её адрес и разрешён ли доступ из локальной сети"
            is java.net.UnknownHostException->"Не удалось найти адрес посредника. Проверьте WSS-адрес и доступ к сети"
            is org.json.JSONException->"Помощник вернул неверный JSON. Секреты из ответа не отображаются"
            is IllegalArgumentException->"Проверьте код, IPv4-адрес, порт и настройки WSS-посредника"
            else->"Не удалось связаться с сервером включения: "+(error.message?:error.javaClass.simpleName).take(180)
        }
    }
}
