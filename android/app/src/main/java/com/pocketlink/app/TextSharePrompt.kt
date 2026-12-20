package com.pocketlink.app

import android.app.AlertDialog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider

/** Rotation may retain an external share in memory. Do not copy it into the
 * instance-state bundle, clipboard history or a saved PC draft. */
internal class PendingSharedText : ViewModel() {
    class Entry(val pc: String?, val text: String, val error: String?) {
        var triedConnecting = false
    }
    val queue = ArrayDeque<Entry>()
    var dropped = false
}

internal class TextSharePrompt(private val act: MainActivity) {
    private val pending = ViewModelProvider(act)[PendingSharedText::class.java]
    private val queue get() = pending.queue
    private var dialog: AlertDialog? = null
    private var displayed: PendingSharedText.Entry? = null
    private var link: PcConnection? = null
    val hasPending get() = queue.isNotEmpty()

    fun add(text: String) {
        if (queue.size >= 8) { pending.dropped = true; return }
        val destination = Hub.connectedId ?: Hub.shareDestination()
        val problem = when {
            text.isEmpty() -> "В приложении нет текста для отправки."
            text.length > Prefs.MAX_DRAFT_BYTES || text.toByteArray().size > Prefs.MAX_DRAFT_BYTES ->
                "Текст больше 128 КБ. Передайте его файлом."
            '\u0000' in text -> "В тексте есть нулевой символ. Передайте его файлом."
            destination == null -> "Подключите компьютер и поделитесь текстом ещё раз."
            else -> null
        }
        queue.addLast(PendingSharedText.Entry(destination, if (problem == null) text else "", problem))
    }

    fun hide() {
        val old = dialog
        dialog = null
        displayed = null
        link = null
        old?.dismiss()
    }

    fun show() {
        if (act.isFinishing || act.isDestroyed) return
        val item = queue.firstOrNull() ?: return
        val destination = Hub.connectedId ?: Hub.shareDestination()
        if (item.pc != null && item.pc != destination) {
            hide()
            queue.removeAll { it.pc == item.pc }
            Hub.toast("Получатель изменился. Текст не отправлен.")
            act.window.decorView.post { act.flushShares() }
            return
        }
        val source = Hub.conn
        val ready = Hub.shareReady && Hub.connectedId == item.pc && source?.isConnected == true
        // Never rebind a detached dialog's buttons to another socket.
        if (displayed !== item || link !== source) {
            hide()
            displayed = item
            link = source
            val builder = AlertDialog.Builder(act)
                .setTitle(if (item.error == null) "Передать текст?" else "Текст не отправлен")
                .setMessage("")
                .setNegativeButton(if (item.error == null) "Отмена" else "Закрыть") { sender, _ ->
                    if (sender === dialog) finish(item)
                }
                .setOnCancelListener { sender -> if (sender === dialog) finish(item) }
            if (item.error == null) builder.setPositiveButton("В буфер ПК", null)
            val box = builder.create()
            dialog = box
            act.clearFeedback()
            box.show()
            box.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                if (box !== dialog || !box.isShowing || item !== queue.firstOrNull()) return@setOnClickListener
                if (source !== Hub.conn || Hub.connectedId != item.pc || !Hub.shareReady || !Hub.can("clipboard")) {
                    show()
                    return@setOnClickListener
                }
                if (Hub.sendSharedText(item.text)) finish(item)
            }
        }
        val box = dialog ?: return
        val name = if (item.pc == null) "" else FileShareTargets.displayNames(Prefs.pcs())[item.pc]
            ?: Hub.pcName.ifBlank { "Выбранный ПК" }
        val reason = when {
            item.error != null -> item.error
            !ready -> "Жду подключения и разрешений ПК. Текст пока не отправлен."
            !Hub.can("clipboard") -> "Разрешите этому устройству доступ к буферу обмена на ПК."
            else -> "Текст заменит содержимое буфера обмена на ПК."
        }
        val preview = item.text.take(160).trimEnd { it.isHighSurrogate() }
        box.setMessage(buildString {
            if (item.error == null) {
                append("Компьютер «").append(name).append("»\n\n")
                append(preview)
                if (preview.length < item.text.length) append("…")
                append("\n\n")
            }
            append(reason)
        })
        box.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = item.error == null && ready && Hub.can("clipboard")
        if (item.error == null && !item.triedConnecting && Hub.state == Hub.State.OFF) {
            item.triedConnecting = true
            Hub.connectForShare()
        }
    }

    private fun finish(item: PendingSharedText.Entry) {
        if (item !== queue.firstOrNull()) return
        queue.removeFirst()
        hide()
        if (queue.isEmpty() && pending.dropped) {
            pending.dropped = false
            Hub.toast("Очередь была заполнена. Повторите отправку остальных текстов.")
        }
        act.window.decorView.post { act.flushShares() }
    }
}
