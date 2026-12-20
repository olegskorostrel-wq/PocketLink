package com.pocketlink.app

import android.app.Activity
import android.os.Bundle

/** Невидимая Activity: в фокусе читает буфер обмена телефона и отправляет на ПК. */
class ClipSendActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        Hub.init(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        Hub.sendCurrentClipboard()
        finish()
    }
}
