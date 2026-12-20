package com.pocketlink.app

import android.view.View
import android.widget.ScrollView
import android.widget.SeekBar
import org.json.JSONObject

class MixerPage(act: MainActivity) : Page(act) {
    private val body = vbox(act, 12)
    override val root: View = ScrollView(act).apply { addView(body) }
    private var shown=false
    private var connection:PcConnection?=null
    private var requestId:String?=null
    private var picker:android.app.AlertDialog?=null
    private var usable=false
    private val timeout=Runnable { if(shown && requestId!=null) errorState("ПК не ответил. Проверьте подключение и повторите запрос.") }

    private fun allowed() = shown && Hub.state==Hub.State.ONLINE && Hub.can("audio")
    private fun reset() {
        Hub.main.removeCallbacks(timeout)
        requestId=null
        picker?.dismiss();picker=null
        body.removeAllViews()
        body.addView(pageHeading(act, "Звук компьютера"))
    }
    private fun errorState(text:String) {
        reset()
        body.addView(muted(act,text))
        body.addView(btn(act,"Повторить") { request() }, lp(t=10,ctx=act))
    }
    private fun request(output:String?=null) {
        if(!shown)return
        reset()
        val pc=Hub.conn
        connection=pc
        usable=allowed()
        when {
            Hub.state!=Hub.State.ONLINE || pc==null ->
                body.addView(emptyState(act,"Нет связи с ПК","Подключите компьютер для управления звуком.","Подключить") { act.showSettings() })
            !usable -> body.addView(muted(act,"Разрешите управление звуком для этого телефона в PocketLink на ПК."))
            else -> {
                body.addView(muted(act,if(output==null)"Загружаю аудиоустройства…" else "Переключаю выход звука…"))
                requestId=java.util.UUID.randomUUID().toString()
                val message=JSONObject().put("requestId",requestId)
                if(output!=null) message.put("id",output)
                pc.sendJson(message.put("t",if(output==null)"mixer.get" else "mixer.output"))
                Hub.main.postDelayed(timeout,8000)
            }
        }
    }

    override fun onShow() { shown=true; request() }
    override fun onHide() {
        shown=false
        connection=null
        reset()
    }

    override fun onHub(ev: String, data: Any?) {
        if(!shown)return
        if(ev=="state" || ev=="config") {
            if(connection!==Hub.conn || usable!=allowed() || ev=="state") request()
            return
        }
        if(ev!="json" || !allowed() || connection!==Hub.conn)return
        val message=data as? JSONObject ?: return
        val type=message.optString("t")
        val tag=message.optString("requestId")
        if(tag.isNotEmpty() && tag!=requestId)return
        if(type=="denied" && message.optString("what")=="audio") {
            errorState("Доступ к звуку запрещён на ПК. Проверьте разрешения этого телефона.")
            return
        }
        if(type=="mixer.error" || type=="busy" && message.optString("for").startsWith("mixer.")) {
            errorState(message.optString("message","Не удалось загрузить микшер."))
            return
        }
        if(type!="mixer.list" || requestId==null)return
        if(message.optString("error").isNotBlank()) {errorState(message.getString("error"));return}
        reset()
        val target=connection ?: return
        fun valid() = allowed() && connection===target && Hub.conn===target
        body.addView(btn(act, "Обновить", 3) { if(valid())request() }, lp(b = 8, ctx = act))
        val outputs = message.optJSONArray("outputs")
        if (outputs!=null && outputs.length()>0) {
            val names=Array(outputs.length()){i -> outputs.getJSONObject(i).optString("name")}
            val selected=names.indices.firstOrNull{outputs.getJSONObject(it).optBoolean("default")} ?: -1
            val label=names.getOrNull(selected)?.let{"Выход звука · $it"} ?: "Выход звука"
            body.addView(btn(act,label) {
                if(valid()) picker=android.app.AlertDialog.Builder(act).setTitle("Выход звука ПК")
                    .setSingleChoiceItems(names,selected) { dialog,index ->
                        dialog.dismiss()
                        if(valid() && index!=selected) request(outputs.getJSONObject(index).optString("id"))
                    }.setNegativeButton("Отмена",null).show()
            })
        }
        body.addView(sectionTitle(act, "Микрофон ПК"))
        val mic = hbox(act)
        mic.addView(btn(act, "Выключить", 3) { if(valid()) Hub.send("mixer.microphone", "muted" to true) }, lp(0, weight = 1f, r = 8, ctx = act))
        mic.addView(btn(act, "Включить", 3) { if(valid()) Hub.send("mixer.microphone", "muted" to false) }, lp(0, weight = 1f))
        body.addView(mic)
        body.addView(sectionTitle(act, "Громкость приложений"))
        val items = message.optJSONArray("items") ?: return
        if (items.length() == 0) body.addView(muted(act, "Запустите воспроизведение на ПК и нажмите «Обновить»."))
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val panel = card(act, 12)
            panel.addView(tv(act, item.optString("name"), 16f, T.text, true))
            val outputName = item.optString("deviceName").ifBlank {
                (0 until (outputs?.length() ?: 0)).mapNotNull { outputs?.optJSONObject(it) }
                    .firstOrNull { it.optString("id") == item.optString("device") }?.optString("name") ?: ""
            }
            if (outputName.isNotBlank()) panel.addView(muted(act, outputName, 12f))
            val label = tv(act, item.optInt("volume").toString() + "%", 13f)
            var muted=item.optBoolean("muted")
            val bar = SeekBar(act).apply {
                contentDescription="Громкость · "+item.optString("name")
                max = 100
                progress = item.optInt("volume")
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { label.text = label.context.getString(R.string.volume_percent, p) }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {
                        if(valid()) Hub.send("mixer.set", "device" to item.optString("device"), "id" to item.optString("id"), "volume" to s.progress, "muted" to muted, "preserveMute" to true)
                    }
                })
            }
            panel.addView(label)
            panel.addView(bar)
            panel.addView(switchRow(act, "Без звука", null, muted, toggleOnRow=true) {
                muted=it
                if(valid()) Hub.send("mixer.set", "device" to item.optString("device"), "id" to item.optString("id"), "volume" to bar.progress, "muted" to it)
            })
            body.addView(panel, lp(t = 8, ctx = act))
        }
    }
}
