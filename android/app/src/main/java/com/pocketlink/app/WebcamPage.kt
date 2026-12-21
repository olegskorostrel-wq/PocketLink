package com.pocketlink.app

import android.app.AlertDialog
import android.view.View

class WebcamPage(act: MainActivity) : Page(act) {
    private val lenses = PhoneCameraService.availableFacings(act)
    private val labels = lenses.map { when (it) {
        "front" -> "Передняя"
        "external" -> "Внешняя"
        else -> "Задняя"
    } }
    private var facing = Prefs.cameraFacing.takeIf { it in lenses } ?: lenses.first()
    private val selector = Segmented(act, labels, ::chooseLens)

    private fun chooseLens(index: Int) {
        val next = lenses.getOrNull(index) ?: return
        if (next == facing || session.waiting || PhoneCameraService.starting) return
        if (PhoneCameraService.active && (!shown || !allowed() || !PhoneCameraService.start(act,next))) return
        facing = next
        Prefs.cameraFacing = next
        note = ""
        render()
    }
    private var shown=false
    private var note=""
    private val session = WebcamSession(act, { shown && root.isShown }, { facing },
        changed = { if (shown) render() }, problem = { note = it })
    private val status = muted(act, "")
    private val preview = CameraPreview(act).apply { visibility = View.GONE }
    private val start = btn(act,"Использовать как веб-камеру",1) { session.prepare() }
    private val stop = btn(act,"Остановить веб-камеру") {
        note="Камера остановлена"
        session.stop()
    }
    override val hasSettings = true
    private fun qualityLabel() = when(Prefs.cameraQuality) { "economy" -> "480p · до 10 кадров/с"; "quality" -> "1080p · до 30 кадров/с"; else -> "720p · до 30 кадров/с" }
    private val quality = muted(act, qualityLabel())
    private val hint = muted(act, "")
    private val compact = act.resources.configuration.run {
        screenWidthDp >= 540 && screenWidthDp > screenHeightDp && screenHeightDp < 490
    }
    override fun openSettings() {
        AlertDialog.Builder(act).setTitle("Настройки веб-камеры").setItems(arrayOf("Выбор камеры", "Качество: " + qualityLabel(), "Работа в фоне")) { _, item ->
            if(item==0) AlertDialog.Builder(act).setTitle("Выбор камеры")
                .setSingleChoiceItems(labels.map { "$it камера" }.toTypedArray(), lenses.indexOf(facing)) { dialog, index ->
                    dialog.dismiss()
                    chooseLens(index)
                }.setNegativeButton("Отмена", null).show()
            else if (item==2) {
                AlertDialog.Builder(act).setTitle("Работа камеры в фоне")
                    .setMessage("Дождитесь видео на телефоне, затем переключитесь в другое приложение. Передачу можно остановить из уведомления PocketLink.\n\nЕсли видео пропадает, откройте «Разрешения Android» и проверьте показ уведомлений и работу в фоне без ограничений. На некоторых телефонах есть отдельное ограничение в настройках батареи.\n\nПосле потери связи или отзыва доступа понадобится запустить камеру вручную.")
                    .setPositiveButton("Разрешения Android") { _,_ -> act.openUtility(DevicePage(act,"Разрешения Android")) }
                    .setNegativeButton("Закрыть",null).show()
            }
            else { val keys=listOf("economy","balanced","quality")
                AlertDialog.Builder(act).setTitle("Качество камеры").setSingleChoiceItems(arrayOf("Экономный · 480p / 10 кадров/с","Сбалансированный · 720p / 30 кадров/с","Чёткий · 1080p / 30 кадров/с"),keys.indexOf(Prefs.cameraQuality).coerceAtLeast(0)) { dialog,index ->
                    Prefs.cameraQuality=keys[index]; quality.text=qualityLabel();dialog.dismiss()
                    if(shown && PhoneCameraService.active && allowed()) PhoneCameraService.start(act,facing)
                }.setNegativeButton("Отмена",null).show()
            }
        }.setNegativeButton("Закрыть",null).show()
    }
    override val root: View = android.widget.ScrollView(act).apply {
        val config = resources.configuration
        val wide = config.screenWidthDp >= 540 && config.screenWidthDp > config.screenHeightDp
        val edge = if (compact) 8 else 16
        val space = if (compact) 6 else 12
        val maxWidth = if (wide) 1080 else 600
        val controls = vbox(act).apply {
            addView(if (compact) tv(act,"Веб-камера",17f,T.text,true) else pageHeading(act, "Веб-камера"))
            if (lenses.size > 1) addView(selector.view,lp(t=space,ctx=act))
            else addView(tv(act, labels.single() + " камера", 16f, T.text, true), lp(t=space,ctx=act))
            addView(start,lp(t=space,ctx=act))
            addView(stop,lp(t=space,ctx=act))
            addView(quality,lp(t=6,ctx=act))
        }
        // Keep the live picture and its stop control above the fold, including
        // on landscape phones. Long setup and error messages can still scroll.
        val video = if (wide) vbox(act) else controls
        video.addView(preview,lp(-2,-2,t=if (wide) 0 else space,ctx=act).apply {
            gravity=android.view.Gravity.CENTER_HORIZONTAL
        })
        (if (wide && !compact) controls else video).addView(status,lp(t=space,ctx=act))
        video.addView(hint,lp(t=space,ctx=act))
        val content = if (wide) hbox(act,edge).apply {
            gravity=android.view.Gravity.TOP
            addView(controls,lp(0,weight=1f))
            addView(video,lp(0,weight=1.15f,l=16,ctx=act))
        } else controls.apply { val p=act.dp(edge);setPadding(p,p,p,p) }
        val width = if (config.screenWidthDp >= maxWidth) act.dp(maxWidth) else -1
        addView(content, android.widget.FrameLayout.LayoutParams(width,-2,android.view.Gravity.CENTER_HORIZONTAL))
    }

