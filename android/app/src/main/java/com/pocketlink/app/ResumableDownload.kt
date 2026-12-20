package com.pocketlink.app

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.Executors

/** The socket thread writes bounded chunks. Slow MediaStore writes and hashing never block heartbeats. */
internal class ResumableDownload(
    private val context: Context,
    fingerprint: String,
    private val send: (JSONObject) -> Unit,
    private val update: (Transfer) -> Unit,
    private val availableBytes: (File) -> Long = { it.usableSpace },
    private val destination: (Context, String) -> IncomingTarget? = IncomingStorage::open
) : Closeable {
    private companion object {
        // Serialize final publication with reopening a partial file after a reconnect.
        val storage = Executors.newSingleThreadExecutor { Thread(it,"pl-download").apply { isDaemon=true } }
        // The PC can repeat download.begin if the final ACK was lost. Keep only opaque IDs.
        val completed = linkedMapOf<String,Pair<String,Long>>()
        val validId = Regex("[0-9a-f]{32}")
        val validHash = Regex("[0-9a-f]{64}")
    }

    private val directory = File(context.filesDir, "downloads/$fingerprint").apply { mkdirs() }
    private val receipts = DownloadReceipts(directory)
    private inner class Job(val id: String, val transfer: Transfer, val hash: String) {
        val partial = File(directory, "$id.part")
        val metadata = File(directory, "$id.json")
        var file: RandomAccessFile? = null
        var lastUpdate = 0L
        @Volatile var cancelled = false
        fun dispose() { runCatching { file?.close() }; file = null }
        fun discard() { partial.delete(); metadata.delete() }
    }
    private val jobs = linkedMapOf<String,Job>()
    private var closed = false
    private var scheduled = false
    private var pruned = false

    @Synchronized fun message(message: JSONObject) {
        val id = message.optString("id")
        if (closed || !validId.matches(id)) return
        when (message.optString("t")) {
            "download.begin" -> {
                if (jobs.containsKey(id)) return
                val size = message.optLong("size", -1)
                val hash = message.optString("hash")
                if (size !in 0L..8L*1024*1024*1024 || !validHash.matches(hash) || jobs.size >= 32) {
                    reply("download.cancel",id)
                    return
                }
                val name = message.optString("name").replace('/', '_').replace('\\', '_').take(150).ifEmpty { "file" }
                val t = Transfer("d$id",true,name,size).apply { state = "waiting" }
                jobs[id] = Job(id,t,hash)
                update(t)
                schedule()
            }
            "download.error" -> {
                val job = jobs[id] ?: return
                if (job.file != null || job.transfer.state == "waiting")
                    end(job,"failed","ПК прервал передачу. Проверьте исходный файл и запросите его заново.")
            }
            "download.finish" -> {
                val job = jobs[id] ?: return
                if (job.file == null) return
                job.dispose()
                job.transfer.state = "verifying"
                update(job.transfer)
                storage.execute { finish(job) }
            }
        }
    }

    private fun reply(type:String, id:String) {
        if (!closed) send(JSONObject().put("t",type).put("id",id))
    }

    // Windows can queue 32 files. Keep only eight open and acknowledge the rest as slots free up.
    @Synchronized private fun schedule() {
        if (scheduled || closed) return
        scheduled = true
        storage.execute {
            if (!pruned) {
                val current = synchronized(this) { jobs.keys.toSet() }
                runCatching { receipts.pruneAbandoned(current) }
                pruned = true
            }
            synchronized(this) {
                scheduled = false
                if (closed) return@synchronized
                val free = 8 - jobs.values.count { it.transfer.state != "waiting" }
                val next = jobs.values.filter { it.transfer.state == "waiting" }.take(free.coerceAtLeast(0))
                for (job in next) {
                    val result = receipts.read(job.id,job.hash,job.transfer.size)
                        ?: if (completed[job.partial.path] == (job.hash to job.transfer.size)) "done" else null
                    if (result != null) {
                        end(job,result,replayed=true)
                        continue
                    }
                    try { open(job) }
                    catch (_:Exception) { end(job,"failed","Не удалось начать загрузку. Проверьте память устройства и запросите файл заново.") }
                }
            }
        }
    }

    private fun open(job:Job) {
        val t = job.transfer
        val old = runCatching { JSONObject(job.metadata.readText()) }.getOrNull()
        val file = RandomAccessFile(job.partial,"rw")
        job.file = file
        if (old?.optString("hash") != job.hash || old.optLong("size") != t.size || file.length() > t.size)
            file.setLength(0)
        // A single worker copies verified partials to MediaStore, one at a time.
        // Leave room for the largest temporary copy on shared emulated storage.
        val open = jobs.values.filter { it !== job && it.file != null }
        val outstanding = open.sumOf { it.transfer.size - it.transfer.done }
        val publish = if (android.os.Environment.isExternalStorageEmulated())
            maxOf(t.size, open.maxOfOrNull { it.transfer.size } ?: 0L) else 0L
        if (t.size - file.length() + outstanding + publish > availableBytes(directory)) {
            end(job,"failed","На устройстве не хватает места для загрузки и проверки. Освободите место и запросите файл заново.")
            return
        }
        job.metadata.writeText(JSONObject().put("name",t.name).put("size",t.size).put("hash",job.hash).toString())
        file.seek(file.length())
        t.done = file.length()
        t.state = "active"
        update(t)
        send(JSONObject().put("t","download.offset").put("id",job.id).put("offset",t.done))
    }

    @Synchronized fun chunk(bytes:ByteArray) {
        if (closed || bytes.size <= 32) return
        val job = jobs[String(bytes,0,32,Charsets.US_ASCII)] ?: return
        val file = job.file ?: return
        val t = job.transfer
        if (t.done + bytes.size - 32 > t.size) {
            end(job,"failed","Размер данных не совпадает. Запросите файл заново")
            return
        }
        try {
            file.write(bytes,32,bytes.size-32)
            t.done += bytes.size-32
            val now = SystemClock.elapsedRealtime()
            if (now-job.lastUpdate >= 200) { job.lastUpdate=now; update(t) }
        } catch (_:Exception) { end(job,"failed","Не удалось записать файл. Проверьте память устройства и запросите файл заново.") }
    }

    private fun finish(job:Job) {
        val power = TransferPower.acquire()
        var success = false
        var error = "Не удалось сохранить файл. Проверьте память устройства и запросите файл заново."
        try {
            if (job.cancelled) return
            val t = job.transfer
            val target = destination(context,t.name) ?: return
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                target.stream.use { output ->
                    job.partial.inputStream().use { input ->
                        val buffer = ByteArray(65536)
                        while (!job.cancelled) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            digest.update(buffer,0,n)
                            output.write(buffer,0,n)
                        }
                    }
                }
                if (job.cancelled) return
                val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                if (job.partial.length() != t.size || actual != job.hash) {
                    error = "Проверка SHA-256 не пройдена. Запросите файл заново"
                    return
                }
                synchronized(this) {
                    if (job.cancelled) return
                    t.state = "publishing"
                }
                target.finish(true)
                success = true
                // Persist only after the destination has committed. A receipt failure
                // must never turn a published download into a failed transfer.
                runCatching { receipts.remember(job.id,job.hash,t.size,"done") }
                completed[job.partial.path] = job.hash to t.size
                if (completed.size > 128) completed.remove(completed.keys.first())
            } finally { if (!success) target.finish(false) }
        } catch (_:Exception) {
            // Report storage failure to this transfer only. Keep the TLS session alive.
        } finally {
            TransferPower.release(power)
            val state = if (success) "done" else if (job.cancelled) "cancelled" else "failed"
            end(job,state,if (state=="failed") error else "")
        }
    }

    @Synchronized private fun end(job:Job, state:String, reason:String="", replayed:Boolean=false) {
        if (!jobs.remove(job.id,job)) return
        job.dispose()
        // A re-offer can be cancelled while the previous connection is still saving this ID.
        if (job.transfer.state == "waiting" || state == "cancelled") {
            storage.execute {
                if (!replayed && state == "cancelled")
                    runCatching { receipts.remember(job.id,job.hash,job.transfer.size,state) }
                job.discard()
            }
        } else job.discard()
        if (state == "done") job.transfer.done = job.transfer.size
        job.transfer.detail = reason
        job.transfer.state = state
        update(job.transfer)
        reply(if (state=="done") "download.complete" else "download.cancel",job.id)
        schedule()
    }

    @Synchronized fun cancel(id:String) {
        val job = jobs[id] ?: return
        if (job.transfer.state == "publishing") return
        job.cancelled = true
        if (job.transfer.state != "verifying") end(job,"cancelled")
    }

    @Synchronized override fun close() {
        closed = true
        for (job in jobs.values.toList()) {
            // All bytes are already local. Serialize publication ahead of a possible re-offer.
            if (job.transfer.state in listOf("verifying","publishing")) continue
            job.dispose()
            jobs.remove(job.id)
            job.transfer.state = "failed"
            update(job.transfer)
        }
    }
}
