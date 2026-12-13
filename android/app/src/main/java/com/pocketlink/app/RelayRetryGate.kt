package com.pocketlink.app

/** Main-thread retry deadlines. Relay throttling applies to one PC and never grants LAN access. */
internal class RelayRetryGate {
    private data class Hold(val until: Long, val status: Int)
    private val holds = mutableMapOf<String, Hold>()

    fun record(pc: String, now: Long, delay: Long, status: Int) {
        holds.entries.removeAll { it.value.until <= now }
        if (pc.isNotEmpty() && delay > 0) holds[pc] = Hold(now + delay, status)
    }

    fun remaining(pc: String, now: Long): Long = ((holds[pc]?.until ?: 0L) - now).coerceAtLeast(0L)

    fun connected(pc: String, viaRelay: Boolean) {
        // A successful LAN connection must not cancel a server's outstanding refusal.
        if (viaRelay || holds[pc]?.status !in listOf(401, 403, 429)) holds.remove(pc)
    }

    fun explanation(pc: String, now: Long): String {
        val remaining = remaining(pc, now)
        if (remaining == 0L) return ""
        val reason = when (holds[pc]?.status) {
            401, 403 -> "Посредник отклонил доступ. Проверьте комнату и ключ в настройках."
            429 -> "Посредник временно ограничил число подключений."
            409 -> "Комната занята. Проверьте, не подключено ли другое устройство."
            503 -> "Посредник временно недоступен."
            else -> "Нет связи через интернет."
        }
        val next = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT)
            .format(java.util.Date(System.currentTimeMillis() + remaining))
        return "$reason Следующая попытка в $next."
    }
}

internal enum class ConnectionRoute { LOCAL, LOCAL_THEN_RELAY, RELAY, WAIT }

internal fun connectionRoute(enabled: Boolean, only: Boolean, local: Boolean, permitted: Boolean): ConnectionRoute {
    if (!enabled) return ConnectionRoute.LOCAL
    if (!only && local) return if (permitted) ConnectionRoute.LOCAL_THEN_RELAY else ConnectionRoute.LOCAL
    return if (permitted) ConnectionRoute.RELAY else ConnectionRoute.WAIT
}
