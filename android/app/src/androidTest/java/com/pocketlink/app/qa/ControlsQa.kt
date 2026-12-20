package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Synthetic peers and in-memory protocol output. Never connect to a real PC or read the host clipboard. */
internal class ControlsQa(private val runner: Instrumentation) {
    private val ctx = runner.targetContext
    private lateinit var dir: File
    private val results = mutableListOf<String>()
    private lateinit var act: MainActivity
    private val a = SavedPc("127.0.0.1","Домашний ПК","qa-key-a",emptyList(),"a".repeat(64))
    private val b = SavedPc("127.0.0.1","Компьютер с очень длинным названием в кабинете","qa-key-b",emptyList(),"b".repeat(64))
    private val wireA = ByteArrayOutputStream()
    private val wireB = ByteArrayOutputStream()
    private val peerA by lazy { peer(wireA) }
    private val peerB by lazy { peer(wireB) }
    private val fp = Hub.javaClass.getDeclaredField("activeFingerprint").apply { isAccessible = true }
    private fun peer(wire: ByteArrayOutputStream) = PcConnection(object : PcConnection.Listener {
        override fun onConnected(host:String) {}
        override fun onDisconnected(reason:String) {}
        override fun onAuthFailed(reason:Int) {}
        override fun onClipboard(text:String) {}
        override fun onJson(msg:JSONObject) {}
        override fun onScreen(jpeg:ByteArray) {}
        override fun onTransfer(t:Transfer) {}
        override fun openIncomingFile(name:String,size:Long):IncomingTarget? = null
    }).also {
        it.javaClass.getDeclaredField("out").apply { isAccessible = true }.set(it, wire)
        it.javaClass.getDeclaredField("isConnected").apply { isAccessible = true }.setBoolean(it,true)
    }
    private fun ui(action: () -> Unit) {
        var problem: Throwable? = null
        runner.runOnMainSync { try { action() } catch(t: Throwable) { problem = t } }
        problem?.let { throw it }
    }
    private fun stable(ms: Long = 300) { runner.waitForIdleSync(); Thread.sleep(ms); runner.waitForIdleSync() }
    private fun waitFor(condition: () -> Boolean) {
        repeat(60) {
            var ok = false
            ui { ok = condition() }
            if (ok) return
            Thread.sleep(100)
        }
        error("timeout")
    }
    private fun shot(name: String) {
        stable()
        val image = checkNotNull(runner.uiAutomation.takeScreenshot())
        try { File(dir,"$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) } }
        finally { image.recycle() }
    }
    private fun test(name: String, action: () -> Unit) {
        val result = runCatching { action(); "PASS $name" }.getOrElse { failure ->
            val loc = failure.stackTrace.firstOrNull { it.fileName == "ControlsQa.kt" }?.lineNumber
            "FAIL $name ($loc): ${failure.javaClass.simpleName} ${failure.message?.take(85)}"
        }
        results += result
        runner.sendStatus(0, Bundle().apply { putString("stream",result+"\n") })
    }
    private fun visible(v: View = act.window.decorView): List<View> =
        if (v.visibility != View.VISIBLE) emptyList() else listOf(v) +
            if (v is ViewGroup) (0 until v.childCount).flatMap { visible(v.getChildAt(it)) } else emptyList()
    private fun fields() = visible().filterIsInstance<EditText>()
    private fun labels() = visible().filterIsInstance<TextView>().map { it.text.toString() }
    private fun button(label: String) = visible().filterIsInstance<TextView>().first { it.text.toString() == label }
    private fun tap(text: String) {
        var target: View = button(text)
        while (!target.isClickable) target = target.parent as? View ?: error("No action for $text")
        check(target.isEnabled && target.performClick())
    }
    private fun attach(pc: SavedPc?) {
        Hub.state = if (pc != null) Hub.State.ONLINE else Hub.State.OFF
        Hub.conn = when (pc) { a -> peerA; b -> peerB; else -> null }
        fp.set(Hub, pc?.fingerprint.orEmpty())
        Hub.pcName = pc?.name.orEmpty()
        Hub.allow = JSONObject().put("commands",true).put("processes",true).put("keyboard",true)
            .put("audio",true).put("clipboard",true).put("files",false)
        act.onHub("state",null)
        act.onHub("config",null)
    }
    private fun openBuffer() {
        act.openUtility(FilesPage(act).apply { openClipboard() })
    }
    private fun volume(key: Int, repeat: Int = 0, up: Boolean = false): Boolean {
        val event = KeyEvent(1000L,1000L+repeat*210L,if(up) KeyEvent.ACTION_UP else KeyEvent.ACTION_DOWN,key,repeat)
        val fn = act.javaClass.getDeclaredMethod("handleVolumeKey",KeyEvent::class.java).apply { isAccessible=true }
        return fn.invoke(act,event) as Boolean
    }
    private val draftText = "  Проверка 👋\nВторая строка  "
    private fun draftField() = fields().single { it.hint.toString() == "Напишите текст для ПК" }
    private fun saved(id: String) = ctx.getSharedPreferences("pocketlink",Context.MODE_PRIVATE)
        .getString("clipboard_draft_$id",null)
    private fun testEditor(resume: Boolean) {
        lateinit var box: EditText
        ui { tap("Черновик") }
        waitFor { fields().singleOrNull()?.isEnabled == true }
        ui { box = draftField() }
        if (resume) {
            test("real process restart restores the same device draft") {
                ui { check(box.text.toString() == draftText) }
            }
            test("forget wipes only that draft, rejecting a delayed write") {
                check(Prefs.saveClipboardDraft(b.fingerprint,"Второй"))
                Prefs.removePc(a)
                check(saved(a.fingerprint)==null)
                check(!Prefs.saveClipboardDraft(a.fingerprint,"late"))
                check(Prefs.clipboardDraft(b.fingerprint)=="Второй")
                Prefs.savePc(a)
            }
            return
        }
        test("editor stores just the encrypted draft and keeps spaces, emoji and newlines") {
            ui {
                box.setText(draftText)
                box.setSelection(6)
            }
            waitFor { "Сохранено на устройстве" in labels() }
            val raw=checkNotNull(saved(a.fingerprint))
            check(raw.startsWith("keystore:") && !raw.contains("Проверка"))
            check(Prefs.clipboardDraft(a.fingerprint)==draftText)
            check(Prefs.clipboardDraft(b.fingerprint)=="")
        }
        shot("draft")
        ui {
            box.requestFocus()
            act.getSystemService(InputMethodManager::class.java).showSoftInput(box,InputMethodManager.SHOW_IMPLICIT)
            act.onHub("clip","Чужой текст")
            act.onHub("config",null)
        }
        stable(460)
        shot("draft-ime")
        test("incoming clipboard never overwrites the editor or changes the selection") {
            ui { check(box.text.toString()==draftText && box.selectionStart==6 && box.hasFocus()) }
        }
        ui { act.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(box.windowToken,0) }
        stable()
        test("denied clipboard keeps local text but does not permit sending") {
            ui {
                Hub.allow.put("clipboard",false)
                act.onHub("config",null)
                check(!button("В буфер ПК").isEnabled && box.text.toString()==draftText)
            }
        }
        shot("draft-denied")
        test("switching destination hides the original without touching either wire") {
            ui {
                wireA.reset();wireB.reset()
                attach(b)
                check(fields().isEmpty())
            }
            stable(160)
            check(!wireA.toString("UTF-8").contains("Проверка") && !wireB.toString("UTF-8").contains("Проверка"))
        }
        shot("draft-switched")
        ui { tap("Открыть черновик этого ПК") }
        waitFor { fields().singleOrNull()?.isEnabled==true }
        test("second PC opens its own empty draft and an offline edit persists") {
            ui { check(draftField().length()==0); attach(null);draftField().setText("Для кабинета") }
            waitFor { "Сохранено на устройстве" in labels() }
            check(Prefs.clipboardDraft(b.fingerprint)=="Для кабинета")
            ui { check(!button("В буфер ПК").isEnabled) }
        }
        shot("draft-offline")
        ui { act.navigateBack();attach(a);tap("Черновик") }
        waitFor { fields().singleOrNull()?.isEnabled==true }
        test("UTF-8 limit stops oversized text and keeps the previous saved version") {
            ui {
                val e = draftField()
                check(e.text.toString()==draftText)
                e.setText("я".repeat(65537))
                check(!button("В буфер ПК").isEnabled && labels().any { "128 КБ" in it })
                e.setText(draftText)
            }
            waitFor { "Сохранено на устройстве" in labels() }
            check(Prefs.clipboardDraft(a.fingerprint)==draftText)
        }
        test("manual send enqueues one exact clipboard request for the selected PC only") {
            ui { wireA.reset();wireB.reset();tap("В буфер ПК") }
            stable(300)
            val actual=wireA.toByteArray()
            check(actual.size==9+draftText.toByteArray().size && actual[4].toInt()==Proto.CLIPBOARD_REQUEST)
            check(String(actual.copyOfRange(9,actual.size),Charsets.UTF_8)==draftText)
            check(wireB.size()==0)
            ui { attach(null);act.navigateBack();attach(a) }
        }
        test("repeated clipboard read requests coalesce and revocation clears the pending request") {
            ui {
                wireA.reset()
                tap("Получить буфер ПК")
                Hub.requestCurrentClipboard()
            }
            stable()
            check(wireA.toString("UTF-8").split("clip.pc.request").size==2)
            ui {
                check(!button("Жду ответ ПК…").isEnabled)
                val gen=Hub.javaClass.getDeclaredField("gen").apply{isAccessible=true}.getInt(Hub)
                Hub.javaClass.getDeclaredMethod("onMessage",JSONObject::class.java,Int::class.javaPrimitiveType).apply{isAccessible=true}
                    .invoke(Hub,JSONObject().put("t","denied").put("what","clipboard"),gen)
            }
            waitFor { !Hub.requestingClip && "Получить буфер ПК" in labels() }
        }
    }

    private fun testVolume() {
        val key = KeyEvent.KEYCODE_VOLUME_UP
        test("volume repeat stays with the original PC after a switch") {
            ui {
                attach(a)
                Prefs.pcVolumeKeys = true
                check(volume(key))
                check(volume(key,1))
                attach(b)
                check(volume(key,2))
                check(volume(key,up=true))
            }
            stable(160)
            check(wireA.toString("UTF-8").split("volup").size == 3)
            check(!wireB.toString("UTF-8").contains("volup")) { "repeat crossed PC boundary" }
        }
        test("revoked audio access cancels a held press until key up") {
            ui {
                wireB.reset()
                check(volume(key))
                Hub.allow.put("audio",false);act.onHub("config",null)
                Hub.allow.put("audio",true);act.onHub("config",null)
                check(volume(key,2));check(volume(key,up=true))
            }
            stable(160)
            check(wireB.toString("UTF-8").split("volup").size == 2) { "held key resumed" }
        }
        test("disabled volume shortcut passes new presses through and consumes the captured release") {
            ui {
                check(volume(key))
                Prefs.pcVolumeKeys=false
                check(volume(key,up=true))
                check(!volume(key))
                attach(a)
            }
        }
    }
    private val appRows = JSONArray().apply {
        put(JSONObject().put("n","Текстовый редактор «Берёзка»").put("id",1))
        put(JSONObject().put("n","Калькулятор").put("id",2))
        for (i in 3..203) put(JSONObject().put("n","Приложение с длинным русским названием № $i").put("id",i))
    }
    private val procRows = JSONArray().apply {
        put(JSONObject().put("n","app.exe").put("title","Отчёт за неделю").put("pid",4123).put("mem",34900000).put("started","s1"))
        for (i in 1..105) put(JSONObject().put("n","sample$i.exe").put("pid",100+i).put("title","Пример процесса № $i").put("mem",137000000))
    }
    private fun reply(kind: String, data: JSONArray) {
        act.onHub("json",JSONObject().put("t","$kind.list").put(if(kind=="apps") "apps" else "procs",data))
    }
    private fun openTools(section: Int) = ToolsPage(act).also { it.openSection(section);act.openUtility(it) }
    private fun messages(out: ByteArrayOutputStream): List<JSONObject> {
        val input = java.io.DataInputStream(out.toByteArray().inputStream())
        val result = mutableListOf<JSONObject>()
        while (input.available()>0) {
            val n=input.readInt()
            val type=input.readUnsignedByte()
            val payload=ByteArray(n-1)
            input.readFully(payload)
            if (type==Proto.MSG) result.add(JSONObject(String(payload,Charsets.UTF_8)))
        }
        return result
    }
    private fun testLists() {
        lateinit var page: ToolsPage
        lateinit var query: EditText
        ui {
            attach(a)
            page = openTools(1)
        }
        stable()
        ui {
            query = fields().single()
            query.requestFocus()
            query.setText("  березка   реда  ")
            query.setSelection(6)
            act.getSystemService(InputMethodManager::class.java).showSoftInput(query,InputMethodManager.SHOW_IMPLICIT)
        }
        stable(450)
        ui { reply("apps",appRows);act.onHub("config",null) }
        stable(220)
        shot("apps-search")
        test("app result and configuration preserve search field, focus and cursor") {
            ui { check(query === fields().single() && query.hasFocus() && query.selectionStart == 6) }
        }
        test("Russian search matches reordered words and ё with extra spaces") {
            ui { check(labels().any { "Берёзка" in it }) }
        }
        ui {
            val current=fields().single()
            act.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(current.windowToken,0)
            current.setText("")
        }
        stable()
        shot("apps")
        ui { page.openSection(2);reply("proc",procRows) }
        shot("processes")
        test("process filter finds PID, executable and window title") {
            ui { fields().single().setText("  4123 отчЕт APP.exe  ") }
            stable(300)
            ui { check(labels().any { "Отчёт" in it } && labels().none { "Пример процесса" in it }) }
        }
        shot("processes-search")
        test("explicit list failure ends loading immediately") {
            ui {
                page = openTools(1)
                act.onHub("json",JSONObject().put("t","apps.error").put("message","Список недоступен"))
                check(visible().single { it.contentDescription=="Обновить программы" }.isEnabled && labels().any { "Список недоступен" in it })
            }
        }
        shot("apps-error")
        test("retry accepts only its own complete sequence, including more than 150 rows") {
            ui { wireA.reset(); tap("Повторить") }
            stable(150)
            val id = messages(wireA).last { it.optString("t")=="apps.get" }.getString("requestId")
            fun packet(token: String, start: Int, end: Int): JSONObject {
                val rows=JSONArray()
                for (i in start until end) rows.put(appRows.get(i))
                return JSONObject().put("t","apps.list").put("requestId",token).put("offset",start)
                    .put("total",appRows.length()).put("more",end<appRows.length()).put("apps",rows)
            }
            ui {
                act.onHub("json",packet("stale",0,96))
                check(labels().none { "Получено" in it })
                act.onHub("json",packet(id,0,96))
                check(labels().any { "96 из 203" in it } && labels().none { "Берёзка" in it })
                act.onHub("json",packet(id,96,192));act.onHub("json",packet(id,192,203))
                check(labels().any { "Показать ещё · 163" == it })
                tap("Показать ещё · 163")
                check(labels().any { "№ 80" in it })
                fields().single().setText("203")
                check(labels().any { "№ 203" in it })
            }
        }
        test("permission withdrawal clears search and results; refresh rejects a broken sequence") {
            ui {
                Hub.allow.put("commands",false);act.onHub("config",null)
                check(fields().isEmpty() && labels().none { "203" in it })
                wireA.reset()
                Hub.allow.put("commands",true);act.onHub("config",null)
                check(fields().single().length()==0)
            }
            stable(180)
            val id = messages(wireA).last { it.optString("t")=="apps.get" }.getString("requestId")
            ui {
                act.onHub("json",JSONObject().put("t","apps.list").put("apps",appRows)
                    .put("requestId",id).put("offset",3).put("total",206).put("more",false))
                check(labels().any { "не полностью" in it })
                tap("Повторить")
                act.onHub("json",JSONObject().put("t","denied").put("what","commands"))
                check("Повторить" in labels())
            }
        }
        test("empty reply leaves search usable; a previous PC row cannot launch a program") {
            ui {
                tap("Повторить");reply("apps",JSONArray())
                check("На ПК не найдено программ" in labels() && fields().size==1)
                visible().single { it.contentDescription=="Обновить программы" }.performClick()
                reply("apps",appRows)
                val old = button("Калькулятор").parent as View
                fields().single().setText("каль")
                wireB.reset()
                attach(b)
                check(fields().single().length()==0 && labels().none { "Калькулятор" in it })
                old.performClick()
            }
            stable(160)
            check(!wireB.toString("UTF-8").contains("apps.run"))
        }
        test("process confirmation dismissed on PC switch; no stale request can terminate anything") {
            ui {
                page.openSection(2);reply("proc",procRows)
                wireA.reset();wireB.reset()
                tap("Отчёт за неделю")
            }
            shot("process-confirm")
            ui { attach(a) }
            stable()
            check(!wireA.toString("UTF-8").contains("proc.kill")&&!wireB.toString("UTF-8").contains("proc.kill"))
        }
        ui { reply("proc",JSONArray()) }
        shot("processes-empty")
        ui { act.navigateBack();act.navigateBack() }
    }

    private fun testShare() {
        val content = "  Список на выходные 🎧\nНовая строка  "
        val pending = androidx.lifecycle.ViewModelProvider(act)[PendingSharedText::class.java]
        val readyField=Hub.javaClass.getDeclaredField("shareReadyFor").apply { isAccessible=true }
        val ackField=Hub.javaClass.getDeclaredField("supportsShareAck").apply { isAccessible=true }
        val notices=mutableListOf<String>()
        val observer=object: Hub.Observer {
            override fun onHub(ev:String,data:Any?) { if (ev=="toast") notices.add(data.toString()) }
        }
        fun prompt()=android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {
            it!==act.window.decorView && it.visibility==View.VISIBLE && it.hasWindowFocus()
        }
        fun textDialog()=visible(checkNotNull(prompt())).filterIsInstance<TextView>().joinToString(" ") { it.text }
        fun positive()=checkNotNull(prompt()).findViewById<TextView>(android.R.id.button1)
        fun accept(){ ui { check(positive().isEnabled && positive().performClick()) };stable() }
        fun cancel(){ui{checkNotNull(prompt()).findViewById<View>(android.R.id.button2).performClick()};stable()}
        fun openShare(text:CharSequence=content) {
            val intent=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text)
            ui { runner.callActivityOnNewIntent(act,intent) }
            stable(240)
            check(!intent.hasExtra(Intent.EXTRA_TEXT))
        }
        fun configure(grant:Boolean=true,modern:Boolean=true) {
            readyField.set(Hub,Hub.conn)
            ackField.setBoolean(Hub,modern)
            Hub.allow.put("clipboard",grant)
            act.onHub("config",null)
        }
        fun ack(id:Int,ok:Boolean) {
            ui {
                val gen=Hub.javaClass.getDeclaredField("gen").apply{isAccessible=true}.getInt(Hub)
                Hub.javaClass.getDeclaredMethod("onMessage",JSONObject::class.java,Int::class.javaPrimitiveType).apply{isAccessible=true}
                    .invoke(Hub,JSONObject().put("t","clip.ack").put("id",id).put("ok",ok),gen)
            }
            stable(190)
        }
        ui { attach(a);Hub.observe(observer) }
        stable()
        wireA.reset();wireB.reset()
        try {
            test("an external styled share waits for the selected PC's permissions and explicit action") {
                openShare(android.text.SpannableString(content))
                shot("share-waiting")
                ui {
                    check(!positive().isEnabled && textDialog().contains("Жду подключения"))
                    check(textDialog().contains(a.name) && textDialog().contains("выходные"))
                    configure()
                }
                shot("share-confirm")
                ui { check(positive().isEnabled) }
                check(wireA.size()==0 && wireB.size()==0)
            }
            test("revoked clipboard access disables the action without discarding the preview") {
                ui { configure(false) }
                shot("share-denied")
                ui { check(!positive().isEnabled && textDialog().contains("Разрешите"));configure() }
                check(wireA.size()==0)
            }
            test("a detached share dialog never retargets the second PC") {
                lateinit var old:View
                ui { old=positive();attach(b);configure() }
                stable()
                ui { check(prompt()==null);old.performClick();check(pending.queue.isEmpty()) }
                stable()
                check(wireA.size()==0 && wireB.size()==0)
            }
            test("two shares stay separate, cancel drops only the first one") {
                openShare("Первый текст")
                openShare(content)
                ui { check(textDialog().contains("Первый текст") && !textDialog().contains("выходные")) }
                cancel()
                shot("share-second")
                ui { check(textDialog().contains(b.name) && textDialog().contains("выходные")) }
                check(wireB.size()==0)
            }
            test("delivery status waits for a matching receipt and ignores duplicates") {
                notices.clear()
                accept()
                val packet=messages(wireB).single { it.optString("t")=="share.text" }
                check(packet.getString("text")==content && wireA.size()==0)
                val id=packet.getInt("id")
                ack(id+999,true)
                check(notices.isEmpty())
                ack(id,true);ack(id,true)
                check(notices==listOf("Получено на ПК"))
            }
            test("a PC refusing a clipboard write never emits a success notification") {
                wireB.reset();notices.clear()
                openShare("Запрещено")
                accept()
                ack(messages(wireB).single().getInt("id"),false)
                check(notices==listOf("Не удалось записать в буфер ПК"))
            }
            test("older hosts use the compatible binary clipboard receipt") {
                ui { configure(modern=false) }
                wireB.reset();notices.clear()
                openShare()
                accept()
                val bytes=wireB.toByteArray()
                check(bytes.size==9+content.toByteArray().size && bytes[4].toInt()==Proto.CLIPBOARD_REQUEST)
                check(String(bytes.copyOfRange(9,bytes.size),Charsets.UTF_8)==content)
                ack(java.nio.ByteBuffer.wrap(bytes,5,4).int,true)
                check(notices==listOf("Получено на ПК"))
            }
            test("invalid text and a too-large UTF-8 share do not write or silently clip data") {
                wireB.reset()
                for (value in listOf("Нуль\u0000дальше","ж".repeat(65537))) {
                    openShare(value)
                    ui {
                        check(textDialog().contains("файлом"))
                        check(pending.queue.first().text.isEmpty())
                    }
                    cancel()
                }
                check(wireA.size()==0 && wireB.size()==0)
            }
            test("a request that cannot be queued stays available for retry") {
                ui { configure() }
                openShare()
                val state=peerB.javaClass.getDeclaredField("isConnected").apply { isAccessible=true }
                state.setBoolean(peerB,false)
                try {
                    accept()
                    ui { check(prompt()!=null && pending.queue.single().text==content) }
                } finally { state.setBoolean(peerB,true) }
                cancel()
                check(wireA.size()==0 && wireB.size()==0)
            }
            test("late file shares cannot join an earlier chooser, cancel applies to one batch") {
                fun request(id:Int) {
                    val uri=android.net.Uri.parse("content://qa.fixture.invalid/one-$id")
                    val intent=Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM,uri)
                    ui { runner.callActivityOnNewIntent(act,intent) }
                    stable(240)
                }
                request(1);request(2)
                cancel()
                ui { check(textDialog().contains("Куда передать файл?")) }
                cancel()
                ui { check(prompt()==null) }
                check(wireA.size()==0 && wireB.size()==0)
            }
            test("activity recreation preserves separate single, multiple and later file choices") {
                val single=Intent(Intent.ACTION_SEND).setType("image/png")
                    .putExtra(Intent.EXTRA_STREAM,android.net.Uri.parse("content://qa.fixture.invalid/one"))
                val multi=Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/png")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(
                        android.net.Uri.parse("content://qa.fixture.invalid/two"),
                        android.net.Uri.parse("content://qa.fixture.invalid/three")))
                val last=Intent(single)
                val previousTransfers=Hub.transfers().map { it.id }
                ui {
                    runner.callActivityOnNewIntent(act,single)
                    runner.callActivityOnNewIntent(act,multi)
                    runner.callActivityOnNewIntent(act,last)
                }
                stable()
                val monitor=runner.addMonitor(MainActivity::class.java.name,null,false)
                try {
                    val previous=act
                    ui { previous.recreate() }
                    act=checkNotNull(runner.waitForMonitorWithTimeout(monitor,6000) as? MainActivity)
                    check(act!==previous)
                } finally { runner.removeMonitor(monitor) }
                stable(410)
                shot("share-files-restored")
                try {
                    for ((i,title) in listOf("Куда передать файл?", "Куда передать 2\u00a0файла?", "Куда передать файл?").withIndex()) {
                        ui { check(title in textDialog()) { "Incorrect file batch after recreate at #${i+1}" } }
                        if (i==1) shot("share-files-group")
                        cancel()
                    }
                    ui { check(prompt()==null) }
                    check(previousTransfers==Hub.transfers().map { it.id })
                    check((messages(wireA)+messages(wireB)).none { it.optString("t").startsWith("share.") })
                } finally { repeat(3) { if (prompt()!=null) cancel() } }
            }
            test("cold recreation preserves batch boundaries and never restores a truncated selection") {
                val one=android.net.Uri.parse("content://qa.fixture.invalid/one")
                val two=android.net.Uri.parse("content://qa.fixture.invalid/two")
                val source=PendingFileShares()
                check(source.restore(null))
                source.add(listOf(one))
                source.add(listOf(two,one))
                source.add(listOf(one))
                val bundle=Bundle()
                source.save(bundle)
                val fresh=PendingFileShares()
                check(fresh.restore(bundle))
                val first=checkNotNull(fresh.current)
                check(first==listOf(one) && fresh.finish(first))
                check(fresh.current==listOf(two,one) && fresh.finish(checkNotNull(fresh.current)))
                check(fresh.current==listOf(one) && !fresh.finish(first))
                check(fresh.finish(checkNotNull(fresh.current)) && !fresh.hasPending)
                check(fresh.restore(bundle) && !fresh.hasPending)
                bundle.putIntArray("file_share_sizes",intArrayOf(1,1))
                val invalid=PendingFileShares()
                check(!invalid.restore(bundle) && !invalid.hasPending)
                val large=Bundle()
                source.add(List(128) { android.net.Uri.parse("content://qa.fixture.invalid/"+"a".repeat(900)) })
                source.save(large)
                check(!large.containsKey("queued_uris") && source.restore(large) && source.current==listOf(one))
                val cold=PendingFileShares()
                check(!cold.restore(large) && !cold.hasPending)
                val legacy=PendingFileShares()
                check(legacy.restore(Bundle().apply { putStringArrayList("queued_uris",arrayListOf(one.toString())) }))
                check(legacy.current==listOf(one))
            }
            test("shared text stays out of the saved activity bundle") {
                openShare()
                val bundle=Bundle()
                ui { runner.callActivityOnSaveInstanceState(act,bundle) }
                check(!bundle.containsKey("queued_texts") && bundle.getBoolean("pending_shared_text"))
                check(!bundle.toString().contains("выходные"))
                cancel()
            }
        } finally { ui { Hub.unobserve(observer);readyField.set(Hub,null);ackField.setBoolean(Hub,false) } }
    }

    private fun testRemote() {
        lateinit var page: RemotePage
        lateinit var bar: android.widget.SeekBar
        fun current(pc: SavedPc) {
            Hub.status=JSONObject().put("volume", if (pc==a) 37 else 72)
                .put("media",JSONObject().put("title",if(pc==a) "Проверка громкости" else "Другой компьютер"))
            attach(pc)
        }
        fun down(v: View, fraction: Float = .4f): Long {
            val now = android.os.SystemClock.uptimeMillis()
            val e = android.view.MotionEvent.obtain(now,now,0,v.width*fraction,v.height*.5f,0)
            try { check(v.width>0 && v.height>0 && v.dispatchTouchEvent(e)) } finally { e.recycle() }
            return now
        }
        fun finish(v: View, start: Long, fraction: Float=.4f, move: Boolean=false) {
            val e=android.view.MotionEvent.obtain(start,android.os.SystemClock.uptimeMillis(),
                if (move) android.view.MotionEvent.ACTION_MOVE else android.view.MotionEvent.ACTION_UP,
                v.width*fraction,v.height*.5f,0)
            try { v.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        fun calls(w:ByteArrayOutputStream,kind:String) = messages(w).filter { it.optString("t")==kind }
        fun clear() { wireA.reset();wireB.reset() }
        ui {
            current(a)
            page=RemotePage(act)
            act.openUtility(page)
            bar=visible(page.root).filterIsInstance<android.widget.SeekBar>().single()
        }
        shot("remote-media")
        test("volume finger held across two PCs never changes the new output") {
            clear()
            ui {
                val at=down(bar,.12f)
                finish(bar,at,.33f,true)
                current(b)
                finish(bar,at,.85f,true)
                finish(bar,at,.91f)
            }
            stable(160)
            check(calls(wireA,"media").any { it.optString("cmd")=="vol" })
            check(calls(wireB,"media").isEmpty()) { "volume delivered to second PC" }
            ui { check(bar.progress==72) { "incorrect new volume" } }
        }
        test("new volume drag works after an interrupted gesture") {
            clear()
            ui { val at=down(bar,.15f);finish(bar,at,.43f,true);finish(bar,at,.51f) }
            stable(160)
            check(calls(wireB,"media").last().getInt("v") in 48..55 && calls(wireA,"media").isEmpty())
        }
        test("the native volume accessibility action targets the newly selected PC") {
            clear()
            ui {
                val value=Bundle().apply { putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,27f) }
                check(bar.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,value))
            }
            stable(160)
            check(calls(wireB,"media").single().optInt("v")==27 && calls(wireA,"media").isEmpty())
        }
        test("even a pending thumb tap is cancelled by a device change") {
            clear()
            ui {
                val at=down(bar,.24f)
                current(a)
                finish(bar,at,.24f)
            }
            stable(160)
            check(calls(wireA,"media").isEmpty())
            ui { check(bar.progress==37) }
        }
        test("loss of audio permission cannot resume the old drag if regranted") {
            clear()
            ui {
                val at=down(bar,.1f)
                finish(bar,at,.27f,true)
                Hub.allow.put("audio",false);act.onHub("config",null)
                Hub.allow.put("audio",true);act.onHub("config",null)
                finish(bar,at,.91f,true);finish(bar,at,.91f)
            }
            stable(160)
            check(calls(wireA,"media").none { it.optInt("v")>60 })
            ui { check(bar.progress==37) }
        }
        test("media button held while changing computers never controls the second PC") {
            clear()
            ui {
                val next=visible(page.root).single { it.contentDescription=="Следующий трек" }
                val at=down(next); current(b);finish(next,at)
            }
            stable()
            check(calls(wireB,"media").isEmpty())
        }
        test("denied media action sends no command") {
            clear()
            ui {
                Hub.allow.put("audio",false);act.onHub("config",null)
                visible(page.root).single { it.contentDescription=="Следующий трек" }.performClick()
                Hub.allow.put("audio",true);act.onHub("config",null)
            }
            stable(160)
            check(calls(wireB,"media").isEmpty())
        }
        ui { page.openSection(0) }
        stable()
        test("keyboard shortcut held over a switch does not close an app on either PC") {
            clear()
            ui { val key=button("Alt+F4"); val at=down(key);current(a);finish(key,at) }
            stable()
            check(calls(wireA,"key").isEmpty() && calls(wireB,"key").isEmpty())
        }
        test("a posted shortcut click is also discarded on a switch") {
            clear()
            ui { val key=button("Win+D"); val at=down(key);finish(key,at);current(b) }
            stable()
            check(calls(wireA,"key").isEmpty() && calls(wireB,"key").isEmpty())
        }
        test("fresh keyboard shortcut uses the active PC exactly once") {
            clear()
            ui { val key=button("Ctrl+C"); finish(key,down(key)) }
            stable()
            val copy=calls(wireB,"key").single()
            check(calls(wireA,"key").isEmpty() && copy.getString("k")=="c" && copy.getJSONArray("m").getString(0)=="ctrl")
        }
        test("revoked input access blocks keyboard and presentation commands") {
            clear()
            ui {
                Hub.allow.put("keyboard",false);act.onHub("config",null)
                tap("Tab")
                page.openSection(2)
                tap("С текущего")
                Hub.allow.put("keyboard",true);act.onHub("config",null)
                page.openSection(0)
            }
            stable(160)
            check(calls(wireB,"key").isEmpty())
        }
        test("4096 UTF-16 units including the final emoji fit a single text command") {
            clear()
            val exact="ю".repeat(4094)+"🎤"
            ui {
                val field=fields().single()
                field.setText(exact)
                visible(page.root).single { it.contentDescription=="Отправить текст на ПК" }.performClick()
                check(field.text.isEmpty())
            }
            stable()
            check(wireB.toString("UTF-8").contains(exact))
        }
        val longText="Первая строка. " + "текст ".repeat(682) + "🎤"
        fun confirmLong() = android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {
            it!==act.window.decorView && it.visibility==View.VISIBLE && it.hasWindowFocus()
        }
        fun submitLong() {
            ui {
                val field=fields().single()
                field.setText(longText)
                visible(page.root).single { it.contentDescription=="Отправить текст на ПК" }.performClick()
                check(field.text.toString()==longText)
            }
            stable()
        }
        test("an oversized paste asks before touching the PC clipboard and keeps the text on cancel") {
            clear()
            submitLong()
            stable(2200)
            shot("long-text")
            ui {
                val prompt=checkNotNull(confirmLong())
                check(visible(prompt).filterIsInstance<TextView>().any { it.text.contains(b.name) })
                check(prompt.findViewById<TextView>(android.R.id.button1).text.toString()=="В буфер ПК")
                prompt.findViewById<View>(android.R.id.button2).performClick()
                check(fields().single().text.toString()==longText)
            }
            stable()
            check(wireB.size()==0 && wireA.size()==0)
        }
        test("a long paste confirmation expires when switching PC or revoking clipboard") {
            clear()
            submitLong()
            ui { check(confirmLong()!=null);current(a) }
            stable()
            ui { check(confirmLong()==null) }
            submitLong()
            ui { check(confirmLong()!=null);Hub.allow.put("clipboard",false);act.onHub("config",null) }
            stable()
            ui { check(confirmLong()==null);current(b) }
            check(wireA.size()==0 && wireB.size()==0)
        }
        test("confirmed long text uses one clipboard frame for the displayed PC without pressing paste") {
            clear()
            submitLong()
            ui { checkNotNull(confirmLong()).findViewById<View>(android.R.id.button1).performClick() }
            stable()
            val frame=wireB.toByteArray()
            check(wireA.size()==0 && frame.size==9+longText.toByteArray().size && frame[4].toInt()==Proto.CLIPBOARD_REQUEST)
            check(String(frame.copyOfRange(9,frame.size),Charsets.UTF_8)==longText)
            ui {
                val field=fields().single()
                check(field.text.toString()==longText)
                val gen=Hub.javaClass.getDeclaredField("gen").apply{isAccessible=true}.getInt(Hub)
                val ack=JSONObject().put("t","clip.ack").put("id",java.nio.ByteBuffer.wrap(frame,5,4).int).put("ok",true)
                Hub.javaClass.getDeclaredMethod("onMessage",JSONObject::class.java,Int::class.javaPrimitiveType).apply{isAccessible=true}.invoke(Hub,ack,gen)
                field.setText("")
            }
        }
        test("long input with clipboard permission off is retained with a reason and cannot be shared") {
            clear()
            ui { Hub.allow.put("clipboard",false);act.onHub("config",null) }
            submitLong()
            stable(2000)
            shot("long-denied")
            ui {
                val dialog=checkNotNull(confirmLong())
                check(visible(dialog).filterIsInstance<TextView>().any { it.text.contains("доступ к буферу") })
                check(visible(dialog).filterIsInstance<TextView>().none { it.text.toString()=="В буфер ПК" })
                dialog.findViewById<View>(android.R.id.button2).performClick()
                val field=fields().single()
                check(field.text.toString()==longText)
                field.setText("")
                Hub.allow.put("clipboard",true);act.onHub("config",null)
            }
            stable()
            check(wireB.size()==0 && wireA.size()==0)
        }
        test("closed output retains a typed draft") {
            clear()
            ui {
                val field=fields().single()
                field.setText("Проверка связи")
                val state=peerB.javaClass.getDeclaredField("isConnected").apply { isAccessible=true }
                state.setBoolean(peerB,false)
                try {
                    visible(page.root).single { it.contentDescription=="Отправить текст на ПК" }.performClick()
                    check(field.text.toString()=="Проверка связи")
                } finally { state.setBoolean(peerB,true);field.setText("") }
            }
            stable()
            check(!wireB.toString("UTF-8").contains("Проверка связи"))
        }
    }

    private fun testShortcuts() {
        val store = ctx.getSharedPreferences("shortcuts", Context.MODE_PRIVATE)
        val oldItems = store.getString("items",null)
        val oldStars = store.getStringSet("favorites",null)?.toSet()
        store.edit().remove("items").remove("favorites").commit()
        val manager=act.getSystemService(InputMethodManager::class.java)
        fun query() = fields().single { it.hint == "Найти свою команду" }
        fun dialog() = android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {
            it !== act.window.decorView && it.visibility==View.VISIBLE && it.hasWindowFocus()
        }
        fun choose(label:String) {
            val value=visible(checkNotNull(dialog())).filterIsInstance<TextView>().first { it.text.toString().equals(label,true) }
            if (value is android.widget.CheckBox) {
                val checked=value.isChecked
                value.performClick()
                check(value.isChecked!=checked)
                return
            }
            var v:View=value
            while(!v.isClickable || v is android.widget.AdapterView<*>) {
                val parent=v.parent
                if(parent is android.widget.ListView) {
                    val index=parent.getPositionForView(v)
                    check(index>=0 && parent.performItemClick(v,index,parent.getItemIdAtPosition(index)))
                    return
                }
                v=parent as? View ?: error("No button for $label")
            }
            check(v.isEnabled && v.performClick())
        }
        fun setEditor(name:String, key:String) {
            val fields=visible(checkNotNull(dialog())).filterIsInstance<EditText>()
            fields.first().setText(name)
            fields.last().setText(key)
        }
        fun tile(name:String) = visible().first { it.contentDescription?.startsWith("$name, ") == true }
        try {
            lateinit var tools: ToolsPage
            ui { attach(a); tools=openTools(0) }
            shot("shortcuts")
            test("Ctrl+C with no spaces only matches the copy shortcut") {
                ui {
                    query().setText("Ctrl+C")
                    check("Копировать" in labels() && "Вставить" !in labels() && "Поиск" !in labels())
                }
            }
            test("shortcut search accepts different order, case and е instead of ё") {
                ui { query().setText("ВСЕ  выделить");check("Выделить всё" in labels()) }
            }
            ui {
                query().requestFocus()
                query().setText("Копировать")
                query().post { manager.showSoftInput(query(),0) }
            }
            stable(600)
            test("configuration reply keeps the shortcut query, focus and cursor") {
                var old:View?=null
                ui {
                    old=query()
                    query().setSelection(3)
                    act.onHub("config",null)
                }
                stable()
                ui {
                    check(query()===old && query().hasFocus() && query().selectionStart==3)
                    val result=button("Копировать")
                    val r=android.graphics.Rect()
                    check(act.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime()))
                    check(result.getGlobalVisibleRect(r) && r.height()>=result.height-1)
                }
            }
            shot("shortcut-search")
            ui { manager.hideSoftInputFromWindow(query().windowToken,0); query().clearFocus();query().setText("") }
            stable()
            test("a detached shortcut tile cannot send a command to a new recipient") {
                wireB.reset()
                ui { val old=tile("Копировать"); attach(b);old.performClick() }
                stable(170)
                check(messages(wireB).none { it.optString("t")=="key" })
            }
            test("a new tile sends once with the right modifiers") {
                wireB.reset()
                ui { tap("Копировать") }
                stable(180)
                val entry=messages(wireB).single { it.optString("t")=="key" }
                check(entry.getJSONArray("m").getString(0)=="ctrl" && entry.getString("k")=="c")
            }
            stable(2100) // The intentional stale-recipient warning belongs to the previous screen.
            ui { attach(a); tap("Справочник") }
            stable()
            ui {
                val search=fields().single()
                search.requestFocus()
                search.setText("закрыть окно")
                search.post { manager.showSoftInput(search,0) }
            }
            stable(600)
            test("catalog first match is reachable above the open keyboard") {
                ui {
                    val node=button("Закрыть окно")
                    val r=android.graphics.Rect()
                    check(act.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime()))
                    check(node.getGlobalVisibleRect(r) && r.height()>=node.height-1) { "result is obscured" }
                }
            }
            shot("catalog-search")
            ui {
                val search=fields().single()
                manager.hideSoftInputFromWindow(search.windowToken,0)
                search.clearFocus()
            }
            stable()
            test("catalog also accepts Ctrl+C and clearing it restores the results") {
                ui {
                    val search=fields().single()
                    search.setText("ctrl+c")
                    check("Копировать" in labels() && "Вставить" !in labels())
                    visible().single { it.contentDescription=="Очистить поиск" }.performClick()
                    check(search.text.isEmpty() && "Закрыть окно" in labels())
                }
            }
            ui { tap("Закрыть окно") }
            stable()
            test("catalog action cannot cross devices while its dialog is open") {
                wireB.reset()
                ui { attach(b) }
                stable(200)
                ui { if(dialog()!=null) choose("Выполнить") }
                stable()
                check(messages(wireB).none { it.optString("t")=="key" })
            }
            test("return from the catalog restores the same panel and back stack") {
                ui {
                    tap("‹  К моим кнопкам")
                    check(tools.root.isAttachedToWindow)
                }
            }
            ui { tap("+  Своя кнопка") }
            stable()
            ui { setEditor("Отчёт за неделю","f12");choose("CTRL");choose("SHIFT") }
            shot("shortcut-edit")
            ui { choose("Сохранить") }
            stable()
            test("custom shortcut saved with two modifiers and searchable") {
                ui { query().setText("отчет");check("Отчёт за неделю" in labels()) }
            }
            ui { query().setText("");tile("Отчёт за неделю").performLongClick() }
            stable()
            ui { choose("В избранное") }
            stable()
            ui { tap("Избранное") }
            stable()
            test("favorite filter shows newly pinned custom shortcut") { ui { check("Отчёт за неделю" in labels()) } }
            ui { tile("Отчёт за неделю").performLongClick() }
            stable()
            ui { choose("Изменить") }
            stable()
            ui { setEditor("Отчёт за месяц","f11");choose("Сохранить") }
            stable()
            test("editing a favorite preserves its star and removes the old signature") {
                ui { check("Отчёт за месяц" in labels()) }
                val favorites=store.getStringSet("favorites",emptySet()).orEmpty()
                check("ctrl+shift+f11" in favorites && "ctrl+shift+f12" !in favorites)
            }
            ui {
                val favorite=visible().filterIsInstance<TextView>().firstOrNull { it.text.toString()=="Отчёт за месяц" }
                favorite?.requestRectangleOnScreen(android.graphics.Rect(0,0,favorite.width,favorite.height),true)
            }
            shot("shortcut-favorites")
            ui { tap("Все") }
            stable()
            ui { tap("+  Своя кнопка") }
            stable()
            ui { setEditor("Дубликат","F11");choose("CTRL");choose("SHIFT");choose("Сохранить") }
            stable()
            test("duplicate combination is rejected without closing the editor") {
                ui {
                    val dialogFields=visible(checkNotNull(dialog())).filterIsInstance<EditText>()
                    check(dialogFields.any { !it.error.isNullOrBlank() })
                    choose("Отмена")
                }
            }
            stable()
            ui { tile("Отчёт за месяц").performLongClick() }
            stable()
            ui { choose("Удалить") }
            stable()
            test("deleting a favorite removes its stored star") {
                check(store.getStringSet("favorites",emptySet()).orEmpty().none { it=="ctrl+shift+f11" || it=="ctrl+shift+f12" })
            }
        } finally {
            store.edit().putString("items",oldItems).putStringSet("favorites",oldStars).commit()
        }
    }

    // The test transport only collects frames. No real capture, DDC/CI, input or window action.
    private fun testDesktop() {
        val modules=ctx.getSharedPreferences("modules",Context.MODE_PRIVATE)
        val before=modules.all["enabled_desktop"] as? Boolean
        val title="Проверка окна с длинным русским названием — Черновик"
        val id="32-708"
        val denied="Просмотр окон отключён на компьютере"
        lateinit var page:DesktopPage
        fun packets(kind:String,wire:ByteArrayOutputStream=wireA)=messages(wire).filter { it.optString("t")==kind }
        fun prompt()=android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {
            it!==act.window.decorView && it.visibility==View.VISIBLE && it.hasWindowFocus()
        }
        fun dismiss() {
            ui {
                val dialog=prompt()
                if(dialog!=null) {
                    val no=dialog.findViewById<View>(android.R.id.button2)
                    if(no!=null && no.isShown)no.performClick()
                    else dialog.findViewById<View>(android.R.id.button1)?.performClick()
                }
            }
            stable(160)
        }
        fun select(pc:SavedPc,control:Boolean=true) {
            attach(pc)
            Hub.allow.put("screen",true).put("files",true).put("keyboard",control)
            act.onHub("config",null)
        }
        fun deliver(t:String,request:String="",edit:JSONObject.()->Unit={}) {
            val obj=JSONObject().put("t",t).apply { if(request.isNotEmpty())put("requestId",request) }.apply(edit)
            page.onHub("json",obj)
        }
        fun state(tag:String,name:String=title) {
            deliver("desktop.state",tag) {
                put("sensors",JSONArray()
                    .put(JSONObject().put("name","Ядро").put("unit","°C").put("value",48.6).put("device","CPU"))
                    .put(JSONObject().put("name","Нет данных").put("unit","°C").put("value",0).put("device","CPU"))
                    .put(JSONObject().put("name","Нагрузка").put("unit","%").put("value",28).put("device","GPU")))
                put("recording",false)
                put("metrics",JSONObject().put("cpu",24).put("memoryTotal",34359738368L).put("memoryFree",17179869184L))
                put("windows",JSONArray().put(JSONObject().put("id",id).put("title",name)))
            }
        }
        fun brightness(tag:String) {
            deliver("monitor.brightness",tag) {
                put("items",JSONArray().put(JSONObject().put("name","Основной монитор").put("id",1)
                    .put("target","fixture-1").put("value",62)))
            }
        }
        fun open(grant:Boolean=true,answer:Boolean=true) {
            dismiss()
            ui { act.openUtility(DevicePage(act));select(a,grant) }
            stable(180)
            wireA.reset();wireB.reset()
            ui { page=DesktopPage(act);act.openUtility(page) }
            waitFor { packets("desktop.get").isNotEmpty() }
            if(answer)ui { state(packets("desktop.get").last().getString("requestId")) }
            stable()
        }
        fun chooseClose() {
            ui { tap(title) }
            stable()
            ui {
                val list=visible(checkNotNull(prompt())).filterIsInstance<android.widget.ListView>().single()
                val pos=(0 until list.count).single { list.getItemAtPosition(it).toString()=="Закрыть" }
                list.setSelection(pos)
            }
            stable(160)
            ui {
                val v=visible(checkNotNull(prompt())).filterIsInstance<TextView>().single { it.text.toString()=="Закрыть" }
                val list=checkNotNull(v.parent as? android.widget.ListView)
                val pos=list.getPositionForView(v)
                check(list.performItemClick(v,pos,list.getItemIdAtPosition(pos)))
            }
            stable()
        }
        try {
            modules.edit().putBoolean("enabled_desktop",true).commit()
            open()
            shot("desktop")
            test("desktop shows the selected PC, valid sensors and the active window") {
                ui { check(labels().any{it.contains(a.name)} && "Все датчики · 2" in labels() && title in labels() && labels().none{it.contains("Нет данных")}) }
            }
            test("unrelated config does not replace the live page or trigger an extra poll") {
                ui { act.onHub("config",null) }
                stable()
                ui { check(title in labels() && packets("desktop.get").size==1) }
            }
            open()
            ui { val button=button("Яркость мониторов");button.performClick();button.performClick() }
            stable()
            test("brightness taps coalesce while waiting") {
                check(packets("monitor.brightness.get").size==1)
            }
            val tag=packets("monitor.brightness.get").last().getString("requestId")
            ui { brightness("stale") }
            stable(170)
            test("an old monitor reply cannot open a panel") { ui { check(prompt()==null) } }
            ui { brightness(tag) }
            shot("brightness")
            test("cancelling a brightness drag restores the original value without writing the display") {
                ui {
                    val bar=visible(checkNotNull(prompt())).filterIsInstance<android.widget.SeekBar>().single()
                    val at=android.os.SystemClock.uptimeMillis()
                    fun touch(action:Int, position:Float) {
                        val e=android.view.MotionEvent.obtain(at,android.os.SystemClock.uptimeMillis(),action,bar.width*position,bar.height*.5f,0)
                        try { bar.dispatchTouchEvent(e) } finally { e.recycle() }
                    }
                    touch(android.view.MotionEvent.ACTION_DOWN,.5f)
                    touch(android.view.MotionEvent.ACTION_MOVE,.25f)
                    check(bar.progress<40)
                    touch(android.view.MotionEvent.ACTION_CANCEL,.25f)
                    check(bar.progress==62)
                }
                check(packets("monitor.brightness.set").isEmpty())
            }
            test("brightness accessibility action sends one targeted level and shows its value") {
                ui {
                    val bar=visible(checkNotNull(prompt())).filterIsInstance<android.widget.SeekBar>().single()
                    val value=Bundle().apply { putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,35f) }
                    check(bar.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,value))
                }
                stable()
                val packet=packets("monitor.brightness.set").single()
                check(packet.optInt("value")==35 && packet.optInt("id")==1 && packet.optString("target")=="fixture-1")
            }
            test("monitor shows the current percentage, dismisses on keyboard revoke") {
                ui {
                    check(visible(checkNotNull(prompt())).filterIsInstance<TextView>().any{ it.text.toString().contains("35%") })
                    Hub.allow.put("keyboard",false)
                    act.onHub("config",null)
                }
                stable()
                ui { check(prompt()==null && "Яркость мониторов" !in labels()) }
            }
            open()
            ui { tap("Яркость мониторов") }
            stable(200)
            val late=packets("monitor.brightness.get").last().getString("requestId")
            ui { tap("Все датчики · 2") }
            stable()
            ui { brightness(late) }
            shot("sensors")
            test("late brightness cannot cover the sensor dialog") {
                ui { check(visible(checkNotNull(prompt())).filterIsInstance<TextView>().any{ it.text.toString()=="Датчики компьютера" }) }
            }
            ui { deliver("denied") { put("what","processes");put("message",denied) } }
            stable(3350)
            shot("denied")
            test("process denial clears every dialog and pauses polling") {
                ui { check(prompt()==null && denied in labels() && title !in labels()) }
                check(packets("desktop.get").size==1)
            }
            test("manual retry fetches once and ignores the earlier result") {
                ui { val b=button("Повторить");b.performClick();b.performClick() }
                stable()
                val gets=packets("desktop.get")
                check(gets.size==2)
                ui {
                    state(gets.first().getString("requestId"),"Уже закрыто")
                    check("Уже закрыто" !in labels())
                    state(gets.last().getString("requestId"))
                    check(title in labels())
                }
            }
            open()
            ui { tap("Записать экран ПК · до 2 минут") }
            stable()
            ui { deliver("denied") { put("what","screen") } }
            stable()
            test("recording denial clears pending state immediately") {
                check(packets("screen.record.start").size==1)
                ui { check(labels().none { it.contains("Запускаю запись") }) }
            }
            open(answer=false)
            ui { deliver("desktop.error",packets("desktop.get").last().getString("requestId")) {put("message","Ошибка чтения окон")} }
            stable(3350)
            test("failed fetch does not retry in background") {
                check(packets("desktop.get").size==1)
                ui { check("Ошибка чтения окон" in labels()) }
            }
            open()
            test("old close dialog cannot be used after switching PCs") {
                chooseClose()
                shot("confirm")
                ui { select(b) }
                stable()
                ui { check(prompt()==null && title !in labels()) }
                check(packets("desktop.act").isEmpty() && packets("desktop.act",wireB).isEmpty())
            }
            open()
            test("renamed window cannot be closed with an earlier prompt") {
                chooseClose()
                waitFor { packets("desktop.get").size>=2 }
                ui { state(packets("desktop.get").last().getString("requestId"),"Другой документ") }
                stable()
                ui { prompt()?.findViewById<View>(android.R.id.button1)?.performClick() }
                stable()
                check(packets("desktop.act").isEmpty())
            }
            open()
            test("closing a confirmed window sends its exact identity once") {
                chooseClose()
                ui { check(prompt()?.findViewById<View>(android.R.id.button1)?.performClick()==true) }
                stable()
                val call=packets("desktop.act").single()
                check(call.optString("id")==id && call.optString("action")=="close" && call.optString("expectedTitle")==title)
            }
            open()
            ui { tap("Яркость мониторов") }
            stable()
            val oldRequest=packets("monitor.brightness.get").last().getString("requestId")
            ui { deliver("busy",oldRequest) { put("for","monitor.brightness.get");put("message","Драйвер занят") } }
            stable()
            test("busy brightness can retry immediately and ignores previous reply") {
                ui { tap("Яркость мониторов") }
                stable()
                val retry=packets("monitor.brightness.get").last().getString("requestId")
                check(oldRequest!=retry)
                ui { brightness(oldRequest) }
                stable(170)
                ui { check(prompt()==null);brightness(retry) }
                stable()
                ui { check(prompt()!=null) }
            }
            open(answer=false)
            val lost=packets("desktop.get").last().getString("requestId")
            stable(6400)
            test("missing reply leaves a stable retry view, late result ignored") {
                ui {
                    state(lost)
                    check("Повторить" in labels() && title !in labels())
                }
                check(packets("desktop.get").size==1)
            }
            open(grant=false)
            shot("readonly")
            test("read-only view removes brightness and window commands") {
                ui { check("Яркость мониторов" !in labels() && !button(title).isClickable) }
            }
            ui { attach(null) }
            shot("offline")
            test("offline hides stale windows") {
                ui { check(title !in labels() && labels().any { it.contains("Нет связи") }) }
            }
        } finally {
            if(before==null)modules.edit().remove("enabled_desktop").commit()
            else modules.edit().putBoolean("enabled_desktop",before).commit()
        }
    }

    private fun testDirectory() {
        val modules=ctx.getSharedPreferences("modules",Context.MODE_PRIVATE)
        val keys=listOf("enabled_gallery","enabled_communications","enabled_notifications","enabled_youtube","enabled_automation")
        val previous=modules.all.filterKeys { it in keys }
        val fav=DashboardPrefs.favorites(ctx)
        fun query()=fields().single()
        fun search(s:String) { query().setText(s) }
        fun directory() { ui { act.openUtility(FunctionDirectoryPage(act)) };stable() }
        val manager=act.getSystemService(InputMethodManager::class.java)
        try {
            modules.edit().apply { keys.forEach { putBoolean(it,true) } }.commit()
            ui {
                DashboardPrefs.favorites(ctx,listOf("clip.get","shutdown","lock"))
                attach(a)
                val old=visible().first { it.contentDescription?.startsWith("Получить буфер, ")==true }
                attach(b)
                old.performClick()
            }
            stable()
            test("an old home tile cannot read a different computer's clipboard") {
                check(messages(wireB).none { it.optString("t")=="clip.pc.request" })
            }
            wireA.reset();wireB.reset()
            ui {
                attach(a)
                Destinations.open(act,"clip.get")
                Destinations.open(act,"clip.get")
            }
            stable()
            test("repeated home taps use the shared pending clipboard request") {
                check(messages(wireA).count { it.optString("t")=="clip.pc.request" }==1 && Hub.requestingClip)
            }
            ui {
                Hub.javaClass.getDeclaredMethod("finishClipRequest").apply { isAccessible=true }.invoke(Hub)
                tap("Найти функцию")
            }
            stable()
            shot("directory")
            ui {
                search("буфер")
                query().requestFocus()
                query().setSelection(3)
                query().post { manager.showSoftInput(query(),0) }
            }
            stable(600)
            shot("directory-ime")
            test("typed query survives configuration and its result is above the keyboard") {
                ui {
                    val q=query()
                    act.onHub("config",null)
                    check(query()===q && q.hasFocus() && q.selectionStart==3)
                }
                stable()
                ui {
                    check(query().imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI != 0)
                    val target=button("Буфер обмена")
                    val rect=android.graphics.Rect()
                    check(target.getLocalVisibleRect(rect) && rect.height()>=target.height-1)
                    check(act.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime()))
                }
            }
            ui { tap("Буфер обмена") }
            stable(700)
            shot("open-clipboard")
            test("clipboard opens directly, hides the IME and Back returns to the same search") {
                ui {
                    check("Черновик" in labels())
                    check(!act.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime()))
                    act.navigateBack()
                }
                stable()
                ui { check(query().text.toString()=="буфер" && "Буфер обмена" in labels()) }
            }
            shot("back-from-clipboard")
            directory()
            test("draft is directly searchable by Russian name and opens for this PC only") {
                ui { search("ЧЕРНОВИК  текст");tap("Черновик") }
                stable()
                waitFor { fields().singleOrNull()?.hint=="Напишите текст для ПК" }
                ui { check(a.name in labels());act.navigateBack() }
                stable()
                ui { check(query().text.toString()=="ЧЕРНОВИК  текст") }
            }
            directory()
            test("transfer queue can be found with ё and opens the actual queue") {
                ui { search("передач ОчерЁдь");tap("Очередь передач") }
                stable()
                ui { check(labels().any { "Передач пока нет" in it });act.navigateBack() }
                stable()
            }
            directory()
            test("words in any order and hyphenated Wi-Fi find the phone mirror") {
                ui { search("Wi-Fi скраппи");check("Экран телефона на компьютере" in labels()) }
            }
            shot("directory-mirror")
            test("search for turning off after a YouTube video leads to the timer without scheduling") {
                ui {
                    search("после видео ютуб")
                    check("Таймер выключения ПК" in labels())
                    tap("Таймер выключения ПК")
                }
                stable()
                ui { check("Таймер выключения" in labels());act.navigateBack() }
                stable()
                check(messages(wireA).none { it.optString("t")=="power" || it.optString("t")=="power.timer" && it.optString("action")!="get" })
            }
            directory()
            test("advanced sharing and notifications are listed when enabled") {
                ui {
                    search("галерея")
                    check("Галерея телефона" in labels())
                    search("звонки")
                    check("SMS и звонки" in labels())
                    search("уведомления")
                    check("Уведомления телефона" in labels())
                }
            }
            shot("directory-enabled")
            test("disabling a module removes stale results and aliases immediately") {
                ui {
                    search("звонки")
                    modules.edit().apply { keys.forEach { putBoolean(it,false) } }.commit()
                    act.onHub("modules",null)
                    check("SMS и звонки" !in labels() && "Обмен с телефоном" !in labels())
                    search("ютуб")
                    check(labels().any { "Ничего не найдено" in it })
                }
            }
            shot("directory-disabled")
            test("clearing a failed search restores the catalogue and updated module selection") {
                ui {
                    search("несуществующая функция")
                    visible().first { it.contentDescription=="Очистить поиск" }.performClick()
                    check("Буфер обмена" in labels() && "YouTube — поиск и пульт" !in labels())
                }
            }
            test("settings search for edge movement opens the touchpad settings group") {
                ui { search("края курсор");tap("Настройки пульта и экрана") }
                stable()
                ui { check("Настройки тачпада" in labels()) }
            }
            shot("directory-settings")
        } finally {
            modules.edit().apply {
                for (key in keys) if(key in previous)putBoolean(key,previous[key] as Boolean) else remove(key)
            }.commit()
            DashboardPrefs.favorites(ctx,fav)
        }
    }

    // The test transport writes only to two byte arrays. No host socket or power adapter exists.
    private fun testPower() {
        val supported=Hub.javaClass.getDeclaredField("supportsPowerTimer").apply{isAccessible=true}
        fun select(pc:SavedPc,granted:Boolean=true,modern:Boolean=true) {
            attach(pc)
            supported.setBoolean(Hub,modern)
            Hub.allow.put("power",granted)
            act.onHub("config",null)
        }
        fun prompt()=android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {
            it!==act.window.decorView && it.visibility==View.VISIBLE && it.hasWindowFocus()
        }
        fun chooseIfOpen() {
            val window=prompt()?:return
            check(window.findViewById<View>(android.R.id.button1)?.performClick()==true)
        }
        fun power(wire:ByteArrayOutputStream)=messages(wire).filter { it.optString("t")=="power" }
        fun requests()=messages(wireA).filter { it.optString("t")=="power.timer" }
        fun changes()=requests().filter { it.optString("action")!="get" }
        fun answer(id:String="") {
            val m=requests().last()
            val now=System.currentTimeMillis()
            val packet=JSONObject().put("t","power.timer").put("requestId",m.getString("requestId"))
                .put("now",now).put("active",id.isNotBlank()).put("id",id)
                .put("phase",if(id.isEmpty())"idle" else "scheduled")
                .put("events",JSONArray().put(JSONObject().put("event","youtube").put("sourceToken","clipA")
                    .put("label","После текущего видео YouTube").put("detail","Финал матча · обзор").put("ready",true)))
            if(id.isNotBlank())packet.put("deadline",now+1800000L)
            act.onHub("json",packet)
        }
        fun openTimer(id:String="") {
            wireA.reset()
            ui { select(a);act.openUtility(PowerTimerPage(act)) }
            waitFor { requests().isNotEmpty() }
            ui { answer(id) }
            stable()
        }
        ui { select(a);Destinations.open(act,"shutdown") }
        stable()
        shot("shutdown")
        test("home shutdown cannot be confirmed after switching PCs") {
            ui { select(b) }
            stable()
            ui { chooseIfOpen() }
            stable()
            check(power(wireB).isEmpty() && power(wireA).isEmpty())
        }
        wireA.reset()
        ui { select(a);Destinations.open(act,"shutdown") }
        stable()
        test("revoking power access invalidates a quick confirmation") {
            ui { Hub.allow.put("power",false);act.onHub("config",null) }
            stable()
            ui { chooseIfOpen() }
            stable()
            check(power(wireA).isEmpty())
        }
        wireA.reset();wireB.reset()
        ui { select(a);Destinations.open(act,"shutdown") }
        stable()
        test("explicit current confirmation reaches the original memory wire once") {
            ui { chooseIfOpen() }
            stable()
            check(power(wireA).single().optString("action")=="shutdown" && power(wireB).isEmpty())
        }
        wireA.reset()
        ui { openTools(3) }
        stable()
        shot("power-options")
        ui {
            val bottom=button("Отменить выключение")
            bottom.requestRectangleOnScreen(android.graphics.Rect(0,0,bottom.width,bottom.height),true)
        }
        shot("power-presets")
        test("an old cancellation button cannot abort a different PC") {
            ui {
                val cancel=button("Отменить выключение")
                select(b)
                cancel.performClick()
            }
            stable()
            check(power(wireB).isEmpty())
        }
        wireA.reset();wireB.reset()
        ui { select(a,modern=false); openTools(3);tap("30 мин") }
        stable()
        test("a legacy timer shortcut still sends 1800 seconds after confirmation") {
            ui { chooseIfOpen() }
            stable()
            val packet=power(wireA).single()
            check(packet.optString("action")=="shutdown" && packet.getInt("delay")==1800)
        }
        wireA.reset()
        ui { select(a);openTools(3);tap("30 мин") }
        stable()
        test("a modern preset uses the same cancellable timer as the timer page") {
            if(requests().isNotEmpty())ui{ answer() }
            stable()
            ui { chooseIfOpen() }
            stable()
            check(power(wireA).isEmpty())
            val m=changes().single()
            check(m.getInt("minutes")==30 && m.optString("mode")=="minutes")
        }
        openTimer("old")
        shot("timer-active")
        ui { tap("Через 15 мин") }
        stable()
        shot("timer-confirm")
        test("a timer edited on the PC cannot be overwritten by an older dialog") {
            ui { act.onHub("json",JSONObject().put("t","power.timer.changed")) }
            stable()
            ui { answer("new") }
            stable()
            ui { chooseIfOpen() }
            stable()
            check(changes().isEmpty())
        }
        openTimer()
        test("timer state and confirmation are cleared on a PC change") {
            ui { tap("Через 15 мин") }
            stable()
            ui { select(b) }
            stable()
            var closed=false
            ui { closed=prompt()==null;chooseIfOpen() }
            stable()
            check(closed && changes().isEmpty() && messages(wireB).none{it.optString("t")=="power.timer"})
        }
        shot("timer-other-pc")
        openTimer()
        test("event timer is bound to the exact visible source and grace interval") {
            ui { tap("После текущего видео YouTube") }
            stable()
            ui {
                val list=visible(checkNotNull(prompt())).filterIsInstance<android.widget.ListView>().single()
                list.performItemClick(list.getChildAt(1),1,list.getItemIdAtPosition(1))
            }
            stable()
            shot("event-timer-confirm")
            ui { chooseIfOpen() }
            stable()
            val sent=changes().single()
            check(sent.optString("sourceToken")=="clipA" && sent.optString("mode")=="event" && sent.getInt("graceMinutes")==3)
        }
        openTimer("existing")
        test("cancel is correlated with the last acknowledged timer") {
            ui { tap("Отменить таймер") }
            stable()
            check(changes().single().let{it.optString("action")=="cancel" && it.optString("expectedId")=="existing"})
        }
        test("explicit denial disables stale controls immediately") {
            ui {
                act.onHub("json",JSONObject().put("t","denied").put("what","power"))
                check(!button("Через 15 мин").isEnabled && labels().any { "разреш" in it.lowercase() })
            }
        }
        shot("timer-denied")
        test("a late acknowledgement cannot revive a denied timer") {
            ui {
                answer("late")
                check(!button("Через 15 мин").isEnabled && "Отменить таймер" !in labels())
            }
        }
        openTimer()
        test("typing a custom interval replaces the default and IME only advances to confirmation") {
            ui { tap("Свой интервал") }
            stable(600)
            val editInfo=android.view.inputmethod.EditorInfo()
            lateinit var field:EditText
            ui {
                field=visible(checkNotNull(prompt())).filterIsInstance<EditText>().single()
                field.requestFocus()
                act.getSystemService(InputMethodManager::class.java).showSoftInput(field,0)
            }
            stable(590)
            shot("timer-interval-ime")
            try {
                ui {
                    check(field.isFocused && field.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime()))
                    val input=checkNotNull(field.onCreateInputConnection(editInfo))
                    check(input.commitText("15",1))
                    check(field.text.toString()=="15") { "First input kept old minutes" }
                    check(input.performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT))
                }
                stable()
                ui {
                    val text=visible(checkNotNull(prompt())).filterIsInstance<TextView>().map { it.text.toString() }
                    check(text.any { "через 15 мин" in it } && "Установить" in text)
                    check(changes().isEmpty())
                }
            } finally {
                ui { prompt()?.findViewById<View>(android.R.id.button2)?.performClick() }
                stable()
            }
            check(changes().isEmpty())
        }
        openTimer("initial")
        test("custom interval validates bounds before allowing replacement") {
            ui { tap("Свой интервал") }
            stable()
            lateinit var field:EditText
            ui {
                field=visible(checkNotNull(prompt())).filterIsInstance<EditText>().single()
                field.setText("0")
                chooseIfOpen()
                check(field.error!=null)
                field.setText("1441")
                chooseIfOpen()
                check(field.error!=null && changes().isEmpty())
                field.setText("1440")
                chooseIfOpen()
            }
            stable()
            ui {
                check(visible(checkNotNull(prompt())).filterIsInstance<TextView>().any { it.text=="Заменить" })
                chooseIfOpen()
            }
            stable()
            val m=changes().single()
            check(m.getString("expectedId")=="initial" && m.getInt("minutes")==1440)
        }
        openTimer()
        test("clock mode sends the exact chosen PC time only after confirmation") {
            ui { tap("В определённое время ПК") }
            stable()
            ui {
                val picker=visible(checkNotNull(prompt())).filterIsInstance<android.widget.TimePicker>().single()
                picker.hour=7
                picker.minute=9
                chooseIfOpen()
            }
            stable()
            check(changes().isEmpty())
            shot("timer-clock")
            ui { chooseIfOpen() }
            stable()
            check(changes().single().let{it.getString("mode")=="clock" && it.getString("at")=="07:09"})
        }
        openTimer()
        test("an interval picker cannot survive loss and restoration of the same computer") {
            ui { tap("Свой интервал") }
            stable()
            ui { attach(null);select(a) }
            stable()
            ui { check(prompt()==null) }
            check(changes().isEmpty())
        }
        openTimer()
        test("a change during event selection dismisses the pending grace period") {
            ui { tap("После текущего видео YouTube") }
            stable()
            ui {
                check(prompt()!=null)
                act.onHub("json",JSONObject().put("t","power.timer.changed"))
            }
            stable()
            ui { check(prompt()==null) }
            check(changes().isEmpty())
        }
        openTimer()
        test("leaving the page cancels the outstanding confirmation and ignores its old click") {
            ui { tap("Через 60 мин") }
            stable()
            ui {
                val confirm=checkNotNull(prompt()).findViewById<View>(android.R.id.button1)
                act.navigateBack()
                confirm.performClick()
            }
            stable()
            check(changes().isEmpty())
        }
    }

    private fun testProfiles() {
        val store=ctx.getSharedPreferences("modules",Context.MODE_PRIVATE)
        val old=store.all["enabled_profiles"] as? Boolean
        store.edit().putBoolean("enabled_profiles",true).commit()
        val pcData=Hub.javaClass.getDeclaredField("pcProfiles").apply { isAccessible=true }
        Hub.javaClass.getDeclaredField("supportsProfiles").apply { isAccessible=true }.setBoolean(Hub,true)
        fun data(name:String,version:String="one")=JSONObject().put("items",JSONArray().put(
            JSONObject().put("id","night").put("name",name).put("description","Мягкая громкость и рабочая среда")
                .put("volume",25).put("steps",2).put("revision",version).put("automationAllowed",false)
                .put("stepNames",JSONArray().put("Редактор").put("Библиотека"))))
        fun select(pc:SavedPc, name:String="Вечерний",version:String="one",audio:Boolean=true,commands:Boolean=true) {
            pcData.set(Hub,data(name,version))
            attach(pc)
            Hub.allow.put("audio",audio).put("commands",commands)
            act.onHub("config",null)
        }
        fun dialog()=android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull {
            it!==act.window.decorView && it.visibility==View.VISIBLE && it.hasWindowFocus()
        }
        fun positive() {
            val root=checkNotNull(dialog())
            val action=checkNotNull(root.findViewById<View>(android.R.id.button1))
            check(action.isEnabled && action.performClick())
        }
        fun runs(w:ByteArrayOutputStream)=messages(w).filter { it.optString("t")=="profiles.run" }
        fun reset() {
            ui {
                dialog()?.findViewById<View>(android.R.id.button2)?.performClick()
                select(a)
                act.openUtility(ProfilesPage(act))
            }
            stable()
            wireA.reset();wireB.reset()
        }
        try {
            reset()
            shot("profiles")
            test("an open profile confirmation cannot run on another computer") {
                ui { tap("Применить") }
                stable()
                shot("profile-confirm")
                ui { select(b,"Ночной режим в домашнем кабинете","two") }
                stable()
                ui { if(dialog()!=null)positive() }
                stable()
                check(runs(wireB).isEmpty() && runs(wireA).isEmpty())
            }
            shot("profile-switched")
            reset()
            test("a detached profile card cannot open a dialog for the new session") {
                ui {
                    val oldButton=button("Применить")
                    select(b)
                    oldButton.performClick()
                }
                stable()
                ui { check(dialog()==null) }
            }
            reset()
            test("editing a profile on the PC invalidates an open confirmation") {
                ui { tap("Применить") }
                stable()
                ui { pcData.set(Hub,data("Вечерний","two"));act.onHub("config",null) }
                stable()
                ui { check(dialog()==null) }
            }
            reset()
            test("no list query when commands are denied") {
                ui { select(a,commands=false);act.openUtility(ProfilesPage(act)) }
                stable()
                check(messages(wireA).none { it.optString("t")=="profiles.get" })
            }
            ui { select(a,audio=false) }
            stable()
            shot("profile-audio-denied")
            test("a volume profile cannot start without audio access") {
                ui { check(visible().filterIsInstance<TextView>().none { it.text=="Применить" && it.isEnabled }) }
            }
            reset()
            test("a refresh of the same definition does not invalidate consent") {
                ui { tap("Применить") }
                stable()
                ui { act.onHub("config",null) }
                stable()
                ui { check(dialog()!=null) }
            }
            ui { positive() }
            stable()
            val sent=runs(wireA).single()
            test("manual request pins the current revision and never goes to the second wire") {
                check(sent.optString("revision")=="one" && sent.optString("id")=="night" && runs(wireB).isEmpty())
            }
            test("unrelated result never completes an active profile") {
                ui {
                    act.onHub("json",JSONObject().put("t","profiles.result").put("requestId","x").put("ok",true))
                    check(labels().any { it.contains("Выполняется") })
                }
            }
            test("matching request completes once and the result is dismissed on disconnect") {
                val result=JSONObject().put("t","profiles.result").put("requestId",sent.getString("requestId"))
                    .put("ok",true).put("message","Громкость и оформление обновлены")
                ui { act.onHub("json",result) }
                stable()
                ui { check(dialog()!=null);attach(null) }
                stable()
                ui { check(dialog()==null) }
            }
            ui { dialog()?.findViewById<View>(android.R.id.button1)?.performClick() }
            stable()
            shot("profile-offline")
            reset()
            test("denial cancels pending status immediately") {
                ui { tap("Применить") }
                stable()
                ui { positive() }
                stable()
                ui {
                    act.onHub("json",JSONObject().put("t","denied").put("what","commands").put("for","profiles.run"))
                    check(labels().none { it.contains("Выполняется") })
                }
            }
        } finally {
            if(old==null)store.edit().remove("enabled_profiles").commit()
            else store.edit().putBoolean("enabled_profiles",old).commit()
        }
    }

    fun run(options: Bundle) {
        check(ctx.packageName=="com.pocketlink.app.qa1220.controls")
        check(android.os.Build.MODEL.contains("sdk",true) || android.os.Build.FINGERPRINT.contains("generic"))
        val output=options.getString("artifacts","controls")
        require(output.matches(Regex("[a-z0-9-]+")))
        dir=File(ctx.getExternalFilesDir(null),output).apply { mkdirs() }
        Hub.init(ctx)
        check(Prefs.pcs().all { it.fingerprint == a.fingerprint || it.fingerprint == b.fingerprint })
        check(Hub.conn==null && Hub.state==Hub.State.OFF)
        SetupState.finish(ctx)
        Prefs.autoConnect=false
        Prefs.clipAuto=false
        Prefs.themeMode=if(options.getString("theme")=="dark") "dark" else "light"
        ctx.getSharedPreferences("updates",Context.MODE_PRIVATE).edit().putBoolean("prompts",false).commit()
        Prefs.savePc(b)
        Prefs.savePc(a)
        if(options.getString("stage")!="resume") { check(Prefs.saveClipboardDraft(a.fingerprint,"")); check(Prefs.saveClipboardDraft(b.fingerprint,"")) }
        act = runner.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            stable()
            if (options.getString("stage")=="share") testShare()
            else if (options.getString("stage")=="desktop") testDesktop()
            else if (options.getString("stage")=="directory") testDirectory()
            else if (options.getString("stage")=="power") testPower()
            else if (options.getString("stage")=="profiles") testProfiles()
            else if (options.getString("stage")=="shortcuts") testShortcuts()
            else if (options.getString("stage")=="remote") testRemote() else {
                ui { attach(a); openBuffer() }
                shot("clipboard")
                test("editor link in clipboard") { ui { check("Черновик" in labels()) } }
                val resume=options.getString("stage")=="resume"
                testEditor(resume)
                if (!resume) {
                    ui { act.navigateBack() }
                    testVolume()
                    stable(2200) // Allow the previous synthetic denial toast to close.
                    testLists()
                }
            }
        } catch (e: Throwable) {
            runCatching { shot("failure") }
            val line=e.stackTrace.filter { it.fileName=="ControlsQa.kt" }.take(4).joinToString("/") { it.lineNumber.toString() }
            results += "FAIL setup at $line ${e.javaClass.simpleName} ${e.message?.take(95)}"
        } finally {
            ui { Hub.conn=null;Hub.state=Hub.State.OFF;act.finish() }
            peerA.disconnect(); peerB.disconnect()
        }
        runner.finish(if(results.any { it.startsWith("FAIL") }) Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply { putString("stream", results.joinToString("\n",postfix="\n")) })
    }
}
