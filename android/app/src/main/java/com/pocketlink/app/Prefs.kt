package com.pocketlink.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Запомненный ПК: адрес, имя, ключ устройства (после сопряжения) и MAC-адреса для Wake-on-LAN. */
class SavedPc(var host: String, var name: String, var key: String?, var macs: List<String>, val fingerprint: String) {
    fun displayLabel() = (if (name.isBlank()) host else "$name · $host") +
        if (fingerprint.isBlank()) "" else " · ID " + fingerprint.take(8)

    fun toJson() = JSONObject()
        .put("host", host).put("name", name).put("key", key?.let { SecretStore.protect(it) } ?: "")
        .put("macs", JSONArray(macs)).put("fingerprint", fingerprint)

    companion object {
        fun from(o: JSONObject): SavedPc {
            val macs = mutableListOf<String>()
            o.optJSONArray("macs")?.let { for (i in 0 until it.length()) macs += it.optString(i) }
            val fingerprint = o.optString("fingerprint")
            val key = o.optString("key").takeIf { it.isNotEmpty() && fingerprint.length == 64 }?.let { SecretStore.read(it) }
            return SavedPc(o.optString("host"), o.optString("name"), key, macs, fingerprint)
        }
    }
}

object Prefs {
    var cameraQuality: String
        get() = sp.getString("camera_quality", "balanced") ?: "balanced"
        set(v) = sp.edit().putString("camera_quality", v).apply()
    var cameraFacing: String
        get() = sp.getString("camera_facing", "back") ?: "back"
        set(v) = sp.edit().putString("camera_facing", v).apply()
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        if (!::sp.isInitialized) sp = ctx.applicationContext.getSharedPreferences("pocketlink", Context.MODE_PRIVATE)
    }

    /** Постоянный идентификатор этого телефона для ПК. */
    val deviceId: String
        get() {
            var id = sp.getString("device_id", null)
            if (id == null) {
                id = UUID.randomUUID().toString()
                sp.edit().putString("device_id", id).apply()
            }
            return id
        }

    var deviceName: String
        get() = sp.getString("device_name", null) ?: (Build.MODEL ?: "Android")
        set(v) = sp.edit().putString("device_name", v.trim().take(30)).apply()

    var lastHost: String
        get() = sp.getString("last_host", "") ?: ""
        set(v) = sp.edit().putString("last_host", v).apply()

    /** Автоподключение к последнему ПК (служба поднимается при запуске приложения). */
    /** Hardware volume keys control the PC while the PocketLink window is active. */
    var syncAppearanceToPc: Boolean
        get() = sp.getBoolean("sync_appearance_pc", true)
        set(v) = sp.edit().putBoolean("sync_appearance_pc", v).apply()

    var themeMode: String
        get() = sp.getString("theme_mode", "system") ?: "system"
        set(v) = sp.edit().putString("theme_mode", v).apply()

    var themeAccent: String
        get() = sp.getString("theme_accent", "purple") ?: "purple"
        set(v) = sp.edit().putString("theme_accent", v).apply()

    var pcVolumeKeys: Boolean
        get() = sp.getBoolean("pc_volume_keys", true)
        set(v) = sp.edit().putBoolean("pc_volume_keys", v).apply()

    var autoConnect: Boolean
        get() = sp.getBoolean("auto", true)
        set(v) {
            val edit = sp.edit().putBoolean("auto", v)
            if (v && !autoConnect) edit.remove("handoff_pc")
            edit.apply()
        }

    // Only the last PC is auto-connected. An explicit session handoff survives
    // app restarts without changing the global auto-connect setting or any key.
    internal val handoffPending: Boolean get() =
        sp.getString("handoff_pc", null)?.let { it == sp.getString("last_pc_id", null) } == true

    internal fun pauseAfterHandoff(id: String) {
        if (id.length == 64 && id == sp.getString("last_pc_id", null))
            sp.edit().putString("handoff_pc", id).apply()
    }

    internal fun autoConnectPc(): SavedPc? =
        if (autoConnect && !handoffPending) lastPc()?.takeIf { it.key != null } else null

    var shareNotifs: Boolean
        get() = sp.getBoolean("share_notifs", true)
        set(v) = sp.edit().putBoolean("share_notifs", v).apply()

    var shareSms: Boolean
        get() = sp.getBoolean("share_sms", true)
        set(v) = sp.edit().putBoolean("share_sms", v).apply()

    var shareCalls: Boolean
        get() = sp.getBoolean("share_calls", true)
        set(v) = sp.edit().putBoolean("share_calls", v).apply()

    var sharePhotos: Boolean
        get() = sp.getBoolean("share_photos", true)
        set(v) = sp.edit().putBoolean("share_photos", v).apply()

    /** Автоматически слать буфер обмена на ПК, пока приложение открыто. */
    var clipAuto: Boolean
        get() = sp.getBoolean("clip_auto", false)
        set(v) = sp.edit().putBoolean("clip_auto", v).apply()

    var haveAsked: Boolean
        get() = sp.getBoolean("asked", false)
        set(v) = sp.edit().putBoolean("asked", v).apply()

    fun gamepadButton(index: Int): Int = sp.getInt("gamepad_button_$index", index).coerceIn(0, 15)
    fun setGamepadButton(index: Int, button: Int) { sp.edit().putInt("gamepad_button_$index", button.coerceIn(0, 15)).apply() }

    var useRelay: Boolean
        get() = sp.getBoolean("use_relay", false)
        set(v) = sp.edit().putBoolean("use_relay", v).apply()

    var relayUrl: String
        get() = sp.getString("relay_url", "") ?: ""
        set(v) = sp.edit().putString("relay_url", v).apply()

    var relayRoom: String
        get() = sp.getString("relay_room", "") ?: ""
        set(v) = sp.edit().putString("relay_room", v).apply()

    var relayToken: String
        get() = SecretStore.read(sp.getString("relay_token", "") ?: "") ?: ""
        set(v) = sp.edit().putString("relay_token", SecretStore.protect(v)).apply()
    var relayOnly:Boolean
        get()=sp.getBoolean("relay_only",false)
        set(value)=sp.edit().putBoolean("relay_only",value).apply()
    fun setRelay(url:String,room:String,token:String,enabled:Boolean,only:Boolean=relayOnly){
        sp.edit().putString("relay_url",url).putString("relay_room",room).putString("relay_token",SecretStore.protect(token)).putBoolean("use_relay",enabled).putBoolean("relay_only",only).apply()
    }

    data class PcRelay(val url:String="",val room:String="",val token:String="",val enabled:Boolean=false,val only:Boolean=false)
    private fun relayPrefix(fingerprint:String):String {
        require(fingerprint.matches(Regex("[a-fA-F0-9]{64}"))){"Нужен сертификат сопряжённого ПК"}
        return "relay_pc_"+fingerprint.lowercase()+"_"
    }
    /** Legacy global settings migrate once, only to the last already-paired PC. */
    @Synchronized fun relayFor(fingerprint:String):PcRelay {
        val prefix=relayPrefix(fingerprint)
        if(!sp.contains("relay_legacy_owner")){
            val owner=lastPc()?.takeIf{it.key!=null&&it.fingerprint.matches(Regex("[a-fA-F0-9]{64}"))}?.fingerprint?.lowercase()?:""
            check(sp.edit().putString("relay_legacy_owner",owner).commit()){"Не удалось сохранить привязку посредника"}
        }
        if(!sp.contains(prefix+"present")&&sp.getString("relay_legacy_owner","")==fingerprint.lowercase()){
            // Copy encrypted bytes; neither keys nor pairing records are rewritten by migration.
            check(sp.edit().putString(prefix+"url",relayUrl).putString(prefix+"room",relayRoom)
                .putString(prefix+"token",sp.getString("relay_token","")?:"")
                .putBoolean(prefix+"enabled",useRelay).putBoolean(prefix+"only",relayOnly).putBoolean(prefix+"present",true).commit()){"Не удалось перенести параметры посредника"}
        }
        return PcRelay(sp.getString(prefix+"url","")?:"",sp.getString(prefix+"room","")?:"",
            SecretStore.read(sp.getString(prefix+"token","")?:"")?:"",sp.getBoolean(prefix+"enabled",false),sp.getBoolean(prefix+"only",false))
    }
    @Synchronized fun setRelayFor(fingerprint:String,value:PcRelay){
        val prefix=relayPrefix(fingerprint)
        require(value.url.length<=512&&value.room.length<=64&&value.token.length<=128)
        if(value.enabled)RelayConfiguration.validate(value.url,value.room,value.token)
        val encrypted=SecretStore.protect(value.token)
        check(sp.edit().putString(prefix+"url",value.url).putString(prefix+"room",value.room).putString(prefix+"token",encrypted)
            .putBoolean(prefix+"enabled",value.enabled).putBoolean(prefix+"only",value.only).putBoolean(prefix+"present",true).commit()){"Не удалось сохранить параметры посредника"}
    }

    var pointerSensitivity: Float
        get() = sp.getFloat("pointer_sensitivity", 1f).coerceIn(0.25f, 3f)
        set(v) = sp.edit().putFloat("pointer_sensitivity", v.coerceIn(0.25f, 3f)).apply()

    var naturalScroll: Boolean
        get() = sp.getBoolean("natural_scroll", true)
        set(v) = sp.edit().putBoolean("natural_scroll", v).apply()

    var edgeMotion: Boolean
        get() = sp.getBoolean("touchpad_edge_motion", true)
        set(v) = sp.edit().putBoolean("touchpad_edge_motion", v).apply()

    var screenWidth: Int
        get() = sp.getInt("screen_width", 1920)
        set(v) = sp.edit().putInt("screen_width", v).apply()

    var screenQuality: Int
        get() = sp.getInt("screen_quality", 80).coerceIn(30, 90)
        set(v) = sp.edit().putInt("screen_quality", v.coerceIn(30, 90)).apply()

    var screenFps: Int
        get() = sp.getInt("screen_fps", 12).coerceIn(1, 30)
        set(v) = sp.edit().putInt("screen_fps", v.coerceIn(1, 30)).apply()

    var screenMonitor: Int
        get() = sp.getInt("screen_monitor", 0)
        set(v) = sp.edit().putInt("screen_monitor", v.coerceAtLeast(0)).apply()

    var internetQuality: Int
        get() = sp.getInt("internet_quality",1).coerceIn(0,2)
        set(v) = sp.edit().putInt("internet_quality",v.coerceIn(0,2)).apply()

    var screenAutoKeyboard: Boolean
        get() = sp.getBoolean("screen_auto_keyboard", true)
        set(v) = sp.edit().putBoolean("screen_auto_keyboard", v).apply()

    var screenControl: Boolean
        get() = sp.getBoolean("screen_control", false)
        set(v) = sp.edit().putBoolean("screen_control", v).apply()

    var screenTouchpad: Boolean
        get() = sp.getBoolean("screen_touchpad", false)
        set(v) = sp.edit().putBoolean("screen_touchpad", v).apply()

    fun pcs(): MutableList<SavedPc> {
        val res = mutableListOf<SavedPc>()
        try {
            val a = JSONArray(sp.getString("pcs", "[]"))
            for (i in 0 until a.length()) res += SavedPc.from(a.getJSONObject(i))
        } catch (_: Exception) {
        }
        return res
    }

    // Preserve the ciphertext and unknown fields of all other devices.
    @Synchronized
    fun savePc(pc: SavedPc, connected: Boolean = false) {
        val records = JSONArray(sp.getString("pcs", "[]"))
        val index = (0 until records.length()).firstOrNull {
            val old = records.getJSONObject(it)
            val id = old.optString("fingerprint")
            if (id.isNotEmpty()) id == pc.fingerprint
            else old.optString("name") == pc.name && old.optString("host") == pc.host
        }
        records.put(index ?: records.length(), pc.toJson())
        sp.edit().putString("pcs", records.toString()).putString("last_host", pc.host)
            .putString("last_pc_id", pc.fingerprint)
            .also { if (connected) it.remove("handoff_pc") }.apply()
    }

    internal const val MAX_DRAFT_BYTES = 128 * 1024
    private fun draftKey(id: String) = "clipboard_draft_" + id.lowercase()

    // Consult pairing metadata only. Never decrypt another PC's pairing token for the editor.
    internal fun clipboardTarget(id: String? = null): Pair<String, String>? {
        val wanted = id ?: sp.getString("last_pc_id", null) ?: return null
        if (wanted.length != 64) return null
        val records = JSONArray(sp.getString("pcs", "[]"))
        for (i in 0 until records.length()) {
            val pc = records.getJSONObject(i)
            val key = pc.optString("fingerprint")
            if (key.equals(wanted, true) && pc.optString("key").isNotEmpty())
                return key to pc.optString("name").ifBlank { "Компьютер" }
        }
        return null
    }

    /** null means the saved draft cannot be read. Do not silently overwrite it. */
    @Synchronized
    internal fun clipboardDraft(id: String): String? {
        if (clipboardTarget(id) == null) return null
        val value = sp.getString(draftKey(id), null) ?: return ""
        val prefix = id.lowercase() + "\n"
        return SecretStore.read(value)?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
    }

    internal fun saveClipboardDraft(id: String, text: String): Boolean {
        if (text.toByteArray().size > MAX_DRAFT_BYTES) return false
        val encoded = if (text.isEmpty()) null else SecretStore.protect(id.lowercase() + "\n" + text)
        // Do not let a queued write resurrect the draft of a forgotten computer.
        return synchronized(this) {
            if (clipboardTarget(id) == null) return false
            sp.edit().putString(draftKey(id), encoded).commit()
        }
    }

    @Synchronized
    fun removePc(pc: SavedPc) {
        val records = JSONArray(sp.getString("pcs", "[]"))
        val index = (0 until records.length()).firstOrNull {
            val old = records.getJSONObject(it)
            old.optString("fingerprint") == pc.fingerprint && (pc.fingerprint.isNotBlank() ||
                (old.optString("host") == pc.host && old.optString("name") == pc.name))
        } ?: return
        val wasSelected = lastPc()?.fingerprint == pc.fingerprint
        records.remove(index)
        val edit = sp.edit().putString("pcs", records.toString())
        if (pc.fingerprint.length == 64) edit.remove(draftKey(pc.fingerprint))
        // Never silently redirect queued shares or Wake-on-LAN to another PC.
        if (wasSelected) edit.remove("last_host").putString("last_pc_id", "").remove("handoff_pc")
        edit.apply()
    }

    fun pcById(id: String): SavedPc? = if (id.isBlank()) null else pcs().singleOrNull { it.fingerprint == id }
    fun pcByHost(host: String): SavedPc? = pcs().singleOrNull { it.host == host }
    fun lastPc(): SavedPc? {
        val id = sp.getString("last_pc_id", null)
        if (id != null) return pcById(id)
        // Older versions only recorded the IP. Ambiguity requires an explicit selection.
        return if (lastHost.isEmpty()) pcs().singleOrNull() else pcByHost(lastHost)
    }
}
