package com.pocketlink.app

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.TextView

/** Only committed text goes to the same live PC. No field contents are requested from Windows. */
internal class ScreenKeyboard(context: Context, private val allowed: () -> Boolean,
    private val textOut: (String) -> Boolean, private val keyOut: (String) -> Unit) : TextView(context) {
    private var epoch = 0
    private var current: BaseInputConnection? = null
    private val manager get() = context.getSystemService(InputMethodManager::class.java)
    init {
        isFocusableInTouchMode = true
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setTextColor(T.text)
        setHintTextColor(T.muted)
        hint = "Ввод на ПК"
        contentDescription = "Ввод с клавиатуры на компьютер"
        setSingleLine()
        setOnClickListener { show() }
    }

    fun show() {
        if (!allowed()) return
        requestFocus()
        post { if (isAttachedToWindow && hasWindowFocus() && hasFocus() && allowed()) manager.showSoftInput(this,0) }
    }
    fun dismiss() {
        epoch++
        current?.editable?.clear()
        current = null
        text = ""
        if (hasFocus()) {
            manager.hideSoftInputFromWindow(windowToken,0)
            clearFocus()
        }
    }

    override fun onCheckIsTextEditor() = true
    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        info.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        info.initialSelStart = 0
        info.initialSelEnd = 0
        val ticket = ++epoch
        text = ""
        return object : BaseInputConnection(this,true) {
            private fun live() = ticket == epoch && hasFocus() && hasWindowFocus() && allowed()
            private fun clearPending() {
                super.finishComposingText()
                editable?.clear()
                this@ScreenKeyboard.text = ""
            }
            override fun setComposingText(value: CharSequence?, position: Int): Boolean {
                if (!live()) return false
                if (value == null || value.length > Proto.MAX_TYPED_UNITS) return false
                val result = super.setComposingText(value,position)
                this@ScreenKeyboard.text = editable?.toString()
                return result
            }
            override fun commitText(value: CharSequence?, position: Int): Boolean {
                if (!live()) return false
                val plain = value?.toString().orEmpty()
                if (plain.length > Proto.MAX_TYPED_UNITS) {
                    Hub.toast("До 4096 символов за раз. Большой текст можно передать через буфер.")
                    return false
                }
                if (plain.isNotEmpty() && !textOut(plain)) {
                    Hub.toast("Не удалось отправить текст. Проверьте подключение к ПК.")
                    return false
                }
                clearPending()
                return true
            }
            override fun finishComposingText(): Boolean {
                if (!live()) return false
                return commitText(editable?.toString(),1)
            }
            private fun deleteDraftOrSend(before: Int, after: Int, codePoints: Boolean): Boolean {
                if (!live()) return false
                if (!editable.isNullOrEmpty()) {
                    // BaseInputConnection protects the composing span from deleteSurroundingText.
                    // Keep the edit local until the IME commits it. Never split a surrogate pair.
                    val draft = editable.toString()
                    if (before <= 0) return true
                    // Android reports UTF-16 units or Unicode code points depending on the IME call.
                    var end = if (codePoints) {
                        draft.offsetByCodePoints(draft.length,-minOf(before,draft.codePointCount(0,draft.length)))
                    } else (draft.length-before).coerceAtLeast(0)
                    if (end > 0 && draft[end].isLowSurrogate() && draft[end-1].isHighSurrogate()) end--
                    if (end == 0) { clearPending(); return true }
                    return setComposingText(draft.substring(0,end),1)
                }
                repeat(before.coerceIn(0,32)) { keyOut("backspace") }
                repeat(after.coerceIn(0,32)) { keyOut("delete") }
                return true
            }
            override fun deleteSurroundingText(before: Int, after: Int) = deleteDraftOrSend(before,after,false)
            override fun deleteSurroundingTextInCodePoints(before: Int, after: Int) = deleteDraftOrSend(before,after,true)
            override fun performEditorAction(actionCode: Int): Boolean {
                if (!live()) return false
                if (!finishComposingText()) return false
                keyOut("enter")
                return true
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (!live()) return false
                if (event.action != KeyEvent.ACTION_DOWN) return true
                return this@ScreenKeyboard.onKeyDown(event.keyCode,event)
            }
        }.also { current = it }
    }

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        if (!allowed() || !hasFocus() || !hasWindowFocus()) return false
        val key = when(code) {
            KeyEvent.KEYCODE_DEL -> "backspace"
            KeyEvent.KEYCODE_FORWARD_DEL -> "delete"
            KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER -> "enter"
            KeyEvent.KEYCODE_TAB -> "tab"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_ESCAPE -> "esc"
            else -> null
        }
        if (key != null) {
            if (key=="backspace" && !current?.editable.isNullOrEmpty()) return current?.deleteSurroundingText(1,0) == true
            if (current?.finishComposingText() == false) return true
            keyOut(key)
            return true
        }
        val cp = event.unicodeChar
        if (cp >= 32 && Character.isValidCodePoint(cp) && !event.isCtrlPressed && !event.isAltPressed) {
            if (!textOut(String(Character.toChars(cp)))) Hub.toast("Не удалось отправить символ на ПК")
            return true
        }
        return super.onKeyDown(code,event)
    }
}
