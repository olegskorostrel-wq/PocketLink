package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import com.pocketlink.app.*
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream

/** Exercises the actual RemotePage with synthetic state; no server or desktop commands. */
object RemotePanelQa {
    fun run(runner: Instrumentation) {
        val ctx = runner.targetContext
        check(ctx.packageName.endsWith(".reconnectqa"))
        check(android.os.Build.MODEL.contains("sdk",true) || android.os.Build.FINGERPRINT.contains("generic"))
        Hub.init(ctx)
        check(Prefs.pcs().isEmpty())
        SetupState.finish(ctx)
        Prefs.autoConnect = false
        val out = File(ctx.getExternalFilesDir(null),"remote-panel").apply { mkdirs() }
        val lines = mutableListOf<String>()
        fun test(name: String, action: () -> Unit) {
            lines += runCatching { action(); "PASS $name" }.getOrElse { "FAIL $name ${it.message} ${it.stackTrace.firstOrNull{entry -> entry.fileName == "RemotePanelQa.kt"}}" }
        }
        fun ui(action: () -> Unit) {
            var issue: Throwable? = null
            runner.runOnMainSync { try { action() } catch (e: Throwable) { issue = e } }
            issue?.let { throw it }
        }
        fun views(v: View): List<View> = if(v.visibility != View.VISIBLE) emptyList() else
            listOf(v) + if(v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
        fun stable(ms: Long = 320) { runner.waitForIdleSync(); Thread.sleep(ms); runner.waitForIdleSync() }
        fun shot(name: String) {
            stable()
            val b = requireNotNull(runner.uiAutomation.takeScreenshot())
            try { File(out,"$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) } }
            finally { b.recycle() }
        }
        fun reveal(v: View) {
            ui { v.requestRectangleOnScreen(Rect(0,0,v.width,v.height),true) }
            stable(100)
            ui {
                val r = Rect()
                check(v.width > 0 && v.height > 0 && v.getGlobalVisibleRect(r) &&
                    r.width() + 2 >= v.width && r.height() + 2 >= v.height) { "visible $r of ${v.width}x${v.height}" }
            }
        }
        fun open(): MainActivity = runner.startActivitySync(Intent(ctx,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var activity = open()
        check(Hub.conn == null && Hub.state == Hub.State.OFF)
        val previous = Hub.status
        val oldAllow = Hub.allow
        val oldName = Hub.pcName
        val wire=ByteArrayOutputStream()
        val pc=PcConnection(object:PcConnection.Listener{
            override fun onConnected(host:String){}
            override fun onDisconnected(reason:String){}
            override fun onAuthFailed(reason:Int){}
            override fun onClipboard(text:String){}
            override fun onJson(msg:JSONObject){}
            override fun onScreen(jpeg:ByteArray){}
            override fun onTransfer(t:Transfer){}
            override fun openIncomingFile(name:String,size:Long):IncomingTarget?=null
        })
        val fingerprint = Hub.javaClass.getDeclaredField("activeFingerprint").apply { isAccessible = true }
        val originalId = fingerprint.get(Hub)
        val firstPc = "a".repeat(64)
        val secondPc = "b".repeat(64)
        try {
            lateinit var page: RemotePage
            ui {
                Hub.state = Hub.State.ONLINE
                Hub.pcName = "Домашний ПК"
                Hub.allow = JSONObject().put("audio", true)
                activity.onHub("config",null)
                Hub.status = JSONObject().put("volume", 42).put("media",JSONObject()
                    .put("title","Поездка по набережной").put("artist","Пример").put("playing",true))
                page = RemotePage(activity)
                activity.openUtility(page)
            }
            shot("media")
            test("volume and pause are accessible with consistent volume width") {
                val bar = views(page.root).filterIsInstance<SeekBar>().single()
                reveal(bar)
                ui {
                    check(bar.progress == 42 && !bar.contentDescription.isNullOrBlank())
                    val t = views(page.root).filterIsInstance<TextView>().single { it.text.contains("42") }
                    check(t.width >= t.paint.measureText(activity.getString(R.string.volume_percent, 100)))
                    check(views(page.root).filterIsInstance<ImageView>().any { it.contentDescription == "Пауза" })
                }
            }
            val padBefore = views(page.root).filterIsInstance<TouchpadView>().single().height
            test("permissions disable the volume control while the PC is still online") {
                ui {
                    Hub.allow = JSONObject()
                    page.onHub("config",null)
                    check(views(page.root).filterIsInstance<SeekBar>().none { it.isEnabled })
                }
            }
            test("no stale media remains when the PC disappears") {
                ui {
                    Hub.state = Hub.State.OFF
                    activity.onHub("state",null)
                    Hub.status = null
                    check(views(page.root).filterIsInstance<TextView>().none { it.text.contains("Поездка") })
                    check(views(page.root).filterIsInstance<SeekBar>().none { it.isEnabled })
                }
            }
            ui { page.openSection(2) }
            shot("slides")
            test("last presentation command can be fully scrolled into view") {
                reveal(views(page.root).filterIsInstance<TextView>().single { it.text.toString() == "Выход" })
            }
            ui { page.openSection(0) }
            shot("keyboard")
            test("switching sections keeps touchpad height and resets scroll") {
                ui {
                    check(views(page.root).filterIsInstance<TouchpadView>().single().height == padBefore)
                    check(views(page.root).filterIsInstance<android.widget.ScrollView>().single().scrollY == 0)
                }
            }
            val field = views(page.root).filterIsInstance<EditText>().single()
            test("each keyboard row can be reached without sending a key") {
                ui {
                    val first = views(page.root).filterIsInstance<TextView>().single { it.text.toString()=="Esc" }
                    val grid = first.parent as ViewGroup
                    val boxes = (0 until grid.childCount).map { i ->
                        Rect().also { grid.getChildAt(i).getHitRect(it) }
                    }
                    check(boxes.size==25 && boxes.last().bottom==grid.height)
                    boxes.forEachIndexed { index, box ->
                        check(box.width()>0 && box.height()>0 && box.left>=0 && box.right<=grid.width)
                        check(boxes.take(index).none { Rect.intersects(it,box) })
                    }
                }
                for (key in listOf("Esc","Win","PgDn","F11")) {
                    reveal(views(page.root).filterIsInstance<TextView>().single { it.text.toString() == key })
                }
                reveal(field)
            }
            ui {
                field.requestFocus()
                field.setText("Черновик проверки")
                field.setSelection(field.length())
                field.context.getSystemService(InputMethodManager::class.java).showSoftInput(field,0)
            }
            // The first keyboard process on a cold emulator can take several seconds to start.
            val imeUntil = android.os.SystemClock.elapsedRealtime() + 6000L
            var shown = false
            while (!shown && android.os.SystemClock.elapsedRealtime() < imeUntil) {
                stable(100)
                ui { shown = field.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
            }
            stable(250)
            shot("ime")
            test("IME is visible and the draft field stays on screen") {
                ui {
                    check(field.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true)
                    val r = Rect()
                    check(field.getGlobalVisibleRect(r) && r.height() >= field.height - 2)
                    val send = views(page.root).single { it.contentDescription == "Отправить текст на ПК" }
                    check(send.getGlobalVisibleRect(r) && r.height() >= send.height - 2)
                }
            }
            val monitor = runner.addMonitor(MainActivity::class.java.name,null,false)
            try {
                ui { activity.recreate() }
                activity = requireNotNull(monitor.waitForActivityWithTimeout(6500) as? MainActivity)
                stable(680)
                shot("restored")
                test("recreation restores keyboard mode without private draft text") {
                    ui {
                        val input = views(activity.window.decorView).filterIsInstance<EditText>().single()
                        check(input.text.isEmpty() && input.hint.toString().contains("на ПК"))
                    }
                }
            } finally { runner.removeMonitor(monitor) }
            test("rotating the emulator both ways rebuilds the two layouts and preserves the keyboard section") {
                val automation = runner.uiAutomation
                val initial = activity.resources.configuration.orientation
                val portrait = android.content.res.Configuration.ORIENTATION_PORTRAIT
                fun turn(toPortrait: Boolean, shotName: String) {
                    val observer = runner.addMonitor(MainActivity::class.java.name,null,false)
                    try {
                        check(automation.setRotation(if (toPortrait) android.view.Surface.ROTATION_0 else android.view.Surface.ROTATION_90))
                        activity = requireNotNull(observer.waitForActivityWithTimeout(6500) as? MainActivity) { "no rotation callback" }
                        stable(450)
                        shot(shotName)
                        ui {
                            val children = views(activity.window.decorView)
                            val pad = children.filterIsInstance<TouchpadView>().single()
                            val input = children.filterIsInstance<EditText>().single()
                            check(input.text.isEmpty() && pad.height > 0)
                            check((activity.resources.configuration.orientation == portrait) == toPortrait)
                            val pos = IntArray(2)
                            pad.getLocationOnScreen(pos)
                            val posKey = IntArray(2)
                            input.getLocationOnScreen(posKey)
                            check(if(toPortrait) pos[1]+pad.height<=posKey[1] else pos[0]+pad.width<=posKey[0])
                        }
                    } finally { runner.removeMonitor(observer) }
                }
                // Unfreezing here can produce a third recreation in the middle of the next check.
                turn(initial!=portrait, "rotated")
                turn(initial==portrait, "returned")
            }
            test("offline and denied sends keep draft without desktop traffic") {
                ui {
                    val children = views(activity.window.decorView)
                    val input = children.filterIsInstance<EditText>().single()
                    val send = children.single { it.contentDescription == "Отправить текст на ПК" }
                    input.setText("Проверка")
                    send.performClick()
                    check(input.text.toString()=="Проверка")
                    input.setText("")
                    pc.javaClass.getDeclaredField("out").apply { isAccessible=true }.set(pc,wire)
                pc.javaClass.getDeclaredField("isConnected").apply { isAccessible=true }.setBoolean(pc,true)
                    fingerprint.set(Hub,firstPc)
                    Hub.conn = pc
                    Hub.state = Hub.State.ONLINE
                    Hub.allow = JSONObject().put("keyboard", false)
                    input.setText("Тест второй")
                    send.performClick()
                    check(input.text.toString()=="Тест второй")
                }
                stable(100)
                check(wire.size()==0)
            }
            test("new desktop requires confirmation and only receives confirmed text once") {
                stable(6000) // Allow the two previous Android messages to leave the screen.
                val children = views(activity.window.decorView)
                val input = children.filterIsInstance<EditText>().single()
                val send = children.single { it.contentDescription == "Отправить текст на ПК" }
                ui {
                    fingerprint.set(Hub,secondPc)
                    Hub.pcName = "Рабочий ПК"
                    activity.onHub("config",null)
                    Hub.allow = JSONObject().put("keyboard",true)
                    send.performClick()
                    check(input.text.toString()=="Тест второй")
                }
                fun dialog(): android.app.AlertDialog {
                    val current = activity.javaClass.getDeclaredField("utility").apply { isAccessible=true }.get(activity) as RemotePage
                    return current.javaClass.getDeclaredField("recipientDialog").apply { isAccessible=true }.get(current) as android.app.AlertDialog
                }
                shot("recipient")
                check(wire.size()==0)
                ui {
                    check(dialog().isShowing)
                    fingerprint.set(Hub,firstPc)
                    dialog().getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
                }
                stable()
                check(wire.size()==0)
                ui {
                    check(input.text.toString()=="Тест второй")
                    fingerprint.set(Hub,secondPc)
                    send.performClick()
                }
                stable()
                ui { dialog().getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick() }
                stable()
                ui { check(input.text.isEmpty()) }
                stable(180)
                check(wire.toString("UTF-8").split("Тест второй").size==2)
            }
            ui { Hub.conn=null; Hub.state=Hub.State.OFF; activity.onHub("state",null); activity.navigateBack() }
            stable(1850)
            shot("back")
            stable()
            test("Back leads to a visible home screen after recreation") {
                ui { check(views(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString()=="Найти функцию" }) }
            }
        } catch(e: Throwable) {
            lines += "FAIL setup ${e.javaClass.simpleName} ${e.message} ${e.stackTrace.firstOrNull()}"
        } finally {
            ui {
                Hub.conn = null
                Hub.state = Hub.State.OFF
                Hub.status = previous
                Hub.allow = oldAllow
                Hub.pcName = oldName
                fingerprint.set(Hub,originalId)
                activity.finish()
            }
            pc.disconnect()
            runner.waitForIdleSync()
            runner.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
        runner.finish(if(lines.any { it.startsWith("FAIL") }) Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply { putString("stream",lines.joinToString("\n",postfix="\n")) })
    }
}
