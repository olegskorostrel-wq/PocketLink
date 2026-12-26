package com.pocketlink.app

import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.TextView

/** The same relative pointer gestures as the remote, on a transparent video surface. */
internal class ScreenTouchpad(
    private val act: MainActivity,
    private val current: () -> PcConnection?
) : TouchpadView.Callbacks {
    private var gesture: PcConnection? = null
    private var pressed: PcConnection? = null
    private var pressedKey = -1
    private val keys = mutableMapOf<Int,TextView>()
    val surface = TouchpadView(act, overScreen = true).apply {
        visibility = View.GONE
        callbacks = this@ScreenTouchpad
        contentDescription = "Тачпад поверх экрана ПК"
    }
    val buttons = hbox(act).apply {
        visibility = View.GONE
        for ((key,name) in listOf(0 to "Левая",2 to "Колесо",1 to "Правая")) {
            val control = btn(act, name) {
                val pc = current() ?: return@btn
                if (pressed != null) return@btn
                keys[key]?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                pc.button(key,true)
                pc.button(key,false)
            }.apply {
                contentDescription = if (key == 2) "Средняя кнопка мыши" else "$name кнопка мыши"
                setPadding(act.dp(3),act.dp(7),act.dp(3),act.dp(7))
            }
            keys[key] = control
            addView(control,lp(0,weight=1f,r=if(key==1) 0 else 6,ctx=act))
        }
    }

    fun display(enabled: Boolean, showButtons: Boolean) {
        if (!enabled) cancel()
        surface.sensitivity = Prefs.pointerSensitivity
        surface.visibility = if (enabled) View.VISIBLE else View.GONE
        buttons.visibility = if (enabled && showButtons) View.VISIBLE else View.GONE
    }

    override fun beginGesture(): Boolean {
        gesture = current()
        return gesture != null
    }

    private fun recipient(): PcConnection? {
        val pc = gesture ?: return null
        if (pc.isConnected && pc === current()) return pc
        cancel()
        return null
    }

    override fun canContinueMotion() = recipient() != null
    override fun onMove(dx: Int, dy: Int) { recipient()?.move(dx,dy) }
    override fun onScroll(dx: Int, dy: Int) {
        val direction = if (Prefs.naturalScroll) 1 else -1
        recipient()?.scroll(dx*direction,dy*direction)
    }

    override fun onButton(button: Int, down: Boolean) {
        if (!down) {
            if (button == pressedKey) release()
            return
        }
        val pc = recipient() ?: return
        if (pressed != null) return
        pressed = pc
        pressedKey = button
        pc.button(button,true)
        keys[button]?.isPressed = true
    }

    private fun release() {
        val pc = pressed ?: return
        val key = pressedKey
        pressed = null
        pressedKey = -1
        // Never send the release for an old drag to a newly selected PC.
        pc.button(key,false)
        keys[key]?.isPressed = false
    }

    fun cancel() {
        surface.cancelGesture()
        release()
        gesture = null
        keys.values.forEach {
            it.cancelPendingInputEvents()
            it.isPressed = false
        }
    }
}
