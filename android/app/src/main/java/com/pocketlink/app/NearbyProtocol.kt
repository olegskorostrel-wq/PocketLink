package com.pocketlink.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.Inet4Address
import java.security.MessageDigest

/** Versioned, bounded protocol independent of the existing PC connection. */
internal object NearbyProtocol {
    const val LIMIT = 8L * 1024 * 1024 * 1024
    private const val MAX_HEADER = 131072 // 128 UTF-8 filenames plus hashes and metadata.
    data class Entry(val id: String, val name: String, val size: Long, val hash: String) {
        fun json() = JSONObject().put("id",id).put("name",name).put("size",size).put("hash",hash)
    }
    fun entries(array: JSONArray): List<Entry> {
        require(array.length() in 1..128) { "Нужно от 1 до 128 файлов" }
        val result = (0 until array.length()).map { i ->
            val o=array.getJSONObject(i); val id=o.getString("id"); val hash=o.getString("hash"); val size=o.getLong("size")
            require(id.matches(Regex("[a-f0-9]{32}")) && hash.matches(Regex("[a-f0-9]{64}")) && size in 0..LIMIT)
            val name=o.getString("name").replace('/', '_').replace('\\','_').filter { it >= ' ' && it != '\u007f' }.take(150).ifBlank { "file" }
            Entry(id,name,size,hash)
        }
        require(result.map{it.id}.distinct().size==result.size && result.sumOf{it.size} <= LIMIT)
        return result
    }
    fun write(out: DataOutputStream, value: JSONObject) {
        val bytes=value.toString().toByteArray(Charsets.UTF_8); require(bytes.size in 1..MAX_HEADER)
        out.writeInt(bytes.size); out.write(bytes); out.flush()
    }
    fun read(input: DataInputStream): JSONObject {
        val size=input.readInt(); require(size in 1..MAX_HEADER) { "Повреждённое сообщение" }
        return JSONObject(String(ByteArray(size).also{input.readFully(it)},Charsets.UTF_8))
    }
    fun digest(file: File, length: Long = file.length()): String = file.inputStream().use { digest(it,length) }
    fun digest(input: InputStream, length: Long): String {
        val hash=MessageDigest.getInstance("SHA-256"); val buffer=ByteArray(65536); var left=length
        while(left>0) { val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt()); require(n>0); hash.update(buffer,0,n); left-=n }
        return hash.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    fun privateHost(host: String): Boolean {
        val parts=host.split('.'); if(parts.size!=4 || parts.any{it.toIntOrNull() !in 0..255}) return false
        val a=parts.map{it.toInt()}; return a[0]==10 || a[0]==192 && a[1]==168 || a[0]==172 && a[1] in 16..31
    }
}

/** Private staging with immutable metadata, checksums and durable publication receipts. */
internal class NearbyInbox(private val directory: File) {
    init { directory.mkdirs() }
    private fun meta(e: NearbyProtocol.Entry)=File(directory,e.id+".json")
    fun part(e: NearbyProtocol.Entry)=File(directory,e.id+".part")
    @Synchronized fun prepare(e: NearbyProtocol.Entry): Long {
        require(e.id.matches(Regex("[a-f0-9]{32}")))
        val metadata=meta(e)
        if(metadata.exists()) {
            val old=JSONObject(metadata.readText())
            require(old.getString("hash")==e.hash && old.getLong("size")==e.size && old.getString("name")==e.name) { "Метаданные передачи изменились" }
        } else {
            // Bound completion receipts without touching the received originals in Downloads.
            directory.listFiles().orEmpty().filter{it.extension=="json" && runCatching{JSONObject(it.readText()).optBoolean("done")}.getOrDefault(false)}
                .sortedByDescending{it.lastModified()}.drop(128).forEach{it.delete()}
            require(directory.listFiles().orEmpty().count{it.extension=="json"}<256) { "Очередь приёма заполнена: очистите незавершённые передачи" }
            val pending=File(directory,e.id+".json.tmp"); pending.writeText(e.json().toString()); check(pending.renameTo(metadata))
        }
        if(done(e)) return e.size
        val file=part(e); if(file.length()>e.size) file.delete()
        require(directory.usableSpace > e.size-file.length()+16L*1024*1024) { "Недостаточно места на телефоне" }
        return file.length()
    }
    fun done(e: NearbyProtocol.Entry) = meta(e).exists() && JSONObject(meta(e).readText()).optBoolean("done")
    fun mark(e: NearbyProtocol.Entry, key: String, value: Any) {
        val o=JSONObject(meta(e).readText()).put(key,value); val pending=File(directory,e.id+".json.tmp")
        FileOutputStream(pending).use{it.write(o.toString().toByteArray());it.fd.sync()}; check(pending.renameTo(meta(e)))
    }
    fun savedUri(e: NearbyProtocol.Entry): String? = JSONObject(meta(e).readText()).optString("uri").takeIf{it.isNotBlank()}
    fun verify(e: NearbyProtocol.Entry) {
        require(part(e).length()==e.size && NearbyProtocol.digest(part(e))==e.hash) { "SHA-256 не совпал. Повторите передачу" }
    }
    fun complete(e: NearbyProtocol.Entry) { mark(e,"done",true); part(e).delete() }
    fun discard(e: NearbyProtocol.Entry) { part(e).delete(); meta(e).delete(); File(directory,e.id+".json.tmp").delete() }
}
