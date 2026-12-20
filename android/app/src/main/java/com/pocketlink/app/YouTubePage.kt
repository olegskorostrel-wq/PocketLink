package com.pocketlink.app

import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.SeekBar
import androidx.core.view.doOnNextLayout
import androidx.core.widget.doAfterTextChanged
import org.json.JSONObject

class YouTubePage(act: MainActivity) : Page(act) {
    private val title = tv(act, "YouTube на ПК", 17f, T.text, true)
    private val stateText = muted(act, "Подключаю расширение…")
    private val resultsHeading = sectionTitle(act, "Результаты поиска")
    private val items = vbox(act)
    private var visible = false
    private var resultKey = ""
    private val covers = YouTubeCovers { canRequest() }
    private val nowPlayingCover = ImageView(act)
    private val feedback = YouTubeControls()
    private val resultBar = hbox(act)
    private val searchInfo = muted(act, "", 14f).apply { visibility = View.GONE }
    private val openingInfo = muted(act, "", 14f).apply { visibility = View.GONE }
    private var openingRequest = ""
    private var openingVideo = ""
    private var openingPlayback = ""
    private var waitingForPlay = ""
    private val openingTimeout = Runnable {
        if (openingRequest.isNotEmpty()) {
            finishOpening("ПК не подтвердил открытие видео. Проверьте вкладку YouTube и повторите действие.")
            renderControls()
        }
    }
    private var searchId = ""
    private var beforeSearch = ""
    private var searchStarted = 0L
    private var searchError = ""
    private var lastStateAt = 0L
    private var lastReadAt = 0L
    private val searchTimeout = Runnable {
        if (searchId.isNotEmpty()) endSearch("Поиск не завершился. Проверьте вкладку YouTube на ПК и повторите запрос.")
    }
    private val settle = Runnable {
        if (canRequest() && feedback.expire(SystemClock.elapsedRealtime())) {
            renderControls()
            Hub.send("youtube.get")
            Hub.toast("YouTube не подтвердил действие. Проверьте состояние плеера.")
        }
    }
    private val compact = act.resources.configuration.run { fontScale >= 1.2f || screenWidthDp < 390 }
    private val wide = act.resources.configuration.run { screenWidthDp >= 600 && screenWidthDp / fontScale >= 510 }
    private lateinit var searchRow: android.widget.LinearLayout
    private fun scheduleSettle() {
        Hub.main.removeCallbacks(settle)
        feedback.nextDeadline?.let { Hub.main.postDelayed(settle, maxOf(1L, it - SystemClock.elapsedRealtime())) }
    }
    private var duration = 0
    private var position = 0
    private val scrubber = SeekBar(act)
    private var dragging = false
    private var draggingVolume = false
    private var seekTarget = ""
    private var volumeTarget = ""
    private var rate = 1.0
    private val played = muted(act, "")
    private val previous = btn(act, "Назад") {
        if (feedback.snapshot.optBoolean("canPrevious",true)) command("previous")
        else command("seek","value",0)
    }
    private val next = btn(act, "Далее") { command("next") }
    private val captions = btn(act, "Субтитры") { command("captions") }
    private val theater = btn(act, "Театр") { command("theater") }
    private val fullscreen = btn(act, "На весь экран", 3) { command("fullscreen") }
    private val playerNotice = muted(act,"",14f).apply {
        background = roundBg(T.panel2,12,act)
        setPadding(act.dp(12),act.dp(10),act.dp(12),act.dp(10))
        visibility = View.GONE
    }
    private val playPause = iconBtn(act, R.drawable.ic_play, 48, android.graphics.Color.WHITE, T.primary) { command("toggle") }
    private val backward = btn(act, "−10 с") { command("seek", "value", maxOf(0, position - 10)) }
    private val forward = btn(act, "+10 с") { command("seek", "value", minOf(duration, position + 10)) }
    private val volume = SeekBar(act).apply {
        max = 100
        contentDescription = "Громкость YouTube"
    }
    private val volumeText = tv(act, "—", 14f, T.text, true).apply {
        gravity = android.view.Gravity.END
        // Keep the thumb under the finger when the value crosses 10 or 100.
        minWidth = kotlin.math.ceil(paint.measureText(act.getString(R.string.youtube_volume, 100))).toInt()
    }
    private val mute = iconBtn(act, R.drawable.ic_volume, 48) { command("mute") }
    private val speed = btn(act, "Скорость") {
        val choices = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0)
        val video = currentVideoId
        android.app.AlertDialog.Builder(act).setTitle("Скорость воспроизведения")
            .setSingleChoiceItems(choices.map { speedLabel(it) }.toTypedArray(), choices.indexOf(rate)) { dialog, index ->
                dialog.dismiss()
                if (currentVideoId == video) command("rate", "value", choices[index])
                else Hub.toast("Видео изменилось. Откройте список заново")
            }.setNegativeButton("Отмена", null).show()
    }
    private var live=false
    private var muteSupported=false
    private var extensionAvailable = false
    private var videoAvailable = false
    private var currentVideoId=""
    private var liked=false
    private var choosingQuality=false
    private var requestedVideo=""
    private var requestedToken=""
    private val qualityTimeout=Runnable{if(choosingQuality){choosingQuality=false;renderControls();Hub.toast(act.getString(R.string.youtube_quality_timeout))}}
    private val qualityInfo=muted(act,"")
    private val qualityButton=btn(act,"Качество видео"){choosingQuality=true;requestedVideo=currentVideoId;requestedToken=java.util.UUID.randomUUID().toString();command("quality.get","queryToken",requestedToken);Hub.main.removeCallbacks(qualityTimeout);Hub.main.postDelayed(qualityTimeout,12000)}.apply{isEnabled=false}
    private val likeButton=btn(act,"Нравится"){command("like.set","enabled",!liked)}.apply{isEnabled=false}
    private val queueItems = vbox(act)
    private val queueStatus = muted(act, "")
    private val queueAuto = android.widget.Switch(act).apply { text="Следующее видео автоматически"; setTextColor(T.text) }
    private var queueAvailable=false
    private var queueActive=false
    private var hasQueuedVideos=false
    private var hasQueueMessage=false
    private var changingQueue=false
    private var queueKey=""
    private lateinit var queueCard:android.widget.LinearLayout
    private var queueExpanded = false
    private val queueActions = vbox(act)
    private val queueToggle = btn(act, "Запустить очередь", 1) {
        queueCommand(if (queueActive) "stop" else "start")
    }
    private val queueExpand = btn(act, "Вся очередь", 3) {
        queueExpanded = !queueExpanded
        renderQueue(feedback.snapshot.optJSONObject("queue"))
        if (!queueExpanded) (root as ScrollView).scrollTo(0,queueCard.top)
        covers.schedule()
    }
    private var requestRefused = false
    private fun accessDenied() = requestRefused || !Hub.remoteModuleEnabled("youtube") ||
        (Hub.allow.has("youtube") && !Hub.can("youtube"))
    private fun canRequest() = visible && Hub.state == Hub.State.ONLINE && !accessDenied()
    private val refresh = object : Runnable {
        override fun run() {
            if (!canRequest()) return
            // New PCs push fresh states. Older PCs still need a periodic read.
            val now = SystemClock.elapsedRealtime()
            if (lastStateAt == 0L || now - lastStateAt >= 2600 || now - lastReadAt >= 12000) {
                lastReadAt = now
                Hub.send("youtube.get")
            }
            Hub.main.postDelayed(this, 3000)
        }
    }
    private val offline=emptyState(act,"YouTube на компьютере","Подключите ПК, затем откройте YouTube в браузере с расширением PocketLink.","Подключить ПК"){act.showDevices()}
    private val accessPrompt = card(act, 16).apply {
        addView(tv(act, "ПК запретил управление YouTube", 18f, T.text, true))
        addView(muted(act, "На ПК проверьте модуль YouTube и раздел «Что разрешено телефону». Затем откройте «Устройства» → «Устройства и разрешения» и разрешите YouTube для этого телефона.", 14f), lp(t=8,ctx=act))
        addView(btn(act, "Выбрать другой ПК") { act.showDevices() }, lp(t=12,ctx=act))
    }
    private val extensionPrompt = card(act, 16).apply {
        addView(tv(act, "Нет связи с YouTube", 18f, T.text, true))
        addView(muted(act, "Откройте www.youtube.com в обычной вкладке на ПК. Если вкладка уже открыта, обновите её.", 14f), lp(t=8,ctx=act))
        addView(tv(act, "Первое подключение Firefox", 15f, T.text, true), lp(t=16,ctx=act))
        addView(muted(act, "1. На ПК откройте PocketLink → Настройки → YouTube.\n\n2. В Firefox нажмите Ctrl+Shift+A → PocketLink YouTube → Настройки.\n\n3. Укажите ключ и порт из PocketLink. Нажмите «Сохранить и подключить» и обновите вкладку YouTube.", 14f), lp(t=8,ctx=act))
        addView(btn(act, "Проверить подключение", 1) {
            if (canRequest()) {
                Hub.send("youtube.get")
                Hub.toast("Проверяю связь с расширением…")
            }
        }, lp(t=12,ctx=act))
    }
    private val openVideo = muted(act, "Найдите видео выше или откройте его на компьютере.", 14f)
    private val player = card(act, if (wide) 12 else 16)
    private lateinit var contentBody:android.widget.LinearLayout
    private fun connectionState(){
        val connected = Hub.state == Hub.State.ONLINE
        val online = connected && !accessDenied()
        if (!::contentBody.isInitialized) return
        if (wide && ::searchRow.isInitialized) searchRow.visibility = if (online && extensionAvailable) View.VISIBLE else View.GONE
        for (i in 1 until contentBody.childCount) {
            val child = contentBody.getChildAt(i)
            val show = when (child) {
                offline -> !connected
                accessPrompt -> connected && !online
                extensionPrompt -> online && !extensionAvailable
                openVideo -> online && extensionAvailable && !videoAvailable
                resultBar, items -> online && extensionAvailable && items.childCount > 0 && searchId.isEmpty()
                searchInfo -> online && extensionAvailable && searchInfo.text.isNotBlank()
                openingInfo -> online && extensionAvailable && openingInfo.text.isNotBlank()
                player -> online && extensionAvailable && videoAvailable
                queueCard -> online && queueAvailable && (queueActive || hasQueuedVideos || hasQueueMessage)
                else -> online && extensionAvailable
            }
            child.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    override val root: View = ScrollView(act).apply {
        val body = vbox(act, 12)
        contentBody=body
        val heading = hbox(act).apply {
            addView(pageHeading(act, "YouTube"), if (wide) lp(-2) else lp(0, weight = 1f))
            addView(iconBtn(act, R.drawable.ic_refresh) {
                if (canRequest()) {
                    Hub.send("youtube.get")
                    covers.retry()
                } else act.showDevices()
            }.apply { contentDescription = "Обновить состояние и обложки" })
        }
        body.addView(heading, lp(b = 6, ctx = act))
        body.addView(offline)
        body.addView(accessPrompt)
        body.addView(extensionPrompt, lp(b=12,ctx=act))
        val nowPlaying = hbox(act)
        val coverWidth = when {
            wide -> 96
            compact -> 88
            else -> 120
        }
        nowPlaying.addView(nowPlayingCover, lp(act.dp(coverWidth), act.dp(coverWidth * 9 / 16), r = 12, ctx = act))
        nowPlaying.addView(vbox(act).apply {
            addView(title)
            addView(stateText, lp(t = 4, ctx = act))
        }, lp(0, weight = 1f))
        val query = input(act, "Видео или ссылка").apply {
            setSingleLine()
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
            setOnEditorActionListener { _, action, event ->
                val entered = action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                    (event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_UP)
                if (entered) submitSearch(text.toString())
                entered
            }
        }
        val search = hbox(act)
        search.addView(query, lp(0, weight = 1f, r = 8, ctx = act))
        val submit = btn(act, "Найти", 1) { submitSearch(query.text.toString()) }
        query.doAfterTextChanged {
            submit.text = if (YouTubeControls.videoFromLink(it.toString().trim()) != null) "Открыть" else "Найти"
        }
        search.addView(submit, lp(-2))
        searchRow = search
        if (wide) heading.addView(search, 1, lp(0, weight = 1f, l = 16, r = 8, ctx = act))
        else body.addView(search, lp(b = 12, ctx = act))
        body.addView(searchInfo, lp(b=12,ctx=act))
        body.addView(openingInfo, lp(b=12,ctx=act))
        body.addView(openVideo, lp(b=12,ctx=act))
        player.addView(playerNotice, lp(b = 10, ctx = act))
        val playback = hbox(act)
        playback.addView(backward, lp(0, weight = 1f))
        playback.addView(playPause, lp(act.dp(48), act.dp(48), l = 8, r = 8, ctx = act))
        playback.addView(forward, lp(0, weight = 1f))
        if (wide) player.addView(hbox(act).apply {
            addView(nowPlaying, lp(0, weight = 1.24f, r = 14, ctx = act))
            addView(playback, lp(0, weight = 1f))
        }) else {
            player.addView(nowPlaying, lp(b = 12, ctx = act))
            player.addView(playback)
        }
        scrubber.contentDescription = "Позиция видео"
        scrubber.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser || !bar.isEnabled) return
                played.text = playbackTime(progress)
                if (!dragging) command("seek", "value", progress)
            }
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true; seekTarget = currentVideoId }
            override fun onStopTrackingTouch(bar: SeekBar) {
                if (dragging && bar.isEnabled && seekTarget == currentVideoId) command("seek", "value", bar.progress)
                dragging = false
            }
        })
        played.gravity = android.view.Gravity.CENTER
        val sound = hbox(act)
        sound.addView(mute)
        sound.addView(volume, lp(0,act.dp(48),weight=1f))
        sound.addView(volumeText,lp(-2,-2))
        volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                volumeText.text = act.getString(R.string.youtube_volume, progress)
                if (!draggingVolume) command("volume", "value", progress)
            }
            override fun onStartTrackingTouch(bar: SeekBar) { draggingVolume = true; volumeTarget = currentVideoId }
            override fun onStopTrackingTouch(bar: SeekBar) {
                if (draggingVolume && volumeTarget == currentVideoId) command("volume", "value", bar.progress)
                draggingVolume = false
            }
        })
        if (wide) {
            val timeline = vbox(act).apply {
                addView(scrubber, lp(h = act.dp(44)))
                addView(played)
            }
            player.addView(hbox(act).apply {
                addView(timeline, lp(0, weight = 1.24f, r = 14, ctx = act))
                addView(sound, lp(0, weight = 1f))
            }, lp(t = 4, ctx = act))
        } else {
            player.addView(scrubber, lp(h = act.dp(44), t = 4, ctx = act))
            player.addView(played)
            player.addView(sound, lp(t = 6, ctx = act))
        }
        val controls = listOf(previous, next, captions, theater)
        for (row in controls.chunked(if (wide) 4 else 2)) {
            player.addView(hbox(act).apply {
                row.forEachIndexed { index, control ->
                    addView(control, lp(0, weight = 1f, l = if (index == 0) 0 else 6, ctx = act))
                }
            }, lp(t=6, ctx=act))
        }
        val modes = hbox(act)
        modes.addView(speed,lp(0,weight=1f,r=6,ctx=act))
        modes.addView(fullscreen,lp(0,weight=1f))
        player.addView(modes,lp(t=6,ctx=act))
        val advanced=if(compact)vbox(act)else hbox(act)
        advanced.addView(qualityButton,if(compact)lp(t=4,b=4,ctx=act)else lp(0,weight=1f,r=6,ctx=act))
        advanced.addView(likeButton,if(compact)lp(t=4,b=4,ctx=act)else lp(0,weight=1f,ctx=act))
        player.addView(advanced,lp(t=8,ctx=act))
        player.addView(qualityInfo,lp(t=4,ctx=act))
        body.addView(player)
        queueCard = card(act,16).apply {
            visibility = View.GONE
            addView(tv(act, "Очередь YouTube", 16f, T.text, true))
            addView(queueStatus, lp(t=6, b=8, ctx=act))
            queueActions.addView(queueToggle)
            queueActions.addView(queueAuto, lp(t=8, ctx=act))
            queueAuto.setOnCheckedChangeListener { _, checked ->
                if (!changingQueue) queueCommand("auto", JSONObject().put("enabled",checked))
            }
            queueActions.addView(queueItems, lp(t=8, ctx=act))
            queueActions.addView(queueExpand, lp(t=8, ctx=act))
            queueActions.addView(btn(act, "Очистить очередь", 3) {
                android.app.AlertDialog.Builder(act).setTitle("Очистить очередь?")
                    .setMessage("Текущий ролик в браузере продолжит воспроизводиться.")
                    .setPositiveButton("Очистить") { _, _ -> queueCommand("clear") }
                    .setNegativeButton("Отмена", null).show()
            }, lp(t=8, ctx=act))
            addView(queueActions)
        }
        body.addView(queueCard,lp(t=12,ctx=act))
        resultBar.addView(resultsHeading, lp(0, weight=1f))
        resultBar.addView(btn(act,"К пульту",3){ scrollTo(0,0) }.apply {
            setPadding(act.dp(12),act.dp(6),act.dp(12),act.dp(6))
        }, lp(-2))
        body.addView(resultBar, lp(t=12,ctx=act))
        body.addView(items)
        addView(body)
        setOnScrollChangeListener { _, _, _, _, _ -> covers.onScroll() }
        body.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> covers.schedule() }
    }

    private fun speedLabel(value: Double) = value.toString().removeSuffix(".0").replace('.', ',') + "×"
    private fun elapsed(seconds: Int): String {
        val minutes = seconds / 60
        val prefix = if (minutes >= 60) "${minutes / 60}:" + (minutes % 60).toString().padStart(2, '0') else minutes.toString()
        return "$prefix:" + (seconds % 60).toString().padStart(2, '0')
    }
    private fun playbackTime(at: Int) = elapsed(at) + " / " + elapsed(duration)

    private fun submitSearch(query: String) {
        if (query.isBlank()) { Hub.toast("Введите название видео"); return }
        act.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(root.windowToken, 0)
        root.findFocus()?.clearFocus()
        val text = query.trim()
        val video = YouTubeControls.videoFromLink(text)
        when {
            video != null -> command("play", "id", video)
            text.contains("://") -> Hub.toast("Вставьте ссылку на видео с YouTube или введите название.")
            else -> command("search", "query", text.take(200))
        }
    }

    private fun command(action: String, key: String? = null, value: Any? = null) {
        if (!visible || accessDenied()) return
        if(action=="next"&&queueAvailable&&queueActive){queueCommand("next");return}
        if (Hub.state != Hub.State.ONLINE) { Hub.toast("Нет связи с ПК"); return }
        if (!extensionAvailable) {
            stateText.text = stateText.context.getString(R.string.youtube_extension_missing)
            Hub.toast("Расширение PocketLink не подключено к ПК")
            Hub.send("youtube.get"); return
        }
        if (action != "search" && action != "play" && !videoAvailable) {
            Hub.toast("Открой вкладку YouTube на ПК или сначала найди видео"); return
        }
        if (action == "play" && value == currentVideoId && videoAvailable && !queueActive &&
            openingRequest.isEmpty() && feedback.snapshot.optBoolean("playerReady", true)) {
            // A navigation to the very same URL resets volume and can lose
            // Firefox's playback permission. Return to this player instead.
            (root as ScrollView).scrollTo(0, 0)
            if (feedback.bool("paused",true) && !feedback.busy("paused")) command("toggle")
            else Hub.toast("Этот ролик уже открыт на ПК")
            return
        }
        if(action=="mute"&&!muteSupported){Hub.toast("Для этой кнопки обновите PocketLink на ПК и расширение браузера");return}
        val id = java.util.UUID.randomUUID().toString()
        val message = JSONObject().put("t", "youtube.cmd").put("action", action).put("requestId", id)
        if (key != null) message.put(key, value)
        if (!feedback.prepare(message, SystemClock.elapsedRealtime())) return
        if (action == "search") {
            searchId = id
            beforeSearch = resultKey
            searchStarted = SystemClock.elapsedRealtime()
            searchError = feedback.snapshot.optString("error")
            searchInfo.text = "Ищу видео на компьютере…"
            Hub.main.removeCallbacks(searchTimeout)
            Hub.main.postDelayed(searchTimeout,12000)
            connectionState()
        }
        if (action == "play") {
            if (value !is String || !YouTubeCovers.validId.matches(value) || openingVideo == value) return
            waitingForPlay = ""
            openingRequest = id
            openingVideo = value
            openingPlayback = feedback.snapshot.optString("playbackId")
            openingInfo.text = "Открываю видео на ПК…"
            Hub.main.removeCallbacks(openingTimeout)
            Hub.main.postDelayed(openingTimeout, 15000)
            connectionState()
            (root as ScrollView).scrollTo(0, 0)
        } else if (openingRequest.isEmpty() && openingInfo.text.isNotBlank()) {
            openingInfo.text = ""
            connectionState()
        }
        Hub.send(message)
        renderControls()
    }

    private fun finishOpening(message: String) {
        Hub.main.removeCallbacks(openingTimeout)
        openingRequest = ""
        openingVideo = ""
        openingPlayback = ""
        waitingForPlay = ""
        openingInfo.text = message
        connectionState()
    }

    private fun trackOpening(state: JSONObject) {
        if (openingRequest.isEmpty()) {
            if (waitingForPlay.isNotEmpty() && (state.optString("videoId") != waitingForPlay ||
                !state.optBoolean("paused",true) || state.optString("error").isNotBlank())) {
                waitingForPlay = ""
                openingInfo.text = ""
            }
            return
        }
        val reply = state.optString("requestId")
        if (state.optString("failedRequestId") == openingRequest ||
            (reply == openingRequest && !state.optBoolean("accepted", true))) {
            finishOpening(state.optString("error").ifBlank { "Не удалось открыть видео на ПК." })
            return
        }
        // An enqueue acknowledgement still describes the old page, including
        // when the user explicitly reopens the currently playing video.
        if (reply.isNotEmpty() || state.optString("videoId") != openingVideo ||
            (openingPlayback.isNotEmpty() && state.optString("playbackId") == openingPlayback)) return
        if (state.optString("error").isNotEmpty()) finishOpening("")
        else if (state.optBoolean("playerReady", state.optDouble("duration", 0.0) > 0 || state.optBoolean("live"))) {
            finishOpening(if (state.optBoolean("paused")) "Видео открыто на ПК. Нажмите кнопку воспроизведения." else "")
            if (state.optBoolean("paused")) waitingForPlay = state.optString("videoId")
        }
    }

    private fun endSearch(message: String) {
        Hub.main.removeCallbacks(searchTimeout)
        searchId = ""
        searchInfo.text = message
        connectionState()
        if (message.isBlank() && items.childCount > 0) {
            root.post {
                if (canRequest() && resultBar.isShown && searchId.isEmpty()) {
                    (root as ScrollView).scrollTo(0, resultBar.top)
                    covers.schedule()
                }
            }
        }
    }

    private fun queueCommand(action:String,details:JSONObject=JSONObject()) {
        if(Hub.state!=Hub.State.ONLINE){Hub.toast("Нет связи с ПК");return}
        if (!visible || accessDenied()) return
        if(!queueAvailable){Hub.toast("Для очереди нужна новая версия PocketLink на ПК");return}
        if(action in listOf("start","next")&&!extensionAvailable){Hub.toast("Подключите расширение браузера и откройте YouTube на ПК");return}
        val message=JSONObject(details.toString()).put("t","youtube.cmd").put("action","queue.$action")
        Hub.send(message)
    }
    private fun renderQueue(queue:JSONObject?) {
        queueAvailable=queue!=null
        hasQueuedVideos=(queue?.optJSONArray("items")?.length() ?: 0) > 0
        queueActive=queue?.optString("active").orEmpty().isNotEmpty()
        if (queue == null) {
            queueKey = ""
            queueExpanded = false
            return
        }
        changingQueue = true
        queueAuto.isChecked = queue.optBoolean("auto")
        queueAuto.isEnabled = queue.optBoolean("autoplaySupported")
        changingQueue = false
        queueToggle.text = if (queueActive) "Остановить очередь" else "Запустить очередь"
        queueActions.visibility = if (hasQueuedVideos) View.VISIBLE else View.GONE
        val message = queue.optString("message")
        hasQueueMessage = message.isNotBlank()
        val state = feedback.snapshot
        queueStatus.text = when {
            !hasQueuedVideos -> message
            !queue.optBoolean("autoplaySupported") -> act.getString(R.string.youtube_queue_legacy, message)
            state.optBoolean("live") && !YouTubeControls.isLive(state) && queueAuto.isChecked ->
                "Расширение считает запись эфиром. Для ручного перехода нажмите «Далее»."
            else -> message
        }
        queueStatus.visibility = if (queueStatus.text.isBlank()) View.GONE else View.VISIBLE
        val list = queue.optJSONArray("items") ?: org.json.JSONArray()
        val count = minOf(100, list.length())
        if (count <= 3) queueExpanded = false
        val active = queue.optString("active")
        val key = list.toString() + active + queueExpanded
        if (key == queueKey) return
        // Adding a video while browsing must not move the next search result
        // out from under the user's finger as the queue above it grows.
        if (resultBar.isShown && items.isShown && resultBar.top > 0 && root.scrollY >= resultBar.top - act.dp(8)) {
            val offset = root.scrollY - resultBar.top
            val keyAtScroll = resultKey
            resultBar.doOnNextLayout {
                if (visible && resultBar.isShown && resultKey == keyAtScroll && searchId.isEmpty() && openingRequest.isEmpty())
                    (root as ScrollView).scrollTo(0, resultBar.top + offset)
            }
        }
        queueKey = key
        queueItems.removeAllViews()
        queueExpand.visibility = if (count > 3) View.VISIBLE else View.GONE
        queueExpand.text = if (queueExpanded) "Свернуть очередь" else "Вся очередь · $count"
        val current = (0 until count).firstOrNull { list.optJSONObject(it)?.optString("key") == active } ?: 0
        val start = if (queueExpanded) 0 else minOf(current, maxOf(0, count - 3))
        val end = if (queueExpanded) count else minOf(count, start + 3)
        for (i in start until end) {
            val item = list.optJSONObject(i) ?: continue
            val itemKey=item.optString("key")
            val row=hbox(act)
            val name=item.optString("title").ifBlank { item.optString("id") }
            val thumb = ImageView(act)
            covers.bind(thumb, item.optString("id"))
            val width = if (compact) 64 else 80
            row.addView(thumb, lp(act.dp(width), act.dp(width*9/16), r=8, ctx=act))
            row.addView(tv(act,"${i+1}. "+name,14f,if(itemKey==queue.optString("active"))T.accent else T.text,itemKey==queue.optString("active")),lp(0,weight=1f,r=8,ctx=act))
            val menu={android.app.AlertDialog.Builder(act).setTitle(name).setItems(arrayOf("Воспроизвести","Выше","Ниже","Удалить")){_,which->
                val details=JSONObject().put("key",itemKey)
                when(which){0->queueCommand("start",details);1->queueCommand("move",details.put("direction",-1));2->queueCommand("move",details.put("direction",1));3->queueCommand("remove",details)}
            }.setNegativeButton("Отмена",null).show();Unit}
            row.addView(iconBtn(act,R.drawable.ic_more){menu()}.apply { contentDescription="Действия с видео: $name" })
            row.setOnClickListener{menu()}
            queueItems.addView(row,lp(t=8,ctx=act))
        }
    }

    private fun clearSession() {
        extensionAvailable = false
        videoAvailable = false
        queueAvailable = false
        queueActive = false
        hasQueuedVideos = false
        queueExpanded = false
        choosingQuality = false
        currentVideoId = ""
        dragging = false
        draggingVolume = false
        Hub.main.removeCallbacks(qualityTimeout)
        Hub.main.removeCallbacks(searchTimeout)
        Hub.main.removeCallbacks(settle)
        searchId = ""
        searchInfo.text = ""
        finishOpening("")
        hasQueueMessage = false
        lastStateAt = 0L
        feedback.clear()
        covers.reset()
        items.removeAllViews()
        queueItems.removeAllViews()
        resultKey = ""
        queueKey = ""
    }
    private fun updateConnection() {
        Hub.main.removeCallbacks(refresh)
        if (!canRequest()) clearSession()
        connectionState()
        if (canRequest()) refresh.run()
    }
    override fun onShow() {
        if (visible) return
        requestRefused = false
        visible = true
        updateConnection()
    }
    override fun onHide() {
        visible = false
        Hub.main.removeCallbacks(refresh)
        clearSession()
    }

    override fun onHub(ev: String, data: Any?) {
        if (!visible) return
        if (ev == "state" || ev == "config") {
            if (Hub.state != Hub.State.ONLINE || ev == "config" && Hub.can("youtube")) requestRefused = false
            updateConnection()
            return
        }
        if (ev != "json" || !canRequest()) return
        val state = data as? JSONObject ?: return
        if (state.optString("t") == "denied" && state.optString("what") == "youtube") {
            requestRefused = true
            updateConnection()
            return
        }
        if (state.optString("t") == "youtube.thumb") {
            covers.receive(state)
            return
        }
        if (state.optString("t") != "youtube.state") return
        lastStateAt = SystemClock.elapsedRealtime()
        if (feedback.accept(state, lastStateAt)) Hub.toast("YouTube не подтвердил действие. Состояние обновлено.")
        renderQueue(state.optJSONObject("queue"))
        val tab = state.optBoolean("connected")
        extensionAvailable = state.optBoolean("extensionConnected", tab)
        if (!tab && searchId.isNotEmpty()) endSearch("Вкладка YouTube отключилась. Повторите поиск после подключения.")
        videoAvailable = tab && (!state.has("videoId") || state.optString("videoId").isNotBlank() ||
            state.optDouble("duration", 0.0) > 0.0 || state.optBoolean("live"))
        if (!videoAvailable) {
            choosingQuality = false
            Hub.main.removeCallbacks(qualityTimeout)
        }
        connectionState()
        openVideo.text = state.optString("error").ifEmpty { "Найдите видео выше или откройте его на компьютере." }
        stateText.text = state.optString("channel")
        playerNotice.text = state.optString("error")
        playerNotice.visibility = if (playerNotice.text.isNotBlank()) View.VISIBLE else View.GONE
        title.text = state.optString("title").ifEmpty { "YouTube на ПК" }
        currentVideoId=state.optString("videoId")
        trackOpening(state)
        covers.bind(nowPlayingCover, currentVideoId)
        stateText.visibility = if (stateText.text.isBlank()) View.GONE else View.VISIBLE
        val qualities=state.optJSONArray("qualities")
        if(choosingQuality&&visible){
            if(currentVideoId!=requestedVideo || state.has("accepted") && !state.optBoolean("accepted") ||
                state.optString("error").isNotEmpty() && !state.has("requestId")) choosingQuality=false
            else if(state.optString("qualityToken")==requestedToken&&qualities!=null&&qualities.length()>0){
                choosingQuality=false
                Hub.main.removeCallbacks(qualityTimeout)
                val options=(0 until minOf(qualities.length(),20)).mapNotNull{qualities.optJSONObject(it)}
                val video=currentVideoId
                android.app.AlertDialog.Builder(act).setTitle("Качество текущего видео").setItems(options.map{it.optString("label")}.toTypedArray()){_,index->
                    if(currentVideoId!=video){Hub.toast("Видео изменилось. Откройте список заново");return@setItems}
                    command("quality.set","value",options[index].optString("value"))
                }.setNegativeButton("Отмена",null).show()
            }
        }
        renderControls()
        renderResults(state, tab)
        connectionState()
        root.post { covers.schedule() }
    }

    private fun renderControls() {
        scheduleSettle()
        val state = feedback.snapshot
        val ad = state.optBoolean("adPlaying")
        val ready = videoAvailable && openingRequest.isEmpty() && state.optBoolean("playerReady", true)
        val supported = ready && !ad
        liked = feedback.bool("liked")
        likeButton.text = if(liked) "Убрать лайк" else "Поставить лайк"
        likeButton.isEnabled = state.optBoolean("likeSupported") && supported && !feedback.busy("liked")
        qualityButton.isEnabled = state.optBoolean("qualitySupported") && supported && !choosingQuality
        val height = state.optInt("renderedHeight")
        qualityInfo.text = when {
            ad -> "Идёт реклама. Перемотка, качество и оценки будут доступны после неё."
            !ready -> "Жду загрузки плеера…"
            choosingQuality -> "Получаю варианты качества…"
            !state.has("qualitySupported") && !state.has("likeSupported") -> "Для качества и оценок обновите расширение браузера"
            height > 0 -> "Текущее качество · ${height}p"
            else -> ""
        }
        qualityInfo.visibility = if (qualityInfo.text.isBlank()) View.GONE else View.VISIBLE
        live = YouTubeControls.isLive(state)
        muteSupported = state.has("muted") && videoAvailable
        val muted = feedback.bool("muted")
        mute.isEnabled = ready && muteSupported && !feedback.busy("muted")
        volume.isEnabled = ready
        speed.isEnabled = supported && !live
        previous.text = if (state.optBoolean("canPrevious",true)) "Назад" else "С начала"
        previous.isEnabled = supported && (state.optBoolean("canPrevious",true) || !live && state.optDouble("duration",0.0)>0)
        next.isEnabled = openingRequest.isEmpty() && (queueActive || ready && state.optBoolean("canNext",true))
        captions.isEnabled = supported && state.optBoolean("canCaption",true) && !feedback.busy("captionsOn")
        theater.isEnabled = ready && state.optBoolean("canTheater",true) && !feedback.busy("theaterOn")
        fullscreen.isEnabled = ready && state.optBoolean("canFullscreen",true) && !feedback.busy("fullscreenOn")
        fullscreen.text = if (feedback.bool("fullscreenOn")) "Выйти из режима" else "На весь экран"
        for ((control, field) in listOf(captions to "captionsOn", theater to "theaterOn")) {
            val enabled = feedback.bool(field)
            control.setTextColor(if (enabled) T.accent else T.text)
            control.isSelected = enabled
            if (android.os.Build.VERSION.SDK_INT >= 30 && state.has(field)) {
                control.stateDescription = if (enabled) "Включено" else "Выключено"
            }
        }
        listOf(previous,next,captions,theater,fullscreen,qualityButton,likeButton,speed).forEach {
            it.alpha = if(it.isEnabled) 1f else 0.53f
        }
        mute.alpha = if (muteSupported) 1f else 0.45f
        mute.setImageResource(if (muted) R.drawable.ic_mute else R.drawable.ic_volume)
        mute.contentDescription = if (muted) "Включить звук YouTube" else "Выключить звук YouTube"
        val paused = feedback.bool("paused", true)
        playPause.isEnabled = ready && !feedback.busy("paused")
        playPause.alpha = if (playPause.isEnabled) 1f else 0.65f
        playPause.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        playPause.contentDescription = if (paused) "Воспроизвести" else "Пауза"
        rate = feedback.number("rate",1.0).takeIf { it.isFinite() && it > 0 } ?: 1.0
        speed.text = act.getString(R.string.youtube_speed, speedLabel(rate))
        if (!draggingVolume) {
            val value = feedback.number("volume",-1.0).toInt()
            volume.progress = value.coerceIn(0,100)
            volumeText.text = if (value >= 0) act.getString(R.string.youtube_volume, volume.progress) else "—"
        }
        duration = state.optDouble("duration", 0.0).toInt().coerceIn(0, Int.MAX_VALUE - 10)
        position = feedback.number("position").toInt().coerceIn(0,duration)
        val canSeek = !live && supported && duration > 0
        scrubber.isEnabled = canSeek
        scrubber.visibility = if(canSeek) View.VISIBLE else View.GONE
        backward.isEnabled = canSeek
        forward.isEnabled = canSeek
        backward.alpha = if (canSeek) 1f else 0.45f
        forward.alpha = backward.alpha
        if (!dragging) {
            scrubber.max = duration
            scrubber.progress = position
            val progress = if (live) act.getString(R.string.youtube_live) else if (canSeek) playbackTime(position) else ""
            played.text = listOf(progress, if (muted) "Без звука" else "").filter { it.isNotBlank() }.joinToString(" · ")
            played.visibility = if (played.text.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun renderResults(state: JSONObject, tab: Boolean) {
        val results = state.optJSONArray("results")
        if (!tab || results == null) {
            items.removeAllViews()
            resultKey = ""
            return
        }
        val nextKey = results.toString() + queueAvailable
        val reply = state.optString("requestId")
        val failure = if (!state.optBoolean("accepted", true)) state.optString("error")
            else state.optString("searchError", state.optString("error"))
        val response = state.optString("searchToken")
        val searching = searchId.isNotEmpty()
        if (searching && reply == searchId && !state.optBoolean("accepted", true)) {
            endSearch(failure.ifBlank { "ПК не принял запрос. Проверьте связь с YouTube." })
            return
        }
        // Older PCs have no searchToken. Ignore their enqueue response with stale results.
        val legacyReply = !state.has("searchToken") && reply.isEmpty() &&
            (nextKey != beforeSearch || failure != searchError || lastStateAt - searchStarted >= 5800)
        if (searching && response != searchId && !legacyReply) return
        if (nextKey != resultKey) {
            resultKey = nextKey
            items.removeAllViews()
            val ids = mutableSetOf<String>()
            for (index in 0 until minOf(results.length(), 24)) {
                val result = results.optJSONObject(index) ?: continue
                val id = result.optString("id")
                if (!YouTubeCovers.validId.matches(id) || !ids.add(id)) continue
                val name = result.optString("title").ifBlank { "Видео YouTube" }
                val card = card(act, 12)
                val details = hbox(act)
                val image = ImageView(act)
                val width = if (compact) 104 else 136
                details.addView(image, lp(act.dp(width), act.dp(width * 9 / 16), r = 12, ctx = act))
                details.addView(vbox(act).apply {
                    addView(tv(act, name, 15f, T.text, true))
                    val caption = listOf(result.optString("channel"), result.optString("lengthText"))
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    if (caption.isNotEmpty()) addView(muted(act,caption,13f), lp(t=4,ctx=act))
                }, lp(0, weight = 1f))
                card.addView(details)
                val play = { command("play", "id", id) }
                if (queueAvailable) {
                    val actions = hbox(act)
                    actions.addView(btn(act,"Смотреть"){play()},lp(0,weight=1f,r=6,ctx=act))
                    actions.addView(btn(act,"В очередь",3){
                        queueCommand("add",JSONObject().put("id",id).put("title",name).put("channel",result.optString("channel")))
                    },lp(0,weight=1f))
                    card.addView(actions, lp(t=10,ctx=act))
                }
                card.setOnClickListener { play() }
                items.addView(card, lp(t = 8, ctx = act))
                covers.bind(image, id)
            }
        }
        if (searching) endSearch(when {
            failure.isNotBlank() -> failure
            items.childCount == 0 -> "Ничего не найдено. Попробуйте другой запрос."
            else -> ""
        })
    }
}
