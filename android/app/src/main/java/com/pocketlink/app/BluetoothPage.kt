package com.pocketlink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import android.widget.TextView

/** Standard Bluetooth HID reports. The operating system pairs and authenticates the host. */
@SuppressLint("MissingPermission", "ClickableViewAccessibility")
class BluetoothPage(act: MainActivity) : Page(act) {
    private val adapter = (act.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private var profile: BluetoothHidDevice? = null
    private var host: BluetoothDevice? = null
    private var registered = false
    private var shown = false
    private var epoch = 0
    private var starting = false
    private var mouseButtons = 0
    private val controls = mutableListOf<TextView>()
    private val triggers = mutableListOf<SeekBar>()
    private val sticks = mutableListOf<JoystickView>()
    private var arrowsHeld = 0
    private var buttonsHeld = 0
    private var axisX = 0
    private var axisY = 0
    private var rightX = 0
    private var rightY = 0
    private var leftTrigger = -127
    private var rightTrigger = -127
    private val state = muted(act, act.getString(R.string.bt_intro))
    private val pad = TouchpadView(act)
    private val body = vbox(act, 12)
    override val root: View = android.widget.ScrollView(act).apply { addView(body) }

    init {
        body.addView(state)
        body.addView(btn(act, "Включить Bluetooth-пульт", 1) {
            val permissions = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()
            act.askPerms(permissions) {
                if (shown && permitted(Manifest.permission.BLUETOOTH_CONNECT)) start()
            }
        })
        body.addView(btn(act, "Сделать телефон видимым для ПК") {
            val permissions = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE) else emptyArray()
            act.askPerms(permissions) {
                if (!shown || !permitted(Manifest.permission.BLUETOOTH_ADVERTISE)) return@askPerms
                try { act.startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)) }
                catch (_: Exception) { Hub.toast("Открой Bluetooth в настройках телефона") }
            }
        })
        body.addView(btn(act, "Выбрать сопряжённый ПК") { selectHost() })
        pad.callbacks = object : TouchpadView.Callbacks {
            override fun canContinueMotion() = shown && registered && host != null && profile != null
            override fun onMove(dx: Int, dy: Int) {
                var x = dx
                var y = dy
                while (x != 0 || y != 0) {
                    val px = x.coerceIn(-127, 127); val py = y.coerceIn(-127, 127)
                    mouse(px, py, 0)
                    x -= px; y -= py
                }
            }
            override fun onScroll(dx: Int, dy: Int) {
                scrollRemainder += dy
                val ticks = scrollRemainder / 120
                scrollRemainder -= ticks * 120
                if (ticks != 0) mouse(0, 0, ticks.coerceIn(-127, 127))
            }
            override fun onButton(button: Int, down: Boolean) {
                val mask = 1 shl button
                mouseButtons = if (down) mouseButtons or mask else mouseButtons and mask.inv()
                mouse(0, 0, 0)
            }
        }
        body.addView(pad, lp(h = act.dp(180)))
        val keys = hbox(act)
        for ((label, code) in listOf("Esc" to 41, "Enter" to 40, "Пробел" to 44, "⌫" to 42))
            keys.addView(btn(act, label) { keyboard(code); keyboard(0) }.apply{setPadding(act.dp(4),act.dp(8),act.dp(4),act.dp(8))}, lp(0, weight = 1f))
        body.addView(keys,lp(t=8,ctx=act))
        body.addView(muted(act, "Геймпад Bluetooth · направления и кнопки", 12f))
        val arrows=hbox(act)
        val directions=listOf("←" to "Влево","↑" to "Вверх","↓" to "Вниз","→" to "Вправо")
        for ((index,direction) in directions.withIndex()) {
            val (label,description)=direction
            val mask=1 shl index
            arrows.addView(held(label,{ arrowsHeld=arrowsHeld or mask;gamepad() },
                { arrowsHeld=arrowsHeld and mask.inv();gamepad() }).apply {
                contentDescription=description
            }, lp(0,weight=1f,r=if(index<3)4 else 0,ctx=act))
        }
        body.addView(arrows,lp(t=6,ctx=act))
        for(group in listOf("A", "B", "X", "Y", "L", "R", "Start", "Select").withIndex().chunked(4)){
            val buttons = hbox(act)
            for ((index, label) in group) {
                val mask=1 shl index
                buttons.addView(held(label, { buttonsHeld=buttonsHeld or mask;gamepad() },
                    { buttonsHeld=buttonsHeld and mask.inv();gamepad() }),lp(0,weight=1f,r=if(index%4<3)4 else 0,ctx=act))
            }
            body.addView(buttons,lp(t=4,ctx=act))
        }
        val row = hbox(act)
        sticks += JoystickView(act) { x, y -> axisX=x; axisY=y; gamepad() }
        sticks += JoystickView(act) { x, y -> rightX=x; rightY=y; gamepad() }
        for (stick in sticks) row.addView(stick,lp(0,h=act.dp(120),weight=1f))
        body.addView(row)
        for (left in listOf(true,false)) {
            body.addView(tv(act, if (left) "Левый курок" else "Правый курок", 12f))
            body.addView(SeekBar(act).apply {
                triggers.add(this)
                contentDescription=if (left) "Левый курок" else "Правый курок"
                max = 254
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                        if (left) leftTrigger = progress - 127 else rightTrigger = progress - 127
                        gamepad()
                    }
                    override fun onStartTrackingTouch(bar: android.widget.SeekBar) {}
                    override fun onStopTrackingTouch(bar: android.widget.SeekBar) { bar.progress = 0 }
                })
            })
        }
    }

    override val hasSettings = true
    override fun openSettings() {
            val names = arrayOf("A", "B", "X", "Y", "L", "R", "Start", "Select")
            AlertDialog.Builder(act).setTitle("Переназначить кнопку").setItems(names) { _, index ->
                AlertDialog.Builder(act).setTitle(names[index]).setSingleChoiceItems(
                    Array(16) { "Кнопка " + (it + 1) }, Prefs.gamepadButton(index)
                ) { dialog, selected ->
                    buttonsHeld = 0
                    gamepad()
                    Prefs.setGamepadButton(index, selected)
                    dialog.dismiss()
                }.show()
            }.show()
            }

    private var scrollRemainder = 0
    private fun held(label: String, down: () -> Unit, up: () -> Unit): View = btn(act,label) { down();up() }.apply {
        controls.add(this)
        setPadding(act.dp(3),act.dp(8),act.dp(3),act.dp(8))
        setOnTouchListener { view,event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    view.isPressed=true
                    setTextColor(T.accent)
                    down()
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> {
                    view.isPressed=false
                    setTextColor(T.text)
                    up()
                }
            }
            true
        }
    }

    private fun report(id: Int, bytes: ByteArray) {
        val target = host ?: return
        runCatching { profile?.sendReport(target, id, bytes) }
    }
    private fun mouse(x: Int, y: Int, wheel: Int) = report(1, byteArrayOf(mouseButtons.toByte(), x.toByte(), y.toByte(), wheel.toByte()))
    private fun keyboard(code: Int) = report(2, byteArrayOf(0, 0, code.toByte(), 0, 0, 0, 0, 0))
    private fun gamepad() = report(3, gamepadReport())
    internal fun gamepadReport():ByteArray {
        var buttons=0
        for(index in 0..7) if(buttonsHeld and (1 shl index)!=0) buttons=buttons or (1 shl Prefs.gamepadButton(index))
        fun axis(negative:Int,positive:Int,stick:Int)=when(arrowsHeld and (negative or positive)) {
            0 -> stick
            negative -> -127
            positive -> 127
            else -> 0
        }.toByte()
        // Bit order follows the four direction controls: left, up, down, right.
        return byteArrayOf(buttons.toByte(),(buttons shr 8).toByte(),axis(1,8,axisX),axis(2,4,axisY),
            rightX.toByte(),rightY.toByte(),leftTrigger.toByte(),rightTrigger.toByte())
    }

    private fun permitted(permission:String):Boolean {
        if (Build.VERSION.SDK_INT < 31 || Features.granted(permission)) return true
        state.setText(R.string.bt_nearby_denied)
        return false
    }

    private fun selectHost() {
        if (Build.VERSION.SDK_INT>=31 && !permitted(Manifest.permission.BLUETOOTH_CONNECT)) return
        if (!registered) { Hub.toast("Сначала включи Bluetooth-пульт"); return }
        try {
            val devices = adapter?.bondedDevices?.toList().orEmpty()
            if (devices.isEmpty()) { Hub.toast("Сначала создай пару с ПК в настройках Bluetooth"); return }
            AlertDialog.Builder(act).setTitle("Выбрать ПК").setItems(devices.map { it.name ?: it.address }.toTypedArray()) { _, index ->
                if (shown && runCatching { profile?.connect(devices[index]) }.getOrNull() != true)
                    state.setText(R.string.bt_connection_failed)
            }.show()
        } catch (_: SecurityException) { state.setText(if(Build.VERSION.SDK_INT>=31) R.string.bt_nearby_denied else R.string.bt_hid_denied) }
    }

    private fun start() {
        val radio = adapter
        if (radio == null) { state.setText(R.string.bt_radio_missing); return }
        if (!runCatching { radio.isEnabled }.getOrDefault(false)) { state.setText(R.string.bt_radio_disabled); return }
        if (starting || registered) return
        val attempt = ++epoch
        starting = true
        state.setText(R.string.bt_starting)
        fun current() = shown && epoch == attempt
        fun fail(message:String) {
            if (!current()) return
            release()
            state.text = message
        }
        val listener=object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(type: Int, proxy: BluetoothProfile) {
                val hid = proxy as? BluetoothHidDevice
                if (!current() || hid == null) {
                    runCatching { radio.closeProfileProxy(type, proxy) }
                    fail(act.getString(R.string.bt_hid_unavailable))
                    return
                }
                profile = hid
                val description = BluetoothHidDeviceAppSdpSettings("PocketLink", "Mouse, keyboard and gamepad", "PocketLink", 0, descriptor)
                val callback=object : BluetoothHidDevice.Callback() {
                    override fun onAppStatusChanged(device: BluetoothDevice?, active: Boolean) {
                        if (!current() || profile !== hid) return
                        if (!active) { fail("Система выключила Bluetooth-пульт. Нажмите «Включить Bluetooth-пульт» ещё раз."); return }
                        registered = true
                        starting = false
                        state.text = "Готово. Выбери сопряжённый ПК."
                    }
                    override fun onConnectionStateChanged(device: BluetoothDevice, connection: Int) {
                        if (!current() || profile !== hid) return
                        val next = if (connection == BluetoothProfile.STATE_CONNECTED) device else null
                        if (next == null && host != null && device != host) return
                        if (next != host) resetInput()
                        host = next
                        state.text = if (host != null) "Подключено: " + (runCatching { device.name }.getOrNull() ?: "ПК") else "Нет Bluetooth-связи с ПК"
                    }
                }
                if (!runCatching { hid.registerApp(description, null, null, act.mainExecutor, callback) }.getOrDefault(false))
                    fail(act.getString(R.string.bt_hid_denied))
            }
            override fun onServiceDisconnected(type: Int) {
                fail("Bluetooth-соединение прервано. Включите пульт ещё раз.")
            }
        }
        if (!runCatching { radio.getProfileProxy(act, listener, BluetoothProfile.HID_DEVICE) }.getOrDefault(false)) {
            fail(act.getString(R.string.bt_hid_unavailable))
        } else state.postDelayed({
            if (current() && starting) fail("Bluetooth не ответил. Выключите и включите Bluetooth на телефоне и повторите.")
        },10000)
    }

    override fun onShow() { shown = true; pad.sensitivity = Prefs.pointerSensitivity }
    override fun onHide() {
        shown = false
        release()
        state.setText(R.string.bt_intro)
    }
    private fun resetInput() {
        pad.cancelGesture()
        mouseButtons = 0; scrollRemainder=0; buttonsHeld=0; arrowsHeld=0; axisX=0; axisY=0
        rightX = 0; rightY = 0; leftTrigger = -127; rightTrigger = -127
        controls.forEach { it.isPressed=false;it.setTextColor(T.text) }
        sticks.forEach { it.reset() }
        triggers.forEach { it.progress=0 }
        mouse(0, 0, 0); keyboard(0); gamepad()
    }
    private fun release() {
        epoch++
        starting = false
        resetInput()
        runCatching { profile?.unregisterApp() }
        profile?.let { runCatching { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it) } }
        profile = null; host = null; registered = false
    }

    companion object {
        // Three independent input reports, without vendor drivers.
        private val descriptor = intArrayOf(
            0x05,0x01,0x09,0x02,0xA1,0x01,0x85,0x01,0x09,0x01,0xA1,0x00,
            0x05,0x09,0x19,0x01,0x29,0x03,0x15,0x00,0x25,0x01,0x95,0x03,0x75,0x01,0x81,0x02,
            0x95,0x01,0x75,0x05,0x81,0x03,0x05,0x01,0x09,0x30,0x09,0x31,0x09,0x38,
            0x15,0x81,0x25,0x7F,0x75,0x08,0x95,0x03,0x81,0x06,0xC0,0xC0,
            0x05,0x01,0x09,0x06,0xA1,0x01,0x85,0x02,0x05,0x07,0x19,0xE0,0x29,0xE7,
            0x15,0x00,0x25,0x01,0x75,0x01,0x95,0x08,0x81,0x02,0x75,0x08,0x95,0x01,0x81,0x03,
            0x19,0x00,0x29,0x65,0x15,0x00,0x25,0x65,0x75,0x08,0x95,0x06,0x81,0x00,0xC0,
            0x05,0x01,0x09,0x05,0xA1,0x01,0x85,0x03,0x05,0x09,0x19,0x01,0x29,0x10,
            0x15,0x00,0x25,0x01,0x75,0x01,0x95,0x10,0x81,0x02,
            0x05,0x01,0x09,0x30,0x09,0x31,0x09,0x33,0x09,0x34,0x09,0x32,0x09,0x35,
            0x15,0x81,0x25,0x7F,0x75,0x08,0x95,0x06,0x81,0x02,0xC0
        ).map { it.toByte() }.toByteArray()
    }
}
