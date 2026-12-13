package com.pocketlink.app

import android.graphics.BitmapFactory
import android.view.View
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.SeekBar
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

class YouTubePage(act: MainActivity) : Page(act) {
    private val title = tv(act, "YouTube на ПК", 17f, T.text, true)
    private val stateText = muted(act, "Подключаю расширение…")
    private val resultsHeading = sectionTitle(act, "Результаты поиска")
    private val items = vbox(act)
    private var visible = false
    private var resultKey = ""
    private val thumbnails = mutableMapOf<String, ImageView>()
    private var duration = 0
    private var position = 0
    private val scrubber = SeekBar(act)
    private var dragging = false
    private var draggingVolume = false
    private var seekTarget = ""
    private var volumeTarget = ""
    private var rate = 1.0
    private val played = muted(act, "")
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
    private var qualityRevision=0
    private var requestedRevision=0
    private var requestedVideo=""
    private var requestedToken=""
    private val qualityTimeout=Runnable{if(choosingQuality){choosingQuality=false;qualityInfo.text=qualityInfo.context.getString(R.string.youtube_quality_timeout)}}
    private val qualityInfo=muted(act,"")
    private val qualityButton=btn(act,"Качество видео"){choosingQuality=true;requestedRevision=qualityRevision;requestedVideo=currentVideoId;requestedToken=java.util.UUID.randomUUID().toString();command("quality.get","queryToken",requestedToken);Hub.main.removeCallbacks(qualityTimeout);Hub.main.postDelayed(qualityTimeout,12000)}.apply{isEnabled=false}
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
    private var requestRefused = false
    private fun accessDenied() = requestRefused || !Hub.remoteModuleEnabled("youtube") ||
        (Hub.allow.has("youtube") && !Hub.can("youtube"))
    private fun canRequest() = visible && Hub.state == Hub.State.ONLINE && !accessDenied()
    private val refresh = object : Runnable {
        override fun run() {
            if (!canRequest()) return
            Hub.send("youtube.get")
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
    private val player = card(act, 16)
    private lateinit var contentBody:android.widget.LinearLayout
    private fun connectionState(){
        val connected = Hub.state == Hub.State.ONLINE
        val online = connected && !accessDenied()
        if (!::contentBody.isInitialized) return
        for (i in 1 until contentBody.childCount) {
            val child = contentBody.getChildAt(i)
            val show = when (child) {
                offline -> !connected
                accessPrompt -> connected && !online
                extensionPrompt -> online && !extensionAvailable
                openVideo -> online && extensionAvailable && !videoAvailable
                resultsHeading -> online && extensionAvailable && items.childCount > 0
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
        body.addView(pageHeading(act, "YouTube"))
        body.addView(offline)
        body.addView(accessPrompt)
        body.addView(extensionPrompt, lp(b=12,ctx=act))
        player.addView(title)
        player.addView(stateText, lp(t = 4, b = 12, ctx = act))
        val query = input(act, "Найти видео").apply {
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
        search.addView(btn(act, "Найти", 1) { submitSearch(query.text.toString()) }, lp(-2))
        body.addView(search, lp(b = 12, ctx = act))
        body.addView(openVideo, lp(b=12,ctx=act))
        val playback = hbox(act)
        playback.addView(backward, lp(0, weight = 1f))
        playback.addView(playPause, lp(act.dp(48), act.dp(48), l = 8, r = 8, ctx = act))
        playback.addView(forward, lp(0, weight = 1f))
        player.addView(playback)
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
        player.addView(scrubber, lp(h=act.dp(44), t=4, ctx=act))
        played.gravity = android.view.Gravity.CENTER
        player.addView(played)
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
        player.addView(sound, lp(t=6, ctx=act))
        val compact=act.resources.configuration.run { fontScale >= 1.2f || screenWidthDp < 390 }
        val controls = listOf("Назад" to {command("previous")}, "Далее" to {command("next")},
            "Субтитры" to {command("captions")}, "Театр" to {command("theater")})
        player.addView(buttonRows(controls,2),lp(t=10,ctx=act))
        val modes = hbox(act)
        modes.addView(speed,lp(0,weight=1f,r=6,ctx=act))
        modes.addView(btn(act, "На весь экран", 3) { command("fullscreen") },lp(0,weight=1f))
        player.addView(modes,lp(t=6,ctx=act))
        val advanced=if(compact)vbox(act)else hbox(act)
        advanced.addView(qualityButton,if(compact)lp(t=4,b=4,ctx=act)else lp(0,weight=1f,r=6,ctx=act))
        advanced.addView(likeButton,if(compact)lp(t=4,b=4,ctx=act)else lp(0,weight=1f,ctx=act))
        player.addView(advanced,lp(t=8,ctx=act))
        player.addView(qualityInfo,lp(t=4,ctx=act))
        player.addView(btn(act,"Обновить состояние",3){ if (canRequest()) Hub.send("youtube.get") },lp(t=8,ctx=act))
        body.addView(player)
        queueCard=card(act,16).apply {
            visibility=View.GONE
            addView(tv(act,"Очередь YouTube",16f,T.text,true))
            addView(queueStatus,lp(t=6,b=8,ctx=act))
            val actions=hbox(act)
            actions.addView(btn(act,"Запустить",1){queueCommand("start")},lp(0,weight=1f,r=6,ctx=act))
            actions.addView(btn(act,"Пауза очереди"){queueCommand("stop")},lp(0,weight=1f,ctx=act))
            addView(actions)
            addView(queueAuto,lp(t=8,ctx=act))
            queueAuto.setOnCheckedChangeListener { _,checked -> if(!changingQueue)queueCommand("auto",JSONObject().put("enabled",checked)) }
            addView(queueItems,lp(t=8,ctx=act))
            addView(btn(act,"Очистить очередь",3){android.app.AlertDialog.Builder(act).setTitle("Очистить очередь?").setMessage("Текущий ролик в браузере продолжит воспроизводиться.").setPositiveButton("Очистить"){_,_->queueCommand("clear")}.setNegativeButton("Отмена",null).show()},lp(t=8,ctx=act))
        }
        body.addView(queueCard,lp(t=12,ctx=act))
        body.addView(resultsHeading)
        body.addView(items)
        addView(body)
    }

    private fun speedLabel(value: Double) = value.toString().removeSuffix(".0").replace('.', ',') + "×"
    private fun elapsed(seconds: Int): String {
        val minutes = seconds / 60
        val prefix = if (minutes >= 60) "${minutes / 60}:" + (minutes % 60).toString().padStart(2, '0') else minutes.toString()
        return "$prefix:" + (seconds % 60).toString().padStart(2, '0')
    }
    private fun playbackTime(at: Int) = elapsed(at) + " / " + elapsed(duration)

    private fun spaceButtons(row: android.widget.LinearLayout) {
        for (i in 0 until row.childCount - 1) (row.getChildAt(i).layoutParams as android.widget.LinearLayout.LayoutParams).rightMargin = act.dp(6)
    }
    private fun buttonRows(entries:List<Pair<String,()->Unit>>,columns:Int):android.widget.LinearLayout=vbox(act).apply{
        entries.chunked(columns).forEachIndexed{index,chunk->
            val row=hbox(act).apply { gravity=android.view.Gravity.TOP }
            chunk.forEach{(label,action)->row.addView(btn(act,label){action()},lp(0,weight=1f))}
            spaceButtons(row);addView(row,lp(t=if(index==0)0 else 6,ctx=act))
        }
    }

    private fun submitSearch(query: String) {
        if (query.isBlank()) { Hub.toast("Введите название видео"); return }
        act.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(root.windowToken, 0)
        command("search", "query", query.trim())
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
        if(action=="mute"&&!muteSupported){Hub.toast("Для этой кнопки обновите PocketLink на ПК и расширение браузера");return}
        val message = JSONObject().put("t", "youtube.cmd").put("action", action)
        if(action=="like.set"||action=="quality.set")message.put("videoId",currentVideoId)
        if (key != null) message.put(key, value)
        Hub.send(message)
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
        queueCard.visibility=if(queueAvailable)View.VISIBLE else View.GONE
        if(queue==null){queueKey="";return}
        changingQueue=true
        queueAuto.isChecked=queue.optBoolean("auto")
        queueAuto.isEnabled=queue.optBoolean("autoplaySupported")
        changingQueue=false
        hasQueueMessage = queue.optString("message").isNotBlank()
        queueStatus.text=if (queue.optBoolean("autoplaySupported")) queue.optString("message")
            else act.getString(R.string.youtube_queue_legacy, queue.optString("message"))
        val list = queue.optJSONArray("items") ?: org.json.JSONArray()
        val key=list.toString()+queue.optString("active")
        if(key==queueKey)return
        queueKey=key;queueItems.removeAllViews()
        if(list.length()==0)queueItems.addView(muted(act,"Добавляйте ролики из результатов поиска кнопкой «В очередь»."))
        for(i in 0 until minOf(100,list.length())){
            val item=list.optJSONObject(i)?:continue
            val itemKey=item.optString("key")
            val row=hbox(act)
            val name=item.optString("title").ifBlank { item.optString("id") }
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
        choosingQuality = false
        currentVideoId = ""
        dragging = false
        draggingVolume = false
        Hub.main.removeCallbacks(qualityTimeout)
        thumbnails.clear()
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
            val image = thumbnails[state.optString("id")] ?: return
            val encoded = state.optString("data")
            if (encoded.isNotEmpty() && encoded.length <= 280000) Hub.work.execute {
                runCatching {
                    val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    if (options.outWidth !in 1..2048 || options.outHeight !in 1..2048) return@runCatching
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    Hub.main.post { if (thumbnails[state.optString("id")] === image && bitmap!=null) showThumbnail(image,bitmap) }
                }
            }
            return
        }
        if (state.optString("t") != "youtube.state") return
        renderQueue(state.optJSONObject("queue"))
        val tab = state.optBoolean("connected")
        extensionAvailable = state.optBoolean("extensionConnected", tab)
        videoAvailable = tab && (!state.has("videoId") || state.optString("videoId").isNotBlank() ||
            state.optDouble("duration", 0.0) > 0.0 || state.optBoolean("live"))
        if (!videoAvailable) {
            choosingQuality = false
            Hub.main.removeCallbacks(qualityTimeout)
        }
        connectionState()
        openVideo.text = state.optString("error").ifEmpty { "Найдите видео выше или откройте его на компьютере." }
        stateText.text = state.optString("error").ifEmpty {
            if (state.optBoolean("connected")) state.optString("channel") else "Подключи расширение PocketLink в браузере на ПК"
        }
        title.text = state.optString("title").ifEmpty { "YouTube на ПК" }
        currentVideoId=state.optString("videoId")
        liked=state.optBoolean("liked")
        likeButton.text=if(liked)"Убрать лайк"else"Поставить лайк"
        likeButton.isEnabled=state.optBoolean("likeSupported")&&videoAvailable
        qualityButton.isEnabled=state.optBoolean("qualitySupported")&&videoAvailable
        val height=state.optInt("renderedHeight")
        qualityInfo.text=if(!qualityButton.isEnabled && !likeButton.isEnabled && videoAvailable)"Для качества и оценок обновите расширение браузера"else if(height>0)"Изображение сейчас: ${height}p"else""
        val qualities=state.optJSONArray("qualities")
        qualityRevision=state.optInt("qualityRevision")
        if(choosingQuality&&visible){
            if(state.optString("error").isNotEmpty()||currentVideoId!=requestedVideo)choosingQuality=false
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
        live = state.optBoolean("live")
        muteSupported = state.has("muted") && videoAvailable
        val muted = state.optBoolean("muted")
        mute.isEnabled = muteSupported
        mute.alpha = if (muteSupported) 1f else 0.45f
        mute.setImageResource(if (muted) R.drawable.ic_mute else R.drawable.ic_volume)
        mute.contentDescription = if (muted) "Включить звук YouTube" else "Выключить звук YouTube"
        val paused = state.optBoolean("paused",true)
        playPause.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        playPause.contentDescription = if (paused) "Воспроизвести" else "Пауза"
        rate = state.optDouble("rate",1.0).takeIf { it.isFinite() && it > 0 } ?: 1.0
        speed.text = act.getString(R.string.youtube_speed, speedLabel(rate))
        if (!draggingVolume) {
            val value = state.optInt("volume",-1)
            volume.progress = value.coerceIn(0,100)
            volumeText.text = if (value >= 0) act.getString(R.string.youtube_volume, volume.progress) else "—"
        }
        duration = state.optDouble("duration", 0.0).toInt().coerceIn(0, Int.MAX_VALUE - 10)
        position = state.optDouble("position", 0.0).toInt().coerceIn(0,duration)
        val canSeek = !live && videoAvailable && duration > 0
        scrubber.isEnabled = canSeek
        scrubber.visibility = if(canSeek) View.VISIBLE else View.GONE
        backward.isEnabled = canSeek
        forward.isEnabled = canSeek
        backward.alpha = if (canSeek) 1f else 0.45f
        forward.alpha = backward.alpha
        if (!dragging) {
            scrubber.max = duration
            scrubber.progress = position
            val progress = if (live) "Прямой эфир" else if (canSeek) playbackTime(position) else ""
            played.text = listOf(progress, if (muted) "Без звука" else "").filter { it.isNotBlank() }.joinToString(" · ")
            played.visibility = if (played.text.isEmpty()) View.GONE else View.VISIBLE
        }
        val results = state.optJSONArray("results")
        if (!tab || results == null) {
            resultsHeading.visibility = View.GONE
            thumbnails.clear()
            items.removeAllViews()
            resultKey = ""
            return
        }
        val nextKey = results.toString()+queueAvailable
        if (resultKey == nextKey) return
        resultKey = nextKey
        items.removeAllViews()
        thumbnails.clear()
        for (index in 0 until minOf(results.length(), 24)) {
            val result = results.optJSONObject(index) ?: continue
            val id = result.optString("id")
            if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) continue
            val card = card(act, 10)
            val image = ImageView(act).apply {
                scaleType=ImageView.ScaleType.CENTER_INSIDE
                setImageResource(R.drawable.ic_play)
                imageTintList=android.content.res.ColorStateList.valueOf(T.muted)
                setPadding(act.dp(60),act.dp(60),act.dp(60),act.dp(60))
                setBackgroundColor(T.panel2);contentDescription="Обложка видео";tag="placeholder"
            }
            card.addView(image, lp(h = act.dp(170)))
            card.addView(tv(act, result.optString("title"), 15f, T.text, true))
            card.addView(muted(act, result.optString("channel"), 12f))
            if(queueAvailable)card.addView(btn(act,"В очередь",3){queueCommand("add",JSONObject().put("id",id).put("title",result.optString("title")).put("channel",result.optString("channel")))},lp(t=8,ctx=act))
            card.setOnClickListener { command("play", "id", id) }
            items.addView(card, lp(t = 8, ctx = act))
            thumbnails[id] = image
            Hub.send("youtube.thumb", "id" to id)
            Hub.main.postDelayed({ if (canRequest() && image.tag == "placeholder" && thumbnails[id] === image) Hub.work.execute {
                var connection: HttpsURLConnection? = null
                try {
                    connection = URL("https://i.ytimg.com/vi/$id/mqdefault.jpg").openConnection() as HttpsURLConnection
                    connection.connectTimeout = 4000
                    connection.readTimeout = 4000
                    connection.instanceFollowRedirects = false
                    val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) }
                    Hub.main.post { if (canRequest() && thumbnails[id] === image && image.tag == "placeholder" && bitmap!=null) showThumbnail(image,bitmap) }
                } catch (_: Exception) {
                } finally { connection?.disconnect() }
            } }, 6500)
        }
        resultsHeading.visibility = if (items.childCount > 0 && extensionAvailable) View.VISIBLE else View.GONE
    }
    private fun showThumbnail(image:ImageView,bitmap:android.graphics.Bitmap){
        image.tag="loaded";image.imageTintList=null;image.setPadding(0,0,0,0);image.scaleType=ImageView.ScaleType.CENTER_CROP;image.setImageBitmap(bitmap)
    }
}
