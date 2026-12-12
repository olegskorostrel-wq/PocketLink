package com.pocketlink.app

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ScrollView

/** Searchable navigation catalogue. Entries open the function; they never execute power commands. */
class FunctionDirectoryPage(act: MainActivity) : Page(act) {
    private data class Entry(val name: String, val aliases: String, val open: () -> Unit)
    private fun tools(mode: Int) { act.openUtility(ToolsPage(act).apply { openSection(mode) }) }
    private val entries = listOf(
        Entry("Автоматизации", "сценарии когда если тогда иначе уведомления расписание", {Modules.open(act,"automation")}),
        Entry("Профили ПК", "игровой ночной набор действий оформление громкость", {Modules.open(act,"profiles")}),
        Entry("Моя главная", "избранное порядок компактные карточки", {act.openUtility(DashboardEditorPage(act))}),
        Entry("Доступ через интернет","вне дома удаленно посредник relay wss vpn сеть",{act.openUtility(RelaySettingsPage(act))}),
        Entry("Модули и главная", "плагины включить отключить скрыть карточки порядок", {act.openUtility(ModulesPage(act))}),
        Entry("Мои макросы", "цепочки последовательности кнопки паузы", {act.openUtility(MacroPage(act))}),
        Entry("Тачпад и мышь", "курсор выделение перетаскивание пульт", { act.openUtility(RemotePage(act)) }),
        Entry("Клавиатура", "ввод текст клавиши", { act.openUtility(RemotePage(act).apply { openSection(0) }) }),
        Entry("Мультимедиа", "громкость звук пауза воспроизведение", { act.openUtility(RemotePage(act).apply { openSection(1) }) }),
        Entry("Презентации", "слайды показ вперед назад powerpoint", { act.openUtility(RemotePage(act).apply { openSection(2) }) }),
        Entry("Экран компьютера на телефоне", "трансляция монитор полный экран", { act.openUtility(ScreenPage(act)) }),
        Entry("Экран телефона на компьютере", "scrcpy скрапи usb wifi демонстрация управление", { act.openUtility(MirrorHelpPage(act)) }),
        Entry("Файлы и передача", "папки отправка загрузка скачать", { act.openUtility(FilesPage(act)) }),
        Entry("Передача между телефонами", "рядом shareit qr wifi файлы без интернета", { Modules.open(act,"nearby") }),
        Entry("Буфер обмена", "копировать вставить текст clipboard", { act.openUtility(HomePage(act, true)) }),
        Entry("YouTube — поиск и пульт", "ютуб видео ролики обложки браузер", { act.openUtility(YouTubePage(act)) }),
        Entry("Звук и устройства воспроизведения", "устройство воспроизведения переключить аудиовыход микшер наушники монитор динамики колонки громкость", { act.openUtility(MixerPage(act)) }),
        Entry("Окна и состояние ПК", "температура память процессор яркость", { act.openUtility(DesktopPage(act)) }),
        Entry("Команды и сочетания клавиш", "макрос кнопка горячие клавиши", { tools(0) }),
        Entry("Программы на ПК", "приложения запуск поиск", { tools(1) }),
        Entry("Процессы", "диспетчер задач завершить", { tools(2) }),
        Entry("Питание компьютера", "выключить включить сон блокировка перезагрузка wake on lan", { tools(3) }),
        Entry("Таймер выключения ПК","выключить через время минут час расписание отменить питание",{act.openUtility(PowerTimerPage(act))}),
        Entry("Сервер включения ПК", "помощник hp debian wake on lan интернет включить выключенный компьютер", { act.openUtility(WakeHelperPage(act)) }),
        Entry("Телефон как веб-камера", "камера discord дискорд вебка", { act.openUtility(WebcamPage(act)) }),
        Entry("Телефон как микрофон", "голос звук запись", { act.openUtility(MicrophonePage(act)) }),
        Entry("Bluetooth-пульт и геймпад", "блютуз джойстик кнопки курки", { act.openUtility(BluetoothPage(act)) }),
        Entry("Подключение компьютера", "сопряжение qr сеть vpn исправить ошибка", { act.openUtility(DevicePage(act, "Подключить новый ПК")) }),
        Entry("Разрешения Android", "уведомления камера доступ разрешить", { act.openUtility(DevicePage(act, "Разрешения Android")) }),
        Entry("Обмен с телефоном", "синхронизация sms звонки фото автоподключение", { act.openUtility(DevicePage(act, "Обмен с телефоном")) }),
        Entry("Настройки пульта и экрана", "тачпад чувствительность прокрутка качество кнопки громкости", { act.openUtility(DevicePage(act, "Пульт и экран")) }),
        Entry("Темы и оформление", "цвет светлая темная фиолетовая кастомизация", { act.openUtility(DevicePage(act, "Оформление")) }),
        Entry("Обновления приложения", "версия github скачать apk", { act.openUtility(UpdatesPage(act)) })
    )
    private val list = vbox(act, 0)
    private val search = input(act, "Найти функцию: звук, файлы, экран…")
    override val root: View = vbox(act,12).apply {
        addView(pageHeading(act,"Все функции")); addView(search)
        addView(ScrollView(act).apply { addView(list) },lp(h=0,weight=1f))
    }
    init {
        search.addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){ render(s.toString()) }
            override fun afterTextChanged(s:Editable?){}
        }); render("")
    }
    private fun render(query:String) {
        list.removeAllViews()
        val terms=query.lowercase().trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val moduleNames=mapOf("Профили ПК" to "profiles","Автоматизации" to "automation","Мои макросы" to "automation","YouTube — поиск и пульт" to "youtube","Окна и состояние ПК" to "desktop","Программы на ПК" to "apps","Процессы" to "apps","Экран телефона на компьютере" to "mirror","Телефон как веб-камера" to "camera","Телефон как микрофон" to "microphone","Bluetooth-пульт и геймпад" to "bluetooth")
        val matches=entries.filter { item -> (moduleNames[item.name]?.let{Modules.enabled(act,it)}!=false)&&terms.all { (item.name+" "+item.aliases).lowercase().contains(it) } }
        matches.forEach { item -> list.addView(actionRow(act,item.name,"Открыть") { item.open() },lp(t=8,ctx=act)) }
        if(matches.isEmpty())list.addView(muted(act,"Ничего не найдено. Попробуйте другое слово."))
    }
}

