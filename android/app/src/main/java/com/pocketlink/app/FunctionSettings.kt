package com.pocketlink.app

import android.app.AlertDialog
import android.widget.SeekBar

object FunctionSettings {
    fun edgeMotionRow(act: MainActivity) = switchRow(
        act, "Движение у края",
        "Задержите палец у края тачпада, чтобы курсор двигался дальше. В углу — по диагонали.",
        Prefs.edgeMotion, toggleOnRow = true
    ) { Prefs.edgeMotion = it }

    fun remote(act: MainActivity, changed: () -> Unit = {}) {
        val box = vbox(act, 14)
        val label = tv(act, act.getString(R.string.sensitivity_factor, Prefs.pointerSensitivity), 15f)
        box.addView(label)
        box.addView(SeekBar(act).apply {
            max = 25; progress = (Prefs.pointerSensitivity * 10 - 5).toInt().coerceIn(0, 25)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) { if (user) { Prefs.pointerSensitivity = (value + 5) / 10f; label.text = act.getString(R.string.sensitivity_factor, Prefs.pointerSensitivity) } }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) { changed() }
            })
        })
        box.addView(edgeMotionRow(act))
        box.addView(switchRow(act, "Естественная прокрутка", null, Prefs.naturalScroll) { Prefs.naturalScroll = it })
        box.addView(switchRow(act, "Кнопки громкости управляют ПК", null, Prefs.pcVolumeKeys) { Prefs.pcVolumeKeys = it })
        AlertDialog.Builder(act).setTitle("Настройки пульта").setView(android.widget.ScrollView(act).apply { addView(box) })
            .setPositiveButton("Готово", null).setOnDismissListener { changed() }.show()
    }
    fun screen(act: MainActivity, streamInfo: String? = null, changed: (quality: Boolean) -> Unit = {}) {
        val box = vbox(act, 14)
        if (streamInfo != null) {
            box.addView(card(act,14).apply {
                addView(tv(act,streamInfo,15f,T.text,true))
                addView(muted(act,"На неподвижном экране кадров меньше. Это экономит трафик.",13f),lp(t=6,ctx=act))
            },lp(b=10,ctx=act))
        }
        box.addView(switchRow(act, "Касания управляют ПК", "Выключите для просмотра без кликов. Режим ввода меняется на экране трансляции.", Prefs.screenControl) {
            Prefs.screenControl = it
            changed(false)
        })
        box.addView(switchRow(act, "Клавиатура по касанию", "В режиме «Касания» открывать при выборе поля ввода. С тачпадом используйте кнопку клавиатуры.", Prefs.screenAutoKeyboard) {
            Prefs.screenAutoKeyboard = it
            changed(false)
        })
        box.addView(btn(act, "Качество трансляции") {
            AlertDialog.Builder(act).setTitle("Качество экрана").setItems(arrayOf("Экономный · 1280", "Чёткий текст · 1920", "Максимум · 2560", "Плавность · 1280, до 30 кадров/с")) { _, index ->
                Prefs.screenWidth = intArrayOf(1280, 1920, 2560, 1280)[index]
                Prefs.screenQuality = intArrayOf(60, 80, 88, 75)[index]
                Prefs.screenFps = intArrayOf(8, 12, 15, 30)[index]
                changed(true)
            }.show()
        })
        AlertDialog.Builder(act).setTitle("Настройки экрана ПК").setView(android.widget.ScrollView(act).apply { addView(box) })
            .setPositiveButton("Готово", null).show()
    }
}