    private fun allowed() = session.allowed
    private fun render() {
        val active=PhoneCameraService.active
        val waiting=session.waiting
        selector.select(lenses.indexOf(facing))
        status.text=when {
            Hub.state!=Hub.State.ONLINE -> "Подключитесь к ПК, чтобы использовать камеру."
            !allowed() -> act.getString(R.string.camera_denied_pc)
            active -> PhoneCameraService.message
            waiting -> "Проверяю готовность камеры на ПК…"
            note.isNotEmpty() -> note
            else -> PhoneCameraService.lastInterruption ?: "На ПК установите компонент в разделе «Веб-камера» и выберите PocketLink Camera в программе видеосвязи. В Windows 10 нужна поддержка DirectShow."
        }
        preview.visibility=if(active && allowed()) View.VISIBLE else View.GONE
        preview.refresh()
        // After the first frame show the negotiated size and limit, including
        // lower settings imposed by the camera or the network.
        val format=if (active && allowed() && Hub.state==Hub.State.ONLINE) PhoneCameraService.outputFormat else null
        quality.text=format ?: qualityLabel()
        quality.visibility=if(active && format==null) View.GONE else View.VISIBLE
        status.visibility=if(format==null) View.VISIBLE else View.GONE
        hint.text=if (active) "Можно свернуть приложение. Чтобы выключить камеру, нажмите «Остановить» в уведомлении PocketLink." else
            "Если видео прерывается при сворачивании, откройте настройки веб-камеры → «Работа в фоне»."
        hint.visibility=if(active && compact) View.GONE else View.VISIBLE
        start.visibility=if(active || waiting || !allowed()) View.GONE else View.VISIBLE
        stop.visibility=if(active || waiting) View.VISIBLE else View.GONE
        stop.text=if(waiting) "Отменить запуск" else "Остановить веб-камеру"
    }

    override fun onShow() {
        shown=true
        note=""
        render()
    }
    override fun onHub(ev:String,data:Any?) {
        if(!shown)return
        if (ev == "camera.rate") {
            if (allowed()) PhoneCameraService.outputFormat?.let { quality.text=it }
            return
        }
        if (ev == "state") note = ""
        if (ev == "camera.local") note = PhoneCameraService.message
        session.onHub(ev, data)
    }
    override fun onHide() {
        shown=false
        preview.release()
        session.close()
        super.onHide()
    }
}
