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
    private val items = vbox(act)
    private var visible = false
    private var resultKey = ""
    private val thumbnails = mutableMapOf<String, ImageView>()
    private var duration = 0
    private var position = 0
    private val scrubber = SeekBar(act)
    private var dragging = false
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
    private val qualityTimeout=Runnable{if(choosingQuality){choosingQuality=false;qualityInfo.text="YouTube не вернул список качества. Обновите вкладку и повторите действие"}}
    private val qualityInfo=muted(act,"")
    private val qualityButton=btn(act,"Качество видео"){choosingQuality=true;requestedRevision=qualityRevision;requestedVideo=currentVideoId;requestedToken=java.util.UUID.randomUUID().toString();command("quality.get","queryToken",requestedToken);Hub.main.removeCallbacks(qualityTimeout);Hub.main.postDelayed(qualityTimeout,12000)}.apply{isEnabled=false}
    private val likeButton=btn(act,"Нравится"){command("like.set","enabled",!liked)}.apply{isEnabled=false}
    private val queueItems = vbox(act)
    private val queueStatus = muted(act, "")
    private val queueAuto = android.widget.Switch(act).apply { text="Следующее видео автоматически"; setTextColor(T.text) }
    private var queueAvailable=false
    private var queueActive=false
    private var changingQueue=false
    private var queueKey=""
    private lateinit var queueCard:android.widget.LinearLayout
    private val refresh = object : Runnable {
        override fun run() {
            if (!visible) return
            if (Hub.state == Hub.State.ONLINE) Hub.send("youtube.get")
            Hub.main.postDelayed(this, 3000)
        }
    }
    private val offline=emptyState(act,"YouTube на компьютере","Подключите ПК, затем откройте YouTube в браузере с расширением PocketLink.","Подключить ПК"){act.showDevices()}
    private lateinit var contentBody:android.widget.LinearLayout
    private fun connectionState(){
        val online=Hub.state==Hub.State.ONLINE
        offline.visibility=if(online)View.GONE else View.VISIBLE
        if(::contentBody.isInitialized)for(i in 0 until contentBody.childCount){val child=contentBody.getChildAt(i);if(child!==offline&&i>0)child.visibility=if(online)View.VISIBLE else View.GONE}
        if(::queueCard.isInitialized)queueCard.visibility=if(online&&queueAvailable)View.VISIBLE else View.GONE
    }

    override val root: View = ScrollView(act).apply {
        val body = vbox(act, 12)
        contentBody=body
        body.addView(pageHeading(act, "YouTube"))
        body.addView(offline)
        val player = card(act, 16)
        player.addView(title)
        player.addView(stateText, lp(t = 4, b = 12, ctx = act))
        val query = input(act, "Найти видео").apply { setSingleLine() }
        val search = hbox(act)
        search.addView(query, lp(0, weight = 1f, r = 8, ctx = act))
        search.addView(btn(act, "Найти", 1) { command("search", "query", query.text.toString().trim()) }, lp(-2))
        body.addView(search, lp(b = 12, ctx = act))
        val playback = hbox(act)
        playback.addView(btn(act, "−10 с") { command("seek", "value", maxOf(0, position - 10)) }, lp(0, weight = 1f, r = 4, ctx = act))
        playback.addView(btn(act, "▶ / Ⅱ") { command("toggle") }, lp(0, weight = 1f))
        playback.addView(btn(act, "+10 с") { command("seek", "value", minOf(duration, position + 10)) }, lp(0, weight = 1f))
        spaceButtons(playback)
        player.addView(playback, lp(t = 8, ctx = act))
        scrubber.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                command("seek", "value", bar.progress)
                dragging = false
            }
        })
        player.addView(scrubber, lp(t = 8, ctx = act))
        val compact=act.resources.configuration.fontScale>=1.2f||act.resources.configuration.screenWidthDp<360
        val buttons = listOf("Субтитры" to {command("captions")},"Театр" to {command("theater")},"Далее" to {command("next")})
        player.addView(buttonRows(buttons,if(compact)2 else 3),lp(t=8,ctx=act))
        val extra=hbox(act)
        extra.addView(btn(act,"Назад"){command("previous")},lp(0,weight=1f,r=6,ctx=act))
        extra.addView(btn(act,"Без звука"){command("mute")},lp(0,weight=1f,ctx=act))
        player.addView(extra,lp(t=8,ctx=act))
        val advanced=if(compact)vbox(act)else hbox(act)
        advanced.addView(qualityButton,if(compact)lp(t=4,b=4,ctx=act)else lp(0,weight=1f,r=6,ctx=act))
        advanced.addView(likeButton,if(compact)lp(t=4,b=4,ctx=act)else lp(0,weight=1f,ctx=act))
        player.addView(advanced,lp(t=8,ctx=act))
        player.addView(qualityInfo,lp(t=4,ctx=act))
        player.addView(btn(act,"Обновить состояние"){Hub.send("youtube.get")},lp(t=8,ctx=act))
        player.addView(btn(act, "На весь экран ПК", 3) { command("fullscreen") }, lp(t = 8, ctx = act))
        player.addView(buttonRows(listOf(0.5,1.0,1.5,2.0).map{rate->rate.toString()+"×" to {command("rate","value",rate)}},if(compact)2 else 4),lp(t=8,ctx=act))
        player.addView(tv(act, "Громкость YouTube", 14f), lp(t = 14, ctx = act))
        player.addView(SeekBar(act).apply {
            max = 100
            progress = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) { command("volume", "value", bar.progress) }
            })
        })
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
        body.addView(sectionTitle(act, "Результаты поиска"))
        body.addView(items)
        addView(body)
    }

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

    private fun command(action: String, key: String? = null, value: Any? = null) {
        if(action=="next"&&queueAvailable&&queueActive){queueCommand("next");return}
        if (Hub.state != Hub.State.ONLINE) { Hub.toast("Нет связи с ПК"); return }
        if (!extensionAvailable) {
            stateText.text = "Расширение браузера не подключено. Запусти браузер на ПК и проверь подключение расширения PocketLink"
            Hub.toast("Расширение PocketLink не подключено к ПК")
            Hub.send("youtube.get"); return
        }
        if (action != "search" && !videoAvailable) {
            Hub.toast("Открой вкладку YouTube на ПК или сначала найди видео"); return
        }
        if(action=="search"&&value?.toString().isNullOrBlank()){Hub.toast("Введите название видео");return}
        if(action=="mute"&&!muteSupported){Hub.toast("Для этой кнопки обновите PocketLink на ПК и расширение браузера");return}
        val message = JSONObject().put("t", "youtube.cmd").put("action", action)
        if(action=="like.set"||action=="quality.set")message.put("videoId",currentVideoId)
        if (key != null) message.put(key, value)
        Hub.send(message)
    }

    private fun queueCommand(action:String,details:JSONObject=JSONObject()) {
        if(Hub.state!=Hub.State.ONLINE){Hub.toast("Нет связи с ПК");return}
        if(!queueAvailable){Hub.toast("Для очереди нужна новая версия PocketLink на ПК");return}
        if(action in listOf("start","next")&&!extensionAvailable){Hub.toast("Подключите расширение браузера и откройте YouTube на ПК");return}
        val message=JSONObject(details.toString()).put("t","youtube.cmd").put("action","queue.$action")
        Hub.send(message)
    }
    private fun renderQueue(queue:JSONObject?) {
        queueAvailable=queue!=null
        queueActive=queue?.optString("active").orEmpty().isNotEmpty()
        queueCard.visibility=if(queueAvailable)View.VISIBLE else View.GONE
        if(queue==null){queueKey="";return}
        changingQueue=true
        queueAuto.isChecked=queue.optBoolean("auto")
        queueAuto.isEnabled=queue.optBoolean("autoplaySupported")
        changingQueue=false
        queueStatus.text=queue.optString("message")+if(!queue.optBoolean("autoplaySupported"))"\nДля автоперехода нужно новое расширение. Ручной запуск и список работают с прежним." else ""
        val key=queue.optJSONArray("items").toString()+queue.optString("active")
        if(key==queueKey)return
        queueKey=key;queueItems.removeAllViews()
        val list=queue.optJSONArray("items")?:return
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

    override fun onShow() { visible = true; extensionAvailable = false; videoAvailable = false; queueAvailable=false;queueCard.visibility=View.GONE;connectionState(); Hub.main.removeCallbacks(refresh); refresh.run() }
    override fun onHide() { visible = false; choosingQuality=false;Hub.main.removeCallbacks(qualityTimeout);Hub.main.removeCallbacks(refresh) }

    override fun onHub(ev: String, data: Any?) {
        if(ev=="state"&&visible){connectionState();if(Hub.state!=Hub.State.ONLINE){extensionAvailable=false;videoAvailable=false}}
        if (!visible || ev != "json") return
        val state = data as? JSONObject ?: return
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
        videoAvailable = state.optBoolean("connected")
        extensionAvailable = state.optBoolean("extensionConnected", videoAvailable)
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
        qualityInfo.text=if(!state.has("qualitySupported")&&videoAvailable)"Для качества и оценок обновите расширение браузера"else if(height>0)"Изображение сейчас: ${height}p"else""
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
        live=state.optBoolean("live")
        muteSupported=state.has("muted")&&state.optBoolean("connected")
        scrubber.isEnabled=!live && state.optBoolean("connected")
        if(live)stateText.text="В ПРЯМОМ ЭФИРЕ · "+stateText.text
        duration = state.optDouble("duration", 0.0).toInt().coerceAtLeast(0)
        position = state.optDouble("position", 0.0).toInt().coerceAtLeast(0)
        if (!dragging) { scrubber.max = duration; scrubber.progress = position }
        val results = state.optJSONArray("results") ?: return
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
            Hub.main.postDelayed({ if (visible && image.tag == "placeholder" && resultKey == nextKey) Hub.work.execute {
                var connection: HttpsURLConnection? = null
                try {
                    connection = URL("https://i.ytimg.com/vi/$id/mqdefault.jpg").openConnection() as HttpsURLConnection
                    connection.connectTimeout = 4000
                    connection.readTimeout = 4000
                    connection.instanceFollowRedirects = false
                    val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) }
                    Hub.main.post { if (resultKey == nextKey && bitmap!=null) showThumbnail(image,bitmap) }
                } catch (_: Exception) {
                } finally { connection?.disconnect() }
            } }, 6500)
        }
    }
    private fun showThumbnail(image:ImageView,bitmap:android.graphics.Bitmap){
        image.tag="loaded";image.imageTintList=null;image.setPadding(0,0,0,0);image.scaleType=ImageView.ScaleType.CENTER_CROP;image.setImageBitmap(bitmap)
    }
}
