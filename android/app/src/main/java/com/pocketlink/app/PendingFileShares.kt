package com.pocketlink.app

import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.ViewModel

/** Each Android share intent needs its own recipient, even when two share the same URI.
 * The ViewModel survives rotation. Keep only a bounded copy in Android's saved state
 * for process recreation, so a large selection cannot overflow its Binder transaction. */
internal class PendingFileShares : ViewModel() {
    private val batches = ArrayDeque<ArrayList<Uri>>()
    private var initialized = false
    val current get() = batches.firstOrNull()
    val hasPending get() = batches.isNotEmpty()

    fun add(uris: List<Uri>) {
        if (uris.isNotEmpty()) batches.addLast(ArrayList(uris))
    }

    fun finish(shown: ArrayList<Uri>): Boolean {
        if (current !== shown) return false
        batches.removeFirst()
        return true
    }

    fun save(state: Bundle) {
        if (batches.isEmpty()) return
        val names = ArrayList<String>()
        var remaining = 96 * 1024
        for (batch in batches) for (uri in batch) {
            val name = uri.toString()
            remaining -= name.length + 12
            if (remaining < 0) {
                state.putBoolean("file_shares_omitted", true)
                return
            }
            names.add(name)
        }
        state.putStringArrayList("queued_uris", names)
        state.putIntArray("file_share_sizes", batches.map { it.size }.toIntArray())
    }

    /** Return false when the original recipient boundaries could not be recovered. */
    fun restore(state: Bundle?): Boolean {
        if (initialized) return true
        initialized = true
        if (state == null) return true
        if (state.getBoolean("file_shares_omitted")) return false
        val names = state.getStringArrayList("queued_uris") ?: return true
        if (names.isEmpty()) return true
        // Previous builds saved only a single selection. Always ask for its recipient.
        val sizes = state.getIntArray("file_share_sizes") ?: intArrayOf(names.size)
        if (sizes.any { it <= 0 } || sizes.sumOf { it.toLong() } != names.size.toLong()) return false
        var offset = 0
        for (size in sizes) {
            batches.addLast(ArrayList<Uri>(size).apply {
                repeat(size) { add(Uri.parse(names[offset++])) }
            })
        }
        return true
    }
}
