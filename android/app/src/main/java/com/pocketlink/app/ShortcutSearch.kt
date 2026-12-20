package com.pocketlink.app

import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.widget.doAfterTextChanged
import java.util.Locale

/** Search names and words normally, but parse Ctrl+C as keys, not 'c' inside 'ctrl'. */
internal class ShortcutQuery(value: String) {
    private val normalized = clean(value.trim())
    private val words = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
    private val combination = normalized.takeIf { '+' in it }?.split('+')
        ?.map { keyName(it.trim()) }?.takeIf { it.size >= 2 && it.none(String::isEmpty) }

    fun matches(name: String, key: String, mods: List<String>, keywords: String = ""): Boolean {
        if (words.isEmpty()) return true
        val hotkey = keyName(key)
        val modifiers = mods.map(::keyName)
        if (combination != null) {
            return hotkey == combination.last() && modifiers.sorted() == combination.dropLast(1).sorted()
        }
        val text = clean("$name $keywords")
        return words.all { word ->
            val part = keyName(word)
            if (part.length == 1 && part[0] in 'a'..'z') hotkey == part
            else hotkey == part || part in modifiers || text.contains(word) ||
                (word.length >= 3 && (hotkey.contains(part) || modifiers.any { it.contains(part) }))
        }
    }

    private fun clean(value: String) = value.lowercase(Locale.ROOT).replace('ё','е')
    private fun keyName(value: String) = when (val v = clean(value)) {
        "control" -> "ctrl"
        "windows" -> "win"
        "escape" -> "esc"
        "del" -> "delete"
        else -> v
    }
}

internal class ShortcutSearch(private val act: MainActivity, hint: String, private val changed: () -> Unit) {
    private val clear = btn(act, "×") { clearQuery() }.apply {
        contentDescription = "Очистить поиск"
        textSize = 22f
        setPadding(0,0,0,0)
        visibility = View.GONE
    }
    private val query: EditText = input(act,hint).apply {
        setSingleLine()
        filters = arrayOf(android.text.InputFilter.LengthFilter(128))
        isSaveEnabled = false
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) { hideKeyboard(); true } else false
        }
        doAfterTextChanged { value ->
            clear.visibility = if (value.isNullOrEmpty()) View.GONE else View.VISIBLE
            changed()
        }
    }
    val view = hbox(act).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(query,lp(w=0,weight=1f,ctx=act))
        addView(clear,lp(w=act.dp(48),h=act.dp(48),l=6,ctx=act))
    }
    val text: String get() = query.text.toString()
    private fun clearQuery() = query.setText("")
    fun editing() = query.hasFocus()
    fun hideKeyboard() {
        if (!query.hasFocus()) return
        act.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(query.windowToken,0)
        query.clearFocus()
    }
}
