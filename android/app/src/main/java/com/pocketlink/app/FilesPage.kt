package com.pocketlink.app

import android.app.AlertDialog
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/** Вкладка «Файлы»: проводник по ПК, передачи, буфер обмена. */
class FilesPage(act: MainActivity) : Page(act) {
    private val seg = Segmented(act, listOf("Файлы ПК", "Передачи", "Буфер")) { setMode(it) }
    private val body = android.widget.FrameLayout(act)
    private val browser = vbox(act)
    private val filter: android.widget.EditText = input(act,"Поиск в этой папке").apply {
        setSingleLine()
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        visibility = View.GONE
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?, start:Int, count:Int, after:Int) {}
            override fun onTextChanged(s:CharSequence?, start:Int, before:Int, count:Int) {}
            override fun afterTextChanged(s:android.text.Editable?) {
                pageStart = 0
                browser.removeCallbacks(applyFilter)
                browser.postDelayed(applyFilter,160)
            }
        })
    }
    private val applyFilter: Runnable = Runnable {
        if (mode == 0 && filter.isShown) renderBrowser()
    }
    private val heading = pageHeading(act, "Файлы")
    private val nearby = actionRow(act, "Передать на другой телефон", "Рядом · без интернета") { Modules.open(act,"nearby") }
    private fun compactSearch(active: Boolean) {
        val config = act.resources.configuration
        val shortPage = config.screenHeightDp < 480 || (mode == 1 && config.screenHeightDp < 620)
        heading.visibility = if (active || shortPage) View.GONE else View.VISIBLE
        // Keep the nearby action on the file browser. A transfer error and its
        // recovery action should fit together even with larger text.
        nearby.visibility = if (active || mode != 0) View.GONE else View.VISIBLE
    }
    private val transfers = vbox(act)
    private val clip = vbox(act)
    private var path = ""
    private var parent: String? = null
    private var items: List<JSONObject> = emptyList()
    private var roots: List<JSONObject> = emptyList()
    private var error = ""
    private var loaded = false
    private var shown = false
    private var listConnection: PcConnection? = null
    private var requestedPath: String? = null
    private var listRequest = ""
    private var limited = false
    private var pageStart = 0
    private val pageSize = 80
    private var confirm: AlertDialog? = null
    private val listTimeout = Runnable {
        if (shown && requestedPath != null) showListFailure("ПК не ответил. Проверьте соединение и повторите.")
    }
    private var lastClip = ""
    private var clipSource:PcConnection? = null
    private var mode = 0
    fun openTransfers() { setMode(1) }
    fun openClipboard() { setMode(2) }
    internal val showingClipboard get() = mode == 2
    internal val showingTransfers get() = mode == 1

    override val root: View = vbox(act).also { r ->
        r.addView(heading, lp(l = 12, r = 12, ctx = act))
        r.addView(nearby, lp(l = 12, r = 12, b = 8, ctx = act))
        r.addView(seg.view, lp(l = 12, r = 12, b = 8, ctx = act))
        r.addView(filter,lp(l=12,r=12,b=6,ctx=act))
        for (v in listOf(browser, transfers, clip)) {
            val sv = ScrollView(act).apply { isFillViewport = true; addView(v) }
            body.addView(sv)
        }
        r.addView(body, lp(h = 0, weight = 1f, l = 10, r = 10, ctx = act))
        setMode(0)
    }

    private fun setMode(i: Int) {
        if (mode == 1 && i != 1) stopRateUpdates()
        mode = i
        if (i != 0) {
            clearRequest()
            if (filter.hasFocus()) {
                act.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    .hideSoftInputFromWindow(filter.windowToken, 0)
            }
            filter.clearFocus()
            filter.visibility = View.GONE
            compactSearch(false)
        }
        else compactSearch(filter.text.isNotEmpty())
        seg.select(i)
        for (c in 0 until body.childCount) body.getChildAt(c).visibility = if (c == i) View.VISIBLE else View.GONE
        when (i) {
            0 -> {
                if (shown && listConnection !== Hub.conn) clearFolder()
                if (shown && !loaded && requestedPath == null && Hub.state == Hub.State.ONLINE && Hub.can("files")) list("")
                else renderBrowser()
            }
            1 -> renderTransfers()
            2 -> renderClip()
        }
    }

    private fun clearRequest() {
        Hub.main.removeCallbacks(listTimeout)
        listRequest = ""
        requestedPath = null
    }

    private fun clearFolder() {
        clearRequest()
        confirm?.dismiss()
        confirm = null
        listConnection = null
        loaded = false
        path = ""
        parent = null
        error = ""
        items = emptyList()
        roots = emptyList()
        limited = false
        pageStart = 0
        filter.clearFocus()
        if (filter.text.isNotEmpty()) filter.setText("")
        browser.removeCallbacks(applyFilter)
        browser.removeAllViews()
        compactSearch(false)
    }

    private fun showListFailure(message: String) {
        clearRequest()
        error = message
        renderBrowser()
    }

    private fun list(p: String) {
        if (!shown || Hub.state != Hub.State.ONLINE || !Hub.can("files")) return
        val session = Hub.conn ?: return
        if (p.isNotEmpty() && listConnection !== session) return
        clearRequest()
        listConnection = session
        requestedPath = p
        listRequest = java.util.UUID.randomUUID().toString()
        error = ""
        Hub.main.postDelayed(listTimeout, 12000)
        session.sendJson(JSONObject().put("t","fs.list").put("path",p).put("requestId",listRequest))
        renderBrowser()
    }

    fun goUp(): Boolean {
        if (mode != 0 || !shown) return false
        if (filter.text.isNotEmpty()) {
            filter.setText("")
            filter.clearFocus()
        } else if (requestedPath != null && loaded) {
            clearRequest()
            renderBrowser()
        } else if (path.isNotEmpty()) list(parent ?: "")
        else return false
        return true
    }

    // ---------- проводник ----------

    private fun renderBrowser() {
        browser.removeCallbacks(applyFilter)
        browser.removeAllViews()
        val searchable = loaded && path.isNotEmpty() && Hub.state == Hub.State.ONLINE && Hub.can("files")
        filter.visibility = if (searchable) View.VISIBLE else View.GONE
        (browser.parent as? ScrollView)?.scrollTo(0,0)
        if (Hub.state != Hub.State.ONLINE) { browser.addView(emptyState(act, "Файлы твоего компьютера", "Подключи ПК, чтобы открыть папки и передавать файлы.", "Подключить") { act.showSettings() }); return }
        if (!Hub.can("files")) { browser.addView(muted(act, "На ПК запрещён доступ к файлам (Настройки → Разрешения)").apply { setPadding(0, act.dp(24), 0, 0) }); return }

        val query = if (searchable) filter.text.toString().trim() else ""
        compactSearch(query.isNotEmpty())
        val bar = hbox(act)
        bar.addView(iconBtn(act, R.drawable.ic_upload, 44, Color.WHITE, T.accent) { act.pickFiles() }, lp(-2, -2, r = 8, ctx = act))
        bar.addView(tv(act, if (path.isEmpty()) "Этот компьютер" else path, 13f, T.muted).apply {
            setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.START
        }, lp(0, weight = 1f))
        bar.addView(iconBtn(act, R.drawable.ic_refresh, 40) { list(path) })
        if (query.isEmpty()) browser.addView(bar, lp(t = 6, b = 6, ctx = act))
        if (requestedPath != null) browser.addView(muted(act,"Открываю папку…"))
        if (error.isNotEmpty()) browser.addView(tv(act, error, 13f, T.danger))
        if (limited) browser.addView(muted(act,"Показаны первые 2000 элементов. Поиск работает по этому списку."))

        if (path.isNotEmpty() && query.isEmpty()) {
            browser.addView(row(R.drawable.ic_folder, ".. (вверх)", "") { list(parent ?: "") })
        } else if (path.isEmpty()) {
            for (r in roots) browser.addView(row(R.drawable.ic_folder, r.optString("n"), "быстрый доступ") { list(r.optString("p")) })
        }
        val results = if (query.isEmpty()) items else items.filter { it.optString("n").contains(query,ignoreCase=true) }
        if (query.isNotEmpty() && results.isEmpty()) browser.addView(muted(act,"В этой папке совпадений нет"))
        if (pageStart >= results.size) pageStart = 0
        val end = minOf(results.size,pageStart + pageSize)
        if (results.size > pageSize) {
            val pages = hbox(act)
            pages.addView(btn(act,"Назад") { pageStart -= pageSize; renderBrowser() }.apply {
                isEnabled = pageStart > 0
                alpha = if (isEnabled) 1f else .45f
            }, lp(0,weight=1f))
            pages.addView(tv(act,"${pageStart+1}–$end из ${results.size}",12f,T.muted).apply { gravity=Gravity.CENTER }, lp(0,weight=1.5f))
            pages.addView(btn(act,"Далее") { pageStart += pageSize; renderBrowser() }.apply {
                isEnabled = end < results.size
                alpha = if (isEnabled) 1f else .45f
            }, lp(0,weight=1f))
            browser.addView(pages,lp(t=8,b=8,ctx=act))
        }
        for (e in results.subList(pageStart, end)) {
            val dir = e.optBoolean("d")
            val p = e.optString("p")
            val name = e.optString("n")
            browser.addView(
                row(if (dir) R.drawable.ic_folder else R.drawable.ic_document, name, if (dir) "" else fmtSize(e.optLong("s")),
                    onLong = if (dir) null else ({ confirmDownload(name,p,e.optLong("s")) })) {
                    if (dir) list(p) else confirmDownload(name, p, e.optLong("s"))
                }
            )
        }
    }

    private fun row(icon: Int, title: String, sub: String, onLong: (() -> Unit)? = null, onClick: () -> Unit): View {
        val r = hbox(act, 10).apply { background = ripple(roundBg(T.panel, 12, act)); isClickable = true }
        r.addView(ImageView(act).apply {
            setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(T.muted)
        }, lp(act.dp(24), act.dp(24), r = 12, ctx = act))
        val col = vbox(act)
        col.addView(tv(act, title, 15f).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        if (sub.isNotEmpty()) col.addView(muted(act, sub, 12f))
        r.addView(col, lp(0, weight = 1f))
        r.setOnClickListener { onClick() }
        if (onLong != null) r.setOnLongClickListener { onLong(); true }
        r.layoutParams = lp(b = 4, ctx = act)
        return r
    }

    private fun confirmDownload(name: String, p: String, size: Long) {
        val session = listConnection ?: return
        fun valid() = shown && Hub.conn === session && Hub.state == Hub.State.ONLINE && Hub.can("files")
        if (!valid()) return
        confirm = AlertDialog.Builder(act).setTitle(name).setMessage("Скачать на телефон (${fmtSize(size)})?")
            .setPositiveButton("Скачать") { _, _ ->
                if (valid()) {
                    session.sendJson(JSONObject().put("t", "fs.get").put("path", p))
                    Hub.toast("Запрос отправлен. Статус появится в «Передачах»")
                }
            }.apply {
                if (Hub.can("commands")) setNeutralButton("Открыть на ПК") { _, _ ->
                    if (valid() && Hub.can("commands")) session.sendJson(JSONObject().put("t","fs.open").put("path",p))
                }
            }
            .setNegativeButton("Отмена", null).show()
    }

    // ---------- передачи ----------

    private var displayed = emptyList<Pair<Transfer,String>>()
    private var recipientNames: Map<String,String>? = null
    private val copiedSizes = mutableMapOf<Transfer,TextView>()
    private val progressViews = mutableMapOf<Transfer,Pair<TextView,ProgressBar>>()
    private class RateSample(var bytes: Long, var time: Long, var speed: Double = 0.0)
    private val rates = mutableMapOf<Transfer, RateSample>()
    private val rateViews = mutableMapOf<Transfer,TextView>()
    private val rateTick = Runnable { updateRates() }

    private fun stopRateUpdates() {
        Hub.main.removeCallbacks(rateTick)
        rates.clear()
    }

    private fun updateRates() {
        Hub.main.removeCallbacks(rateTick)
        if (!shown || mode != 1 || rateViews.isEmpty()) return
        val now = android.os.SystemClock.elapsedRealtime()
        var pending = false
        for ((t, label) in rateViews) {
            val done = t.done
            // Begin after the first positive offset so resumed bytes aren't counted twice.
            if (done <= 0L || done >= t.size || t.state != "active") {
                label.visibility = View.GONE
                rates.remove(t)
                continue
            }
            val sample = rates.getOrPut(t) { RateSample(done, now) }
            val elapsed = now - sample.time
            if (done < sample.bytes || elapsed >= 3000) {
                sample.speed = 0.0
                sample.time = now
                sample.bytes = done
            } else if (elapsed >= 600 && done > sample.bytes) {
                val current = (done - sample.bytes) * 1000.0 / elapsed
                sample.speed = if (sample.speed == 0.0) current else 0.6 * sample.speed + 0.4 * current
                sample.time = now
                sample.bytes = done
            }
            if (sample.speed > 0) {
                val seconds = kotlin.math.ceil((t.size - done) / sample.speed).toLong()
                val mbps = sample.speed / 1_000_000
                val text = if (seconds < 60) act.getString(R.string.transfer_eta_short, mbps, seconds)
                    else act.getString(R.string.transfer_eta, mbps, seconds / 60, seconds % 60)
                if (label.text != text) label.text = text
                label.visibility = View.VISIBLE
                pending = true
            } else label.visibility = View.GONE
        }
        // Expire the last estimate even when no further packets arrive.
        if (pending) Hub.main.postDelayed(rateTick, 1000)
    }

    private var refreshPending = false
    private val refreshTransfers = Runnable {
        refreshPending = false
        if (mode == 1) renderTransfers()
    }
    private val percentFormat = java.text.NumberFormat.getPercentInstance()
    private fun percent(value: Int) = percentFormat.format((value / 10) / 100.0)
    private fun progress(t: Transfer) = if (t.size <= 0) 0 else (t.done * 1000 / t.size).toInt().coerceIn(0,1000)

    private fun connectRecipient(transferId: String, fingerprint: String, label: String) {
        val message = if (Hub.connectedId != null && Hub.connectedId != fingerprint)
            "Текущее подключение сменится. Файлы для выбранного компьютера отправятся из очереди."
        else "PocketLink подключится и отправит файлы из очереди для этого компьютера."
        AlertDialog.Builder(act).setTitle("Подключить «$label»?").setMessage(message)
            .setPositiveButton("Подключить") { _,_ ->
                val saved = Prefs.pcById(fingerprint)
                if (Hub.uploadDestination(transferId) != fingerprint || saved?.key == null)
                    Hub.toast("Получатель или очередь изменились. Проверьте список передач.")
                else Hub.connectSaved(saved)
            }.setNegativeButton("Отмена",null).show()
    }

    private fun renderTransfers() {
        val rows = Hub.transfers().map { it to it.state }
        if (transfers.childCount > 0 && rows == displayed) {
            for ((t, size) in copiedSizes) size.text = if (t.done > 0) fmtSize(t.done) else "В очереди"
            for ((t, views) in progressViews) {
                val value = progress(t)
                if (views.second.progress == value) continue
                views.first.text = percent(value)
                views.second.progress = value
            }
            updateRates()
            return
        }
        displayed = rows
        progressViews.clear()
        copiedSizes.clear()
        rateViews.clear()
        transfers.removeAllViews()
        val config = act.resources.configuration
        val textWidth = config.screenWidthDp / config.fontScale
        val wide = textWidth >= 470
        val side = config.screenHeightDp < 480 && textWidth >= 630
        transfers.orientation = if (side) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val buttons = if (side) vbox(act) else hbox(act).apply { isBaselineAligned = false }
        val compact = textWidth < 300
        val pickFiles = when {
            compact -> "+ Файлы"
            wide && !side -> "Отправить файлы на ПК"
            else -> "Выбрать файлы"
        }
        val pickFolder = when {
            compact -> "+ Папка"
            wide && !side -> "Отправить папку на ПК"
            else -> "Выбрать папку"
        }
        buttons.addView(btn(act, pickFiles, 1) { act.pickFiles() }.apply {
            contentDescription = "Отправить файлы на ПК"
        }, if (side) lp(b = 8, ctx = act) else lp(0, weight = 1f, r = 4, ctx = act))
        buttons.addView(btn(act, pickFolder) { act.pickFolder() }.apply {
            contentDescription = "Отправить папку на ПК"
        }, if (side) lp() else lp(0, weight = 1f, l = 4, ctx = act))
        val entries = if (side) {
            transfers.addView(buttons, lp(act.dp((160 * config.fontScale).toInt()), r = 10, ctx = act))
            vbox(act).also { transfers.addView(it, lp(0, weight = 1f, ctx = act)) }
        } else {
            transfers.addView(buttons, lp(t = 4, b = 10, ctx = act))
            transfers
        }
        if (rows.isEmpty()) entries.addView(muted(act, "Передач пока нет. Файлы с ПК сохраняются в Загрузки/PocketLink.").apply { setPadding(0, act.dp(12), 0, 0) })
        val hasUploads = rows.any { it.first.recipient != null }
        val targets = if (hasUploads) recipientNames ?: FileShareTargets.displayNames(
            Prefs.pcs().filter { it.key != null }
        ).also { recipientNames = it } else emptyMap()
        val current = if (hasUploads) Hub.shareDestination() else null
        for ((t, state) in rows) {
            val c = card(act, 12)
            if (state == "unreadable") {
                c.addView(tv(act, t.name, 14f))
                c.addView(tv(act, t.detail, 13f, T.danger))
                c.addView(btn(act, "Выбрать файл заново") { act.pickFiles() })
                entries.addView(c, lp(b = 8, ctx = act))
                continue
            }
            c.addView(tv(act, (if (t.incoming) "↓ " else "↑ ") + t.name, 14f).apply {
                maxLines = if (state == "failed" || state == "queued") 3 else 1
                ellipsize = if (maxLines > 1) android.text.TextUtils.TruncateAt.END else android.text.TextUtils.TruncateAt.MIDDLE
            })
            val target = t.recipient
            val anotherPc = target != null && target != current
            val needsAccess = (state == "queued" || state == "failed") && target != null &&
                target == Hub.connectedId && !Hub.can("files")
            if (target != null && (targets.size > 1 || anotherPc)) {
                val label = targets[target] ?: "ПК удалён из списка"
                val description = "Получатель · $label"
                c.addView(muted(act, if (compact) "→ $label" else description, if (compact) 12f else 13f).apply {
                    contentDescription = description
                    maxLines = if (compact) 1 else 2
                    ellipsize = if (compact) android.text.TextUtils.TruncateAt.MIDDLE else android.text.TextUtils.TruncateAt.END
                }, lp(t = 4, ctx = act))
            }
            val stText = if (needsAccess) "нет доступа" else when (state) {
                "preparing" -> "подготовка"
                "waiting", "queued" -> "в очереди"
                "verifying" -> if (t.incoming) "проверка" else "проверка на ПК"
                "publishing" -> "сохранение"
                "cancelled" -> "отменено"
                "done" -> "готово"
                "failed" -> when {
                    t.detail.isNotEmpty() -> "ошибка"
                    Hub.state != Hub.State.ONLINE -> "нет связи"
                    anotherPc -> "в очереди"
                    target != null -> "повторим отправку"
                    else -> "прервано"
                }
                else -> percent(progress(t))
            }
            val status = tv(act, stText, 13f, if (needsAccess || state == "failed") T.danger else if (state == "done") T.ok else T.muted, true)
            val details = hbox(act)
            val bytes = muted(act, when {
                state == "preparing" -> if (t.done > 0) fmtSize(t.done) else "В очереди"
                t.id.startsWith("prepare-") -> ""
                else -> fmtSize(t.size)
            }, 12f)
            if (state == "preparing") copiedSizes[t] = bytes
            details.addView(bytes, lp(0, weight = 1f, r = 12, ctx = act))
            details.addView(status)
            c.addView(details, lp(t = 4, ctx = act))
            val hint = if (needsAccess) "На компьютере разрешите «Файлы ПК» для этого устройства. Отправка продолжится автоматически."
                else t.detail
            if (hint.isNotEmpty()) c.addView(tv(act, hint, 14f, T.text), lp(t = 6, ctx = act))
            if (state == "active") {
                val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    progress = this@FilesPage.progress(t)
                }
                progressViews[t] = status to bar
                c.addView(bar, lp(t = 6, ctx = act))
                val rate = muted(act, "", 12f).apply { visibility = View.GONE }
                rateViews[t] = rate
                c.addView(rate, lp(t = 3, ctx = act))
            }
            if (state == "preparing") c.addView(btn(act, "Отменить подготовку") { Hub.cancelUpload(t.id) }, lp(t = 8, ctx = act))
            if (t.id.startsWith("u")) {
                if (needsAccess) {
                    c.addView(btn(act, "Отменить", 3) { Hub.cancelUpload(t.id) }, lp(t = 8, ctx = act))
                } else if (state == "failed" || state == "queued") {
                    val resume = when {
                        anotherPc && target != null && target in targets ->
                            btn(act, "Подключить получателя") { connectRecipient(t.id, target, targets.getValue(target)) }
                        anotherPc -> btn(act, "Мои компьютеры") { act.showDevices() }
                        else -> btn(act, "Продолжить передачу", if (state == "failed") 1 else 0) { Hub.retryUpload(t.id) }
                    }
                    val stop = btn(act, "Отменить", 3) { Hub.cancelUpload(t.id) }
                    if (wide) {
                        val actions = hbox(act)
                        actions.addView(resume, lp(0, weight = 2f, r = 8, ctx = act))
                        actions.addView(stop, lp(0, weight = 1f, ctx = act))
                        c.addView(actions, lp(t = 10, ctx = act))
                    } else {
                        c.addView(resume, lp(t = 10, ctx = act))
                        c.addView(stop, lp(t = 8, ctx = act))
                    }
                } else if (state == "active") c.addView(btn(act, "Отменить", 3) { Hub.cancelUpload(t.id) }, lp(t = 8, ctx = act))
            }
            if (t.id.startsWith("d") && state in listOf("waiting","active","verifying"))
                c.addView(btn(act, "Отменить загрузку") { Hub.cancelUpload(t.id) }, lp(t = 8, ctx = act))
            entries.addView(c, lp(b = 8, ctx = act))
        }
        rates.keys.retainAll(rateViews.keys)
        updateRates()
    }

    // ---------- буфер ----------

    private fun renderClip() {
        clip.removeAllViews()
        if (clipSource !== Hub.conn || Hub.state != Hub.State.ONLINE || !Hub.can("clipboard")) {
            lastClip = ""
            clipSource = null
        }
        val session = Hub.conn
        val id = Hub.connectedId
        val saved = if (shown) Prefs.clipboardTarget(id) else null
        fun openDraft() {
            if (saved == null || !shown || mode != 2 || Hub.connectedId != id) return
            act.openUtility(ClipboardEditorPage(act, saved.first, saved.second))
        }
        fun editorLink() {
            if (saved != null) clip.addView(actionRow(act, "Черновик", saved.second) { openDraft() }, lp(t = 10, ctx = act))
        }
        if (Hub.state != Hub.State.ONLINE || !Hub.can("clipboard")) {
            val why=when {
                Hub.state != Hub.State.ONLINE -> "Подключите компьютер, чтобы обмениваться текстом."
                !Hub.allow.has("clipboard") -> "Проверяю доступ к буферу обмена…"
                else -> "На ПК запрещён буфер обмена. Откройте «Устройства» → «Устройства и разрешения» и разрешите обмен для этого телефона."
            }
            clip.addView(card(act).apply { addView(tv(act,why,14f)) },lp(t=6,ctx=act))
            editorLink()
            return
        }
        fun current() = shown && mode == 2 && Hub.conn === session && Hub.connectedId == id
        clip.addView(btn(act, "Отправить буфер на ПК", 1) {
            if (current()) Hub.sendCurrentClipboard()
        }, lp(t=6,ctx=act))
        clip.addView(btn(act, if (Hub.requestingClip) "Жду ответ ПК…" else "Получить буфер ПК") {
            if (current()) Hub.requestCurrentClipboard()
        }.apply { isEnabled = !Hub.requestingClip }, lp(t=8,ctx=act))
        editorLink()
        val c = card(act)
        c.addView(muted(act, "Последнее с ПК", 12f))
        c.addView(tv(act, lastClip.ifEmpty { "—" }, 14f).apply { setTextIsSelectable(true) }, lp(t = 4, ctx = act))
        clip.addView(c, lp(t = 10, ctx = act))
        clip.addView(muted(act, "Автоотправка доступна в настройках телефона. Текст с пометкой «Конфиденциально» остаётся на устройстве.", 12f).apply { setPadding(act.dp(4), act.dp(10), 0, 0) })
    }

    override fun onShow() {
        recipientNames = null
        if (mode == 1) displayed = emptyList()
        shown = true
        if (listConnection !== Hub.conn || Hub.state != Hub.State.ONLINE || !Hub.can("files")) clearFolder()
        setMode(mode)
    }
    override fun onHide() {
        shown = false
        stopRateUpdates()
        clearRequest()
        confirm?.dismiss()
        confirm = null
        browser.removeCallbacks(applyFilter)
        Hub.main.removeCallbacks(refreshTransfers)
        refreshPending = false
    }

    override fun onHub(ev: String, data: Any?) {
        when (ev) {
            "json" -> {
                val m = data as? JSONObject ?: return
                if (!shown || mode != 0 || listConnection !== Hub.conn || requestedPath == null) return
                val id = m.optString("requestId")
                if (id.isNotEmpty() && id != listRequest) return
                if (m.optString("t") == "busy" && m.optString("for") == "fs.list") {
                    showListFailure("ПК занят. Повторите открытие папки.")
                    return
                }
                if (m.optString("t") == "denied" && m.optString("what") == "files") {
                    clearFolder()
                    showListFailure("На ПК запрещён доступ к файлам")
                    return
                }
                if (m.optString("t") == "fs.list" && Hub.can("files") && Hub.state == Hub.State.ONLINE) {
                    if (m.optString("path") != requestedPath) return
                    clearRequest()
                    pageStart = 0
                    limited = m.optBoolean("limited")
                    if (path != m.optString("path")) {
                        filter.clearFocus()
                        filter.setText("")
                    }
                    path = m.optString("path")
                    parent = if (m.isNull("parent")) null else m.optString("parent")
                    error = m.optString("error")
                    items = (0 until (m.optJSONArray("items")?.length() ?: 0)).mapNotNull { m.optJSONArray("items")?.optJSONObject(it) }
                    roots = (0 until (m.optJSONArray("roots")?.length() ?: 0)).mapNotNull { m.optJSONArray("roots")?.optJSONObject(it) }
                    loaded = true
                    if (mode == 0) renderBrowser()
                }
            }
            "transfer" -> if (shown && mode == 1 && !refreshPending) {
                refreshPending = true
                Hub.main.postDelayed(refreshTransfers, 100)
            }
            "clip.request" -> if (shown && mode == 2) renderClip()
            "clip" -> { clipSource = Hub.conn; lastClip = data as? String ?: ""; if (shown && mode == 2) renderClip() }
            "state", "config" -> {
                recipientNames = null
                if (clipSource !== Hub.conn || Hub.state != Hub.State.ONLINE || !Hub.can("clipboard")) {
                    lastClip = ""
                    clipSource = null
                }
                if (shown && mode == 2) renderClip()
                if (shown && mode == 1) {
                    displayed = emptyList()
                    renderTransfers()
                }
                if (listConnection !== Hub.conn || Hub.state != Hub.State.ONLINE || !Hub.can("files")) clearFolder()
                if (shown && mode == 0 && !loaded) setMode(0)
            }
        }
    }
}