class MirrorHelpPage(act:MainActivity):Page(act) {
    private val statusText = tv(act,"Нажмите запуск. Если что-то помешает подключению, причина и шаги появятся здесь.",14f).apply {
        setTextIsSelectable(true);accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var shown = false
    private var waiting = false
    private val timeout = Runnable {
        if (shown && waiting) {
            waiting = false
            statusText.text = "ПК не прислал результат за 30 секунд.\nЭто ещё не означает, что scrcpy завершился. Проверьте PocketLink и журнал scrcpy на ПК, затем нажмите «Проверить и исправить на ПК»."
            root.post{(root as ScrollView).smoothScrollTo(0,0)}
        }
    }
    private fun command(type:String) {
        if(Hub.state!=Hub.State.ONLINE){statusText.text="Нет связи с PocketLink на ПК. Сначала подключите компьютер в разделе устройств. Для трансляции дополнительно нужно USB- или Wi-Fi-подключение ADB.";return}
        if(waiting){Hub.toast("Дождитесь ответа ПК");return}
        waiting=true
        statusText.text=if(type=="mirror.repair")"Проверяю ADB на ПК… Разрешения телефона автоматически не меняются."else"Проверяю подключение телефона и запускаю scrcpy…"
        Hub.main.removeCallbacks(timeout);Hub.main.postDelayed(timeout,30000)
        Hub.send(type)
    }
    override val root:View=ScrollView(act).apply { addView(vbox(act,12).apply {
        addView(pageHeading(act,"Экран телефона на ПК"))
        addView(card(act,14).apply { addView(tv(act,"Состояние и помощь",16f,T.text,true));addView(statusText,lp(t=8,ctx=act)) },lp(b=12,ctx=act))
        addView(btn(act,"Запустить экран и управление",1){ command("mirror.quick") })
        addView(btn(act,"Проверить и исправить на ПК") { command("mirror.repair") },lp(t=8,ctx=act))
        addView(btn(act,"Открыть настройки разработчика телефона") {
            runCatching { act.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                .onFailure { Hub.toast("Настройки → О телефоне → нажмите номер сборки 7 раз, затем откройте параметры разработчика") }
        },lp(t=8,ctx=act))
        addView(muted(act,"USB: в параметрах разработчика включите отладку по USB, подключите кабель с передачей данных, разблокируйте телефон и подтвердите доступ ПК. По Wi-Fi: на Android 11+ включите беспроводную отладку, затем выполните сопряжение в разделе «Экран телефона» на ПК. Обычного подключения к Wi-Fi недостаточно."),lp(t=12,ctx=act))
    }) }
    override fun onShow(){shown=true;if(Hub.state==Hub.State.ONLINE)Hub.send("mirror.status")}
    override fun onHide(){shown=false;waiting=false;Hub.main.removeCallbacks(timeout)}
    override fun onHub(ev:String,data:Any?) {
        if(!shown)return
        if(ev=="state"&&Hub.state!=Hub.State.ONLINE){waiting=false;Hub.main.removeCallbacks(timeout);statusText.text="Связь с PocketLink на ПК потеряна. Восстановите подключение в разделе устройств. Это не подтверждает остановку уже открытого scrcpy.";return}
        if(ev!="json"||data !is org.json.JSONObject)return
        if(data.optString("t")=="mirror.state"){
            if(waiting&&data.optBoolean("statusOnly"))return
            val text=data.optString("message")
            if(text.isBlank())return
            waiting=false;Hub.main.removeCallbacks(timeout);statusText.text=text
            root.post{(root as ScrollView).smoothScrollTo(0,0)}
        }else if(data.optString("t")=="denied"&&data.optString("what") in listOf("commands","mirror")){
            waiting=false;Hub.main.removeCallbacks(timeout)
            statusText.text="ПК запретил эту функцию.\nВ PocketLink на компьютере проверьте модуль «Экран телефона» и разрешение команд для этого телефона. Отладку Android это разрешение не заменяет."
        }
    }
}
