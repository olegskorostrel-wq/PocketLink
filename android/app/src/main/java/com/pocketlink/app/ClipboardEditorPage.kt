package com.pocketlink.app

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Device-bound editor. Neither the system clipboard nor received text is ever saved automatically. */
class ClipboardEditorPage(act: MainActivity, val pcId: String, private val name: String) : Page(act) {
    companion object {
        // Ordered writes also serialize a rotation's last save and the next page's load.
        private val io by lazy {
            ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, LinkedBlockingQueue()) {
                Thread(it, "pl-clipboard-draft").apply { isDaemon = true }
            }
        }
    }

    private var shown = false
    private var loaded = false
    private var loadFailed = false
    private var dirty = false
    private var editing = false
    private var version = 0
    private var loading = false
    private var confirm: AlertDialog? = null
    private val saveLater = Runnable { save() }
    private val wide = act.resources.configuration.let { it.screenHeightDp < 480 && it.screenWidthDp / it.fontScale >= 470 }
    private val heading = pageHeading(act, "Черновик", name)
    private val state = muted(act, "")
    private val switchPc = btn(act, "Открыть черновик этого ПК", 1) {
        val current = Hub.connectedId
        if (shown && current != null && current != pcId) {
            Prefs.clipboardTarget(current)?.let { act.openUtility(ClipboardEditorPage(act, it.first, it.second)) }
        }
    }.apply { visibility = View.GONE }
    private val saved = muted(act, "Открываю черновик…", 12f)
    private val editor: android.widget.EditText = input(act, "Напишите текст для ПК", multiline = true).apply {
        minLines = if (wide) 3 else 4
        maxLines = 9
        gravity = Gravity.TOP or Gravity.START
        isEnabled = false
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        doAfterTextChanged {
            if (!editing && loaded) {
                dirty = true
                version++
                Hub.main.removeCallbacks(saveLater)
                val fits = fits()
                saved.text = if (fits) "Сохраняю на устройстве…" else "Больше 128 КБ. Сократите текст, чтобы сохранить и отправить."
                if (fits) Hub.main.postDelayed(saveLater, 450)
                buttons()
            }
        }
    }
    private val send = btn(act, "В буфер ПК", 1) {
        if (shown && Hub.connectedId == pcId && Hub.can("clipboard") && loaded && fits()) {
            save()
            Hub.sendClipboardManually(editor.text.toString())
        } else refresh()
    }
    private val clear = btn(act, "Очистить", 3) {
        if (confirm?.isShowing != true) {
            confirm = AlertDialog.Builder(act).setTitle("Удалить черновик?")
                .setMessage("Текст для «$name» будет удалён с этого устройства. Буфер ПК не изменится.")
                .setNegativeButton("Отмена", null).setPositiveButton("Удалить") { _, _ ->
                    if (shown && !otherPc()) {
                        loaded = true
                        loadFailed = false
                        editor.isEnabled = true
                        editor.setText("")
                        save()
                    }
                }.setOnDismissListener { confirm = null }.show()
        }
    }
    private val panel = card(act, if (wide) 10 else 14).apply {
        val narrow = resources.configuration.let { it.screenWidthDp / it.fontScale < 340 }
        if (wide) {
            addView(hbox(act).apply {
                addView(vbox(act).apply {
                    addView(editor)
                    addView(saved, lp(t = 6, ctx = act))
                }, lp(w = 0, weight = 1f, r = 12, ctx = act))
                addView(vbox(act).apply {
                    addView(send)
                    addView(clear, lp(t = 6, ctx = act))
                }, lp(w = act.dp((158 * resources.configuration.fontScale).toInt())))
            })
        } else {
            addView(editor)
            addView(saved, lp(t = 6, ctx = act))
            if (narrow) {
                addView(send, lp(t = 10, ctx = act))
                addView(clear, lp(t = 8, ctx = act))
            } else {
                addView(hbox(act).apply {
                    addView(send, lp(w = 0, weight = 1.2f, r = 8, ctx = act))
                    addView(clear, lp(w = 0, weight = 1f, ctx = act))
                }, lp(t = 10, ctx = act))
            }
        }
        addView(muted(act, "Черновик хранится на этом устройстве в зашифрованном виде. У каждого ПК свой текст.", 12f),
            lp(t = 12, ctx = act))
    }
    override val root = ScrollView(act).apply {
        val content = vbox(act, if (wide) 6 else 12).apply {
            addView(heading)
            addView(state, lp(t = 4, b = 8, ctx = act))
            addView(switchPc)
            addView(panel)
        }
        val width = if (resources.configuration.screenWidthDp > 760) act.dp(760) else -1
        addView(content, android.widget.FrameLayout.LayoutParams(width,-2,Gravity.CENTER_HORIZONTAL))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val typing = insets.isVisible(WindowInsetsCompat.Type.ime()) && editor.hasFocus()
            val compact = typing && resources.configuration.let { it.screenHeightDp <= 640 || it.fontScale >= 1.25f }
            heading.visibility = if (compact) View.GONE else View.VISIBLE
            editor.minLines = if (compact || wide) 3 else 4
            insets
        }
    }

    private fun fits(): Boolean = editor.length() <= Prefs.MAX_DRAFT_BYTES && editor.text.toString().toByteArray().size <= Prefs.MAX_DRAFT_BYTES
    private fun otherPc() = Hub.connectedId?.let { it != pcId } == true

    private fun buttons() {
        send.isEnabled = loaded && Hub.connectedId == pcId && Hub.can("clipboard") && editor.length() > 0 && fits()
        clear.isEnabled = loadFailed || (loaded && (editor.length() > 0 || dirty))
        send.alpha = if (send.isEnabled) 1f else .5f
        clear.alpha = if (clear.isEnabled) 1f else .5f
    }

    private fun refresh() {
        val changed = otherPc()
        if (changed) {
            confirm?.dismiss()
            editor.clearFocus()
            save()
        }
        panel.visibility = if (changed) View.GONE else View.VISIBLE
        val target = Hub.connectedId?.takeIf { changed }?.let { Prefs.clipboardTarget(it) }
        switchPc.visibility = if (target != null) View.VISIBLE else View.GONE
        state.text = when {
            target != null -> "Теперь подключён «${target.second}». Текст для прежнего ПК скрыт."
            changed -> "Подключён другой ПК. Вернитесь в «Буфер», чтобы открыть его черновик."
            Hub.connectedId == null -> "Без подключения можно редактировать текст. Отправка станет доступна после подключения к этому ПК."
            !Hub.can("clipboard") -> "На ПК запрещён обмен текстом. Проверьте разрешения устройства."
            else -> ""
        }
        state.visibility = if (state.text.isEmpty()) View.GONE else View.VISIBLE
        buttons()
    }

    private fun save() {
        Hub.main.removeCallbacks(saveLater)
        if (!dirty || !loaded || !fits()) return
        val text = editor.text.toString()
        val snapshot = ++version
        dirty = false
        io.execute {
            val ok = runCatching { Prefs.saveClipboardDraft(pcId, text) }.getOrDefault(false)
            Hub.main.post {
                if (snapshot != version) return@post
                dirty = !ok
                saved.text = when {
                    !ok -> "Не удалось сохранить черновик на устройстве."
                    text.isEmpty() -> "Черновик пуст"
                    else -> "Сохранено на устройстве"
                }
                buttons()
            }
        }
    }

    override fun onShow() {
        shown = true
        refresh()
        if (loaded || loading || loadFailed) return
        loading = true
        io.execute {
            val text = runCatching { Prefs.clipboardDraft(pcId) }.getOrNull()
            Hub.main.post {
                loading = false
                if (!shown) return@post
                loaded = text != null
                loadFailed = !loaded
                editing = true
                editor.setText(text.orEmpty())
                editor.setSelection(editor.length())
                editing = false
                editor.isEnabled = loaded
                saved.text = when {
                    text == null -> "Не удалось прочитать черновик. Чтобы начать заново, очистите его."
                    text.isEmpty() -> "До 128 КБ · автосохранение"
                    else -> "Сохранено на устройстве"
                }
                refresh()
            }
        }
    }

    override fun onHide() {
        shown = false
        save()
        confirm?.dismiss()
        editor.clearFocus()
    }

    override fun onHub(ev: String, data: Any?) {
        if (shown && (ev == "state" || ev == "config")) refresh()
    }
}
