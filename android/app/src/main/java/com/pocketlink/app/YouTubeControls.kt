package com.pocketlink.app

import org.json.JSONObject
import kotlin.math.abs

/**
 * A Windows enqueue response is a snapshot from BEFORE the browser executed the
 * command. Keep only the most recent intention per control until confirmed.
 * Never repeat a toggle on a timeout.
 */
internal class YouTubeControls {
    private data class Pending(val request: String, val expected: Any, val deadline: Long)
    private val pending = mutableMapOf<String, Pending>()
    private var video = ""
    private var playback = ""
    private var ad = false
    private var lastError = ""
    var snapshot: JSONObject = JSONObject()
        private set

    fun clear() {
        pending.clear()
        video = ""
        playback = ""
        ad = false
        lastError = ""
        snapshot = JSONObject()
    }

    fun busy(key: String) = pending.containsKey(key)
    val nextDeadline get() = pending.values.minOfOrNull { it.deadline }

    fun prepare(command: JSONObject, now: Long): Boolean {
        val action = command.optString("action")
        if (action == "search" || action == "play") return true
        if (YouTubeCovers.validId.matches(video)) command.put("videoId", video)
        if (playback.isNotEmpty()) command.put("playbackId", playback)
        val key = when (action) {
            "toggle" -> "paused"
            "mute" -> "muted"
            "like.set" -> "liked"
            "theater", "captions", "fullscreen" -> (action + "On").takeIf { snapshot.has(it) } ?: return true
            "seek" -> "position"
            "rate", "volume" -> action
            else -> return true
        }
        val flag = key == "paused" || key == "muted" || key == "liked" || key.endsWith("On")
        if (flag && busy(key)) return false
        val expected = when (key) {
            "paused" -> !snapshot.optBoolean(key, true)
            "muted", "theaterOn", "captionsOn", "fullscreenOn" -> !snapshot.optBoolean(key)
            "liked" -> command.getBoolean("enabled")
            else -> command.get("value")
        }
        // A browser may have changed state since the last frame. New extensions
        // apply the requested state once. Older ones ignore this optional field.
        if (flag && key != "liked") command.put("target", expected)
        if (key == "volume" && command.optInt("value") > 0) pending.remove("muted")
        pending[key] = Pending(command.getString("requestId"), expected, now + 4500)
        return true
    }

    fun accept(state: JSONObject, now: Long): Boolean {
        val id = state.optString("videoId")
        val run = state.optString("playbackId")
        val isAd = state.optBoolean("adPlaying")
        val error = state.optString("error")
        if (!state.optBoolean("connected") || video != id || playback != run || ad != isAd) pending.clear()
        if (isLive(state)) pending.remove("position")
        video = id
        playback = run
        ad = isAd
        snapshot = state
        val reply = state.optString("requestId")
        val failed = state.optString("failedRequestId")
        if (error.isNotBlank() && error != lastError && reply.isEmpty() && failed.isEmpty()) pending.clear()
        lastError = error
        pending.entries.removeAll { (field, command) ->
            failed == command.request ||
                (reply == command.request && !state.optBoolean("accepted", error.isEmpty())) ||
                when (val expected = command.expected) {
                    is Boolean -> state.has(field) && state.optBoolean(field) == expected
                    is Number -> {
                        val delta = state.optDouble(field, Double.NaN) - expected.toDouble()
                        if (field == "position") delta >= -0.5 && delta < 2 else abs(delta) < 0.01
                    }
                    else -> false
                }
        }
        return expire(now)
    }

    fun expire(now: Long) = pending.entries.removeAll { it.value.deadline <= now }

    fun bool(field: String, fallback: Boolean = false) =
        pending[field]?.expected as? Boolean ?: snapshot.optBoolean(field, fallback)
    fun number(field: String, fallback: Double = 0.0) =
        (pending[field]?.expected as? Number)?.toDouble() ?: snapshot.optDouble(field, fallback)

    companion object {
        // A shared link is an input format, never an address to send to the PC.
        // Extract just the ID. Discard timestamps, tracking parameters and fragments.
        fun videoFromLink(input: String): String? {
            if (input.length !in 18..2048) return null
            val uri = runCatching { java.net.URI(input) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || uri.port != -1) return null
            val path = uri.rawPath ?: return null
            val id = when (uri.host?.lowercase()) {
                "youtu.be" -> path.removePrefix("/").removeSuffix("/")
                "youtube.com", "www.youtube.com", "m.youtube.com" -> when {
                    path == "/watch" -> uri.rawQuery?.split('&')?.singleOrNull { it.startsWith("v=") }?.drop(2)
                    path.startsWith("/shorts/") || path.startsWith("/live/") ->
                        path.substringAfter('/', "").substringAfter('/', "").removeSuffix("/")
                    else -> null
                }
                else -> null
            }
            return id?.takeIf { YouTubeCovers.validId.matches(it) }
        }

        // Firefox 1.5.1 reports a hidden live badge on recorded videos too.
        // For that client alone a finite duration still gives a manual timeline.
        // This compatibility rule is UI-only; power timers never infer an ending.
        fun isLive(state: JSONObject): Boolean {
            val legacyTimeline = !state.has("playerReady") && state.has("qualityRevision") &&
                state.optString("playbackId").isNotEmpty() && state.optDouble("duration",0.0) > 0
            return state.optBoolean("live") && !legacyTimeline
        }
    }
}
