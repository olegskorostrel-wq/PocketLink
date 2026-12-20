package com.pocketlink.app

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Accessed only from ResumableDownload's serial storage worker. The parent
 * directory is already scoped to a verified PC certificate. Store no filenames
 * or file contents. A lost ACK must not cause another MediaStore insertion.
 */
internal class DownloadReceipts(private val directory: File) {
    private val idPattern = Regex("[0-9a-f]{32}")
    private val recordPattern = Regex("[0-9a-f]{32}\\.ack")
    private val retention = 7L * 24 * 60 * 60 * 1000
    private var writes = 0

    // A disconnected PC may drop an expired offer and never send a cancel.
    // These are private transfer fragments, never the published Downloads copy.
    fun pruneAbandoned(exclude: Set<String>) {
        val cutoff = System.currentTimeMillis() - retention
        val files = directory.listFiles().orEmpty()
        for (file in files) {
            val id = file.name.substringBefore('.')
            if (!idPattern.matches(id) || id in exclude || !file.isFile || file.lastModified() >= cutoff) continue
            when (file.name.substringAfter('.')) {
                "ack", "ack.tmp" -> file.delete()
                "part", "json" -> {
                    val other = File(directory, id + if (file.extension == "part") ".json" else ".part")
                    if (!other.exists() || other.lastModified() < cutoff) file.delete()
                }
            }
        }
    }

    fun read(id: String, hash: String, size: Long): String? {
        if (!idPattern.matches(id)) return null
        val file = File(directory, "$id.ack")
        if (!file.isFile || file.length() !in 1L..128L ||
            file.lastModified() < System.currentTimeMillis() - retention) return null
        return when (runCatching { file.readText() }.getOrNull()) {
            "done:$size:$hash" -> "done"
            "cancelled:$size:$hash" -> "cancelled"
            else -> null
        }
    }

    fun remember(id: String, hash: String, size: Long, state: String) {
        require(idPattern.matches(id) && state in setOf("done", "cancelled"))
        // An older connection may have completed publication while a duplicate was waiting.
        if (state == "cancelled" && read(id,hash,size) == "done") return
        val file = File(directory, "$id.ack")
        val temp = File(directory, "$id.ack.tmp")
        try {
            FileOutputStream(temp).use {
                it.write("$state:$size:$hash".toByteArray(Charsets.US_ASCII))
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
        // No service or timer. Compact only on use, with slack between sweeps.
        if (writes++ % 32 == 0) {
            val cutoff = System.currentTimeMillis() - retention
            directory.listFiles().orEmpty().filter { recordPattern.matches(it.name) }
                .sortedByDescending { it.lastModified() }.forEachIndexed { index, item ->
                    if (index >= 512 || item.lastModified() < cutoff) item.delete()
                }
        }
    }
}
