package com.pocketlink.app

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.Base64
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** One request per video across the player, queue and search. All view state lives on main. */
internal class YouTubeCovers(private val canRequest: () -> Boolean) {
    private val cache = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val bindings = linkedMapOf<ImageView, String>()
    private val failed = mutableSetOf<String>()
    private val flights = mutableMapOf<String, Flight>()
    private var scheduled = false
    private val area = Rect()

    private inner class Flight(val id: String) {
        val token = java.util.UUID.randomUUID().toString()
        var directStarted = false
        var pcDone = false
        var directDone = false
        @Volatile var cancelled = false
        val fallback = Runnable { startDirect(this) }
        val deadline = Runnable { finish(this, null) }

        fun cancel() {
            cancelled = true
            Hub.main.removeCallbacks(fallback)
            Hub.main.removeCallbacks(deadline)
        }
    }

    private val update = Runnable {
        scheduled = false
        if (!canRequest()) return@Runnable
        // Discard detached cards on every new layout, including an edited queue.
        bindings.keys.removeAll { !it.isAttachedToWindow }
        for ((view, id) in bindings) {
            if (view.tag == READY && cache.get(id) == null && !view.getGlobalVisibleRect(area)) {
                placeholder(view, false)
            }
            if (view.tag == READY || id in failed || id in flights || !view.getGlobalVisibleRect(area)) continue
            val bitmap = cache.get(id)
            if (bitmap != null) {
                display(view, bitmap)
            } else if (flights.size < 4) {
                val flight = Flight(id)
                flights[id] = flight
                Hub.send("youtube.thumb", "id" to id, "requestId" to flight.token)
                Hub.main.postDelayed(flight.fallback, 3000)
                Hub.main.postDelayed(flight.deadline, 12000)
            }
        }
    }

    fun schedule() {
        if (scheduled || !canRequest()) return
        scheduled = true
        Hub.main.post(update)
    }

    fun onScroll() {
        // A fast fling may cross an entire result list. Do not fetch cards
        // visible only for a single animation frame while the viewport moves.
        if (!canRequest()) return
        Hub.main.removeCallbacks(update)
        scheduled = true
        Hub.main.postDelayed(update, 110)
    }

    fun bind(view: ImageView, id: String) {
        if (bindings[view] == id) return
        if (!validId.matches(id)) {
            bindings.remove(view)
            view.visibility = View.GONE
            view.setImageDrawable(null)
            return
        }
        bindings[view] = id
        view.visibility = View.VISIBLE
        view.background = roundBg(T.panel2, 10, view.context)
        view.clipToOutline = true
        val bitmap = cache.get(id)
        if (bitmap != null) display(view, bitmap) else placeholder(view, id in failed)
        schedule()
    }

    private fun placeholder(view: ImageView, retry: Boolean) {
        view.tag = null
        view.scaleType = ImageView.ScaleType.CENTER_INSIDE
        view.imageTintList = ColorStateList.valueOf(T.muted)
        view.setImageResource(if (retry) R.drawable.ic_refresh else R.drawable.ic_play)
        view.contentDescription = if (retry) "Загрузить обложку ещё раз" else "Загрузка обложки"
        if (retry) view.setOnClickListener {
            val id = bindings[view] ?: return@setOnClickListener
            failed.remove(id)
            bindings.forEach { (target, key) -> if (key == id) placeholder(target, false) }
            schedule()
        } else {
            view.setOnClickListener(null)
            view.isClickable = false
        }
    }

    private fun display(view: ImageView, bitmap: Bitmap) {
        view.tag = READY
        view.setOnClickListener(null)
        view.isClickable = false
        view.imageTintList = null
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        view.setImageBitmap(bitmap)
        view.contentDescription = "Обложка видео"
    }

    fun retry() {
        for ((view, id) in bindings) if (id in failed) placeholder(view, false)
        failed.clear()
        schedule()
    }

    fun receive(message: JSONObject) {
        val flight = flights[message.optString("id")] ?: return
        val token = message.optString("requestId")
        if (flight.pcDone || (token.isNotEmpty() && token != flight.token)) return
        val encoded = message.optString("data")
        if (encoded.isEmpty() || encoded.length > 270000) {
            flight.pcDone = true
            startDirect(flight)
            return
        }
        Hub.work.execute {
            val bitmap = runCatching { decode(Base64.decode(encoded, Base64.DEFAULT)) }.getOrNull()
            Hub.main.post {
                if (flight.cancelled) return@post
                flight.pcDone = true
                if (bitmap != null) finish(flight, bitmap) else startDirect(flight)
            }
        }
    }

    private fun startDirect(flight: Flight) {
        if (flight.cancelled || !canRequest()) return
        Hub.main.removeCallbacks(flight.fallback)
        if (flight.directStarted) {
            if (flight.directDone && flight.pcDone) finish(flight, null)
            return
        }
        if (bindings.none { (view, id) -> id == flight.id && view.getGlobalVisibleRect(area) }) {
            flights.remove(flight.id)
            flight.cancel()
            schedule()
            return
        }
        flight.directStarted = true
        Hub.work.execute {
            // Fixed HTTPS origins only. Never fetch URLs supplied by a tab or a paired PC.
            var bitmap: Bitmap? = null
            for (host in listOf("i1.ytimg.com", "i.ytimg.com")) {
                if (flight.cancelled) break
                bitmap = runCatching { fetch(flight, host) }.getOrNull()
                if (bitmap != null) break
            }
            Hub.main.post {
                flight.directDone = true
                if (bitmap != null || flight.pcDone) finish(flight, bitmap)
            }
        }
    }

    private fun fetch(flight: Flight, host: String): Bitmap? {
        val connection = URL("https://$host/vi/" + flight.id + "/mqdefault.jpg").openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 2400
            connection.readTimeout = 2800
            connection.instanceFollowRedirects = false
            if (connection.responseCode != 200 || connection.contentLengthLong > MAX_BYTES ||
                connection.contentType?.startsWith("image/", true) != true) return null
            val bytes = java.io.ByteArrayOutputStream()
            connection.inputStream.use { stream ->
                val buffer = ByteArray(8192)
                while (!flight.cancelled) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > MAX_BYTES) return null
                    bytes.write(buffer, 0, count)
                }
            }
            return if (flight.cancelled) null else decode(bytes.toByteArray())
        } finally {
            connection.disconnect()
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        if (bytes.size !in 1..MAX_BYTES) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth !in 1..2048 || options.outHeight !in 1..2048) return null
        options.inJustDecodeBounds = false
        options.inPreferredConfig = Bitmap.Config.RGB_565
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 512) options.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun finish(flight: Flight, bitmap: Bitmap?) {
        if (flight.cancelled || flights[flight.id] !== flight) return
        flights.remove(flight.id)
        flight.cancel()
        if (!canRequest()) return
        if (bitmap != null) cache.put(flight.id, bitmap) else failed.add(flight.id)
        bindings.forEach { (view, id) ->
            if (id == flight.id) {
                if (bitmap != null) display(view, bitmap) else placeholder(view, true)
            }
        }
        schedule()
    }

    fun reset() {
        Hub.main.removeCallbacks(update)
        scheduled = false
        flights.values.forEach { it.cancel() }
        flights.clear()
        bindings.keys.forEach { it.setImageDrawable(null); it.setOnClickListener(null) }
        bindings.clear()
        cache.evictAll()
        failed.clear()
    }

    companion object {
        private const val MAX_BYTES = 200000
        private const val READY = "cover-loaded"
        internal val validId = Regex("[A-Za-z0-9_-]{11}")
    }
}
