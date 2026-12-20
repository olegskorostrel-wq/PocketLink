package com.pocketlink.app.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.TextView
import com.pocketlink.app.*
import java.io.File

/** Exercises the actual dashboard with temporary preferences in the QA application only. */
object DashboardQa {
    fun run(runner: Instrumentation) {
        val ctx = runner.targetContext
        check(ctx.packageName.endsWith(".reconnectqa"))
        check(android.os.Build.MODEL.contains("sdk",true) || android.os.Build.FINGERPRINT.contains("generic"))
        Hub.init(ctx)
        check(Prefs.pcs().isEmpty() && Hub.conn == null)
        val auto = Prefs.autoConnect
        val name = Hub.pcName
        val before = ctx.getSharedPreferences("dashboard-v2",Context.MODE_PRIVATE)
        val saved = before.all.toMap()
        val reports = mutableListOf<String>()
        val dir = File(ctx.getExternalFilesDir(null),"dashboard-qa").apply { mkdirs() }
        fun test(title: String, run: () -> Unit) {
            run()
            reports.add("PASS $title")
        }
        fun ui(f: () -> Unit) {
            var failure: Throwable? = null
            runner.runOnMainSync { try { f() } catch (e: Throwable) { failure = e } }
            failure?.let { throw it }
        }
        fun stable(ms: Long = 280) { runner.waitForIdleSync(); Thread.sleep(ms); runner.waitForIdleSync() }
        fun shot(file: String) {
            stable()
            val screen = requireNotNull(runner.uiAutomation.takeScreenshot())
            try { File(dir,"$file.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG,100,it) } }
            finally { screen.recycle() }
        }
        fun tree(v: View): List<View> = if (v.visibility != View.VISIBLE) emptyList() else
            listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { tree(v.getChildAt(it)) } else emptyList()
        fun dialogClick(text: String) {
            stable()
            val root = requireNotNull(runner.uiAutomation.rootInActiveWindow)
            check(root.packageName==ctx.packageName)
            var node = root.findAccessibilityNodeInfosByText(text).firstOrNull {
                it.text?.toString() == text || it.contentDescription?.toString() == text
            } ?: error("No dialog action $text")
            while (!node.isClickable) node = node.parent ?: error("Not clickable $text")
            check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            stable()
        }
        fun drag(from: View, to: View) {
            val a = Rect()
            val b = Rect()
            ui {
                val scroll = generateSequence(from.parent) { it.parent }.filterIsInstance<android.widget.ScrollView>().first()
                scroll.scrollTo(0,from.top)
            }
            stable()
            ui { check(from.getGlobalVisibleRect(a) && to.getGlobalVisibleRect(b)) { "$a to $b" } }
            val down = SystemClock.uptimeMillis()
            fun pointer(action: Int, x:Float, y:Float) {
                val e = MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
                e.source = InputDevice.SOURCE_TOUCHSCREEN
                // Android's own drag surface owns the gesture after the long press.
                try { check(runner.uiAutomation.injectInputEvent(e,true)) } finally { e.recycle() }
            }
            check(runner.uiAutomation.rootInActiveWindow?.packageName == ctx.packageName)
            pointer(MotionEvent.ACTION_DOWN, a.exactCenterX(),a.exactCenterY())
            try {
                stable(ViewConfiguration.getLongPressTimeout()+200L)
                repeat(10) { step ->
                    pointer(MotionEvent.ACTION_MOVE,a.exactCenterX(),a.exactCenterY()+(b.exactCenterY()-a.exactCenterY())*(step+1)/10)
                    Thread.sleep(22)
                }
                pointer(MotionEvent.ACTION_UP,b.exactCenterX(),b.exactCenterY())
            } catch (failure: Throwable) {
                pointer(MotionEvent.ACTION_CANCEL,a.exactCenterX(),a.exactCenterY())
                throw failure
            }
            stable(540)
        }
        Prefs.autoConnect = false
        SetupState.finish(ctx)
        DashboardPrefs.reset(ctx)
        val act = runner.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun views() = tree(act.window.decorView)
        fun has(title: String) = views().filterIsInstance<TextView>().any { it.text.toString().equals(title,ignoreCase=true) }
        fun button(title: String): View {
            val leaf = views().filterIsInstance<TextView>().first { it.text.toString()==title }
            return generateSequence<View>(leaf) { it.parent as? View }.first { it.isClickable }
        }
        fun verifyLabels() = ui {
            for (v in views().filterIsInstance<TextView>().filter{it.text.isNotBlank()}) {
                val layout = v.layout ?: continue
                check(v.height > 0 && v.width > 0) { "Empty box ${v.text}" }
                check((0 until layout.lineCount).none { layout.getEllipsisCount(it) > 0 }) { "Clipped ${v.text}" }
                check(layout.height <= v.height + 2) { "Height ${v.text} ${layout.height} > ${v.height}" }
            }
        }
        try {
            shot("offline")
            test("offline home has device entry and global search") {
                ui { check(has("Подключить устройство") && has("Найти функцию")) }
                verifyLabels()
            }
            test("search opens and returns to Home") {
                ui { button("Найти функцию").performClick() }
                stable()
                ui {
                    check(has("Все функции"))
                    views().filterIsInstance<EditText>().single().setText("экран")
                }
                shot("search")
                ui { check(has("Экран компьютера на телефоне")); act.navigateBack() }
                stable()
                ui { check(has("Найти функцию")) }
            }
            val longName = "Домашний компьютер в комнате с большим монитором"
            ui { Hub.state = Hub.State.ONLINE; Hub.pcName = longName; act.onHub("config",null) }
            shot("long")
            test("long desktop name displayed without ellipsis") {
                ui { check(has(longName)) }
                verifyLabels()
            }
            test("long-press removal immediately updates the actual grid") {
                ui { check(button("Получить буфер").performLongClick()) }
                dialogClick("Убрать из избранного")
                ui { check(!has("Получить буфер") && "clip.get" !in DashboardPrefs.favorites(ctx)) }
                verifyLabels()
            }
            ui {
                Hub.pcName = "Домашний ПК"
                DashboardPrefs.favorites(ctx, listOf("remote","screen","files","shutdown.timer"))
                DashboardPrefs.recent(ctx,"keyboard")
                DashboardPrefs.recent(ctx,"media")
                act.onHub("config",null)
            }
            stable(2300) // Allow the operating system toast from the previous action to finish.
            shot("personal")
            if (ctx.resources.configuration.screenHeightDp >= 350) {
                test("search fits above navigation on the personal dashboard") {
                    ui {
                        val search = button("Найти функцию")
                        val visible = android.graphics.Rect()
                        check(search.getGlobalVisibleRect(visible) && visible.height() >= search.height - 1) {
                            "search clipped: ${visible.height()} of ${search.height}"
                        }
                    }
                }
            }
            test("recent items and matching row heights") {
                ui {
                    check(has("Недавно открывали") && has("Клавиатура"))
                    val files = button("Файлы ПК")
                    val timer = button("Таймер выключения")
                    if (files.parent === timer.parent) check(files.height == timer.height)
                }
                verifyLabels()
            }
            ui { views().first { it.contentDescription == "Настроить главную" }.performClick() }
            shot("editor")
            test("editor shows the count and actions") {
                ui { check(has("4 из 12") && has("Добавить действие")) }
                verifyLabels()
            }
            test("reorder via dialog from first to second and back") {
                ui { button("Тачпад").performClick() }
                dialogClick("Ниже")
                check(DashboardPrefs.favorites(ctx).take(2)==listOf("screen","remote"))
                ui { button("Тачпад").performClick() }
                dialogClick("Выше")
                check(DashboardPrefs.favorites(ctx).first()=="remote")
            }
            if (ctx.resources.configuration.screenHeightDp >= 530) {
                test("real drag and drop down one row") {
                    lateinit var from: View; lateinit var to: View
                    ui { from = button("Тачпад");to = button("Экран ПК") }
                    drag(from, to)
                    check(DashboardPrefs.favorites(ctx).take(2)==listOf("screen","remote")) {
                        "Drag result ${DashboardPrefs.favorites(ctx)}"
                    }
                }
            }
            test("last slot accepts drop, unknown destination leaves preferences intact") {
                check(DashboardPrefs.moveFavorite(ctx,"remote","shutdown.timer"))
                check(DashboardPrefs.favorites(ctx).last()=="remote")
                check(!DashboardPrefs.moveFavorite(ctx,"remote","missing"))
            }
            ui { button("Порядок разделов").performClick() }
            shot("order")
            test("navigation order changes without restarting or leaving the editor") {
                dialogClick("Главная, ниже")
                dialogClick("Готово")
                check(DashboardPrefs.nav(ctx).take(2)==listOf(1,0))
                ui { check(has("Моя главная")) }
            }
            test("compact row, label and switch use the same setting without a double toggle") {
                ui {
                    val toggle = views().filterIsInstance<android.widget.CompoundButton>().single()
                    check(!toggle.isChecked && button("Компактные карточки").performClick())
                    check(toggle.isChecked && DashboardPrefs.compact(ctx))
                    check(button("Без описаний под названиями").performClick())
                    check(!toggle.isChecked && !DashboardPrefs.compact(ctx))
                    toggle.performClick()
                    check(toggle.isChecked && DashboardPrefs.compact(ctx))
                }
            }
            test("compact layout returns from settings with the configured order") {
                ui {
                    act.navigateBack()
                }
                shot("compact")
                check(DashboardPrefs.compact(ctx))
                ui { check(has("Тачпад") && !has("Мышь и перетаскивание")) }
                verifyLabels()
            }
            test("empty favorites allow adding and preserve recent actions") {
                ui { DashboardPrefs.favorites(ctx,emptyList());act.onHub("config",null) }
                shot("empty")
                ui { check(has("Добавить") && has("Недавно открывали")) }
            }
            test("full favorites do not silently discard another action") {
                val ids = Destinations.available(act).map{it.id}
                val first = ids.take(DashboardPrefs.MAX_FAVORITES)
                ui {
                    DashboardPrefs.favorites(ctx,first)
                    check(!DashboardPrefs.setFavorite(ctx, ids[12], true))
                    check(DashboardPrefs.favorites(ctx)==first)
                    act.openUtility(DashboardEditorPage(act))
                }
                stable()
                ui {
                    check(!has("Добавить действие") && has("12 из 12"))
                    act.navigateBack()
                    DashboardPrefs.compact(ctx, false)
                    views().first { it.contentDescription=="Управление" }.performClick()
                }
            }
            stable(2100)
            shot("control")
            test("control tiles reflect favorites and wrap long labels") {
                ui { check(button("Тачпад").contentDescription.toString().contains("в избранном")) }
                verifyLabels()
            }
            ui { views().first { it.contentDescription=="Модули" }.performClick() }
            shot("modules")
            test("module manager still reachable") { ui { check(has("Менеджер модулей")) };verifyLabels() }
        } catch (e:Throwable) {
            reports+="FAIL ${e.javaClass.simpleName} ${e.message} ${e.stackTrace.firstOrNull{it.fileName=="DashboardQa.kt"}}"
            shot("failure")
        } finally {
            ui { Hub.state=Hub.State.OFF;Hub.pcName=name;act.finish() }
            before.edit().clear().apply {
                saved.forEach { (k,v) -> when (v) {
                    is String -> putString(k,v)
                    is Boolean -> putBoolean(k,v)
                } }
            }.commit()
            Prefs.autoConnect=auto
        }
        runner.finish(if(reports.any{it.startsWith("FAIL")})Activity.RESULT_CANCELED else Activity.RESULT_OK,
            Bundle().apply{putString("stream",reports.joinToString("\n",postfix="\n"))})
    }
}
