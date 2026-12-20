package com.pocketlink.app

import android.app.AlertDialog
import org.json.JSONObject

/** A prompt belongs to the exact authenticated connection that rendered it. */
internal class PowerTarget private constructor(val link: PcConnection, val id: String, val name: String) {
    companion object {
        fun current(): PowerTarget? {
            val link = Hub.conn ?: return null
            val id = Hub.connectedId ?: return null
            return PowerTarget(link, id, Hub.pcName.ifBlank { "Подключённый ПК" }).takeIf { it.valid() }
        }
    }

    fun valid() = Hub.conn === link && link.isConnected && Hub.connectedId == id && Hub.can("power")

    fun send(action: String, delay: Int = 0) {
        if (valid()) link.sendJson(JSONObject().put("t","power").put("action",action).put("delay",delay))
    }
}

internal class PowerConfirmation(private val act: MainActivity) {
    private var dialog: AlertDialog? = null
    private var target: PowerTarget? = null

    fun clear() {
        val old = dialog
        dialog = null
        target = null
        old?.dismiss()
    }

    fun reconcile() {
        if (target?.valid() == false) clear()
    }

    fun ask(pc: PowerTarget, action: String, title: String, delay: Int = 0) {
        if (!pc.valid() || act.isFinishing || act.isDestroyed) return
        clear()
        val message = when {
            delay > 0 -> "Windows начнёт выключение через ${delay/60} мин. Сохраните документы заранее."
            action in setOf("shutdown","restart","logoff") -> "Сохраните открытые документы. Выполнить сейчас?"
            else -> "Выполнить сейчас?"
        }
        val prompt = AlertDialog.Builder(act)
            .setTitle(title)
            .setMessage("Компьютер «${pc.name}»\n\n$message")
            .setNegativeButton("Отмена",null)
            .setPositiveButton(if (action == "shutdown" && delay == 0) "Выключить" else "Да") { sender, _ ->
                if (sender === dialog && target === pc) {
                    clear()
                    pc.send(action, delay)
                }
            }.create()
        prompt.setOnDismissListener { if (dialog === prompt) { dialog = null; target = null } }
        target = pc
        dialog = prompt
        prompt.show()
    }
}
