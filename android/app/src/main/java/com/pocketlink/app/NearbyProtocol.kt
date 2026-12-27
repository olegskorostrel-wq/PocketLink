package com.pocketlink.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest

/** Versioned, bounded protocol independent of the existing PC connection. */
internal object NearbyProtocol {
    const val LIMIT = 8L * 1024 * 1024 * 1024
    private const val MAX_HEADER = 131072 // 128 UTF-8 filenames plus hashes and metadata.
    data class Entry(val id: String, val name: String, val size: Long, val hash: String, val legacyName: String? = null) {
        fun json() = JSONObject().put("id",id).put("name",name).put("size",size).put("hash",hash)
    }
    // Keep the 240-byte wire limit when validating existing transfer IDs and partials.
    fun fileName(raw: String): String = boundedName(raw,240)

    // MediaStore prepends ".pending-<epoch>-" (20 bytes) before publishing.
    // Reserve room under 255 bytes for that prefix and duplicate/MIME suffixes.
    fun downloadName(raw: String): String = boundedName(raw,224)

    /** Never cut a surrogate pair or a short extension. */
    private fun boundedName(raw: String, byteLimit: Int): String {
        val safe = raw.replace('/', '_').replace('\\', '_').filter {
            it >= ' ' && it != '\u007f' && it !in '\u202a'..'\u202e' && it !in '\u2066'..'\u2069'
        }.trim().takeUnless { it.isBlank() || it=="." || it==".." } ?: return "file"
        val dot = safe.lastIndexOf('.')
        val suffix = if (dot>0 && safe.length-dot in 2..17)
            String(safe.substring(dot).toByteArray(),Charsets.UTF_8) else ""
        val base = safe.dropLast(suffix.length)
        val result = StringBuilder()
        var bytes = suffix.toByteArray().size
        var position = 0
        while (position < base.length) {
            val cp = base.codePointAt(position)
            val units = Character.charCount(cp)
            val length = when { cp < 128 -> 1; cp < 2048 -> 2; cp < 65536 -> 3; else -> 4 }
            if (result.length+units+suffix.length>150 || bytes+length>byteLimit) break
            result.appendCodePoint(if (cp in 0xd800..0xdfff) '_'.code else cp)
            bytes += length
            position += units
        }
        // Truncation can leave only dots and spaces even if the original name was valid.
        // Keep the wire name safe and consistent when the receiver normalizes it again.
        val normalized = result.toString().trimEnd()+suffix
        return normalized.takeUnless { it.isBlank() || it=="." || it==".." } ?: "file"
    }

    fun entries(array: JSONArray): List<Entry> {
        require(array.length() in 1..128) { "Нужно от 1 до 128 файлов" }
        val result = (0 until array.length()).map { i ->
            val o=array.getJSONObject(i); val id=o.getString("id"); val hash=o.getString("hash"); val size=o.getLong("size")
            require(id.matches(Regex("[a-f0-9]{32}")) && hash.matches(Regex("[a-f0-9]{64}")) && size in 0..LIMIT)
            val raw=o.getString("name")
            val name=fileName(raw)
            // v1 receivers stored the first 150 UTF-16 units. Old partials must resume with the same id.
            val old=raw.replace('/', '_').replace('\\','_').filter { it >= ' ' && it != '\u007f' }.take(150).ifBlank { "file" }
            Entry(id,name,size,hash,old.takeIf { it!=name })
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
    fun digest(file: File, length: Long = file.length(), active: () -> Boolean = { true }): String =
        file.inputStream().use { digest(it,length,active) }
    fun digest(input: InputStream, length: Long, active: () -> Boolean = { true }): String {
        val hash=MessageDigest.getInstance("SHA-256"); val buffer=ByteArray(65536); var left=length
        while(left>0) { check(active()); val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt()); require(n>0); hash.update(buffer,0,n); left-=n }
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
    /** Only incomplete files in the private inbox, never completed Downloads or unknown metadata. */
    data class Partial(val entry: NearbyProtocol.Entry, val bytes: Long, val modified: Long, val destination: String?)
    private fun partial(metadata: File): Partial? {
        if(!metadata.isFile || metadata.length() !in 1..8192)return null
        return runCatching {
            val obj=JSONObject(metadata.readText())
            if(obj.optBoolean("done"))return null
            val e=NearbyProtocol.entries(JSONArray().put(obj)).single()
            if(metadata.name != e.id+".json")return null
            val data=part(e)
            Partial(e,data.length(),data.lastModified(),obj.optString("uri").takeIf { it.isNotBlank() })
        }.getOrNull()
    }
    @Synchronized fun partials():List<Partial> = directory.listFiles().orEmpty()
        .filter { it.extension=="json" }.mapNotNull(::partial).sortedByDescending { it.modified }

    enum class Destination { ABSENT, PUBLISHED, BLOCKED }
    @Synchronized fun removePartial(item: Partial, clearPending:(String)->Destination):Boolean {
        val entry=item.entry
        if(!entry.id.matches(Regex("[a-f0-9]{32}")) || item!=partial(meta(entry)))return false
        if(item.destination!=null) when(clearPending(item.destination)) {
            Destination.BLOCKED -> return false
            Destination.PUBLISHED -> { complete(entry); return true }
            Destination.ABSENT -> Unit
        }
        val data=part(entry)
        if(data.exists() && !data.delete())return false
        File(directory,entry.id+".json.tmp").delete()
        return meta(entry).delete()
    }
    @Synchronized fun prepare(e: NearbyProtocol.Entry): Long {
        require(e.id.matches(Regex("[a-f0-9]{32}")))
        val metadata=meta(e)
        if(metadata.exists()) {
            val old=JSONObject(metadata.readText())
            require(old.getString("hash")==e.hash && old.getLong("size")==e.size && (old.getString("name")==e.name || old.getString("name")==e.legacyName)) { "Метаданные передачи изменились" }
        } else {
            // Bound completion receipts without touching the received originals in Downloads.
            val records=directory.listFiles().orEmpty().filter{it.extension=="json"}
            val removed=if(records.size<=128)0 else records
                .filter{runCatching{JSONObject(it.readText()).optBoolean("done")}.getOrDefault(false)}
                .sortedByDescending{it.lastModified()}.drop(128).count{it.delete()}
            require(records.size-removed<256) { "Очередь приёма заполнена: очистите незавершённые передачи" }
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
    fun verify(e: NearbyProtocol.Entry, active: () -> Boolean = { true }) {
        require(part(e).length()==e.size && NearbyProtocol.digest(part(e), active=active)==e.hash) { "SHA-256 не совпал. Повторите передачу" }
    }
    fun complete(e: NearbyProtocol.Entry) { mark(e,"done",true); part(e).delete() }
    fun discard(e: NearbyProtocol.Entry) { part(e).delete(); meta(e).delete(); File(directory,e.id+".json.tmp").delete() }
}
