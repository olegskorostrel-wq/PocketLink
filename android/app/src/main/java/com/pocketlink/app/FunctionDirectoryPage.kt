package com.pocketlink.app

import android.view.View
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale

/** Search opens a page. In particular it never executes an immediate power action. */
class FunctionDirectoryPage(act: MainActivity) : Page(act) {
    private class Entry(val name: String, val hint: String, val aliases: String, val icon: Int,
                        val module: String? = null, val id: String? = null, val open: () -> Unit)

    private fun route(id: String, terms: String, title: String? = null): Entry {
        val item = Destinations.all.first { it.id == id }
        return Entry(title ?: item.title, item.detail, item.title + " " + terms, item.icon, item.module, id) {
            Destinations.open(act, id)
        }
    }

    private fun setting(title: String, description: String, terms: String, group: String, icon: Int = R.drawable.ic_settings) =
        Entry(title,description,terms,icon) { act.openUtility(DevicePage(act,group)) }

    private val entries = listOf(
        route("automation","сценарии когда если тогда иначе уведомления расписание"),
        route("profiles","игровой ночной набор действий оформление громкость"),
        Entry("Моя главная","Избранное, порядок и размер карточек","переместить компактные",R.drawable.ic_home) {
            act.openUtility(DashboardEditorPage(act))
        },
        Entry("Доступ через интернет","Подключение вне дома","удаленно посредник relay wss vpn сеть",R.drawable.ic_device) {
            act.openUtility(RelaySettingsPage(act))
        },
        Entry("Модули и главная","Выбор возможностей и разрешений","плагины включить отключить скрыть карточки порядок менеджер",R.drawable.ic_tune) {
            act.openUtility(ModulesPage(act))
        },
        route("macros","цепочки последовательности кнопки паузы","Мои макросы"),
        route("remote","курсор выделение перетаскивание пульт","Тачпад и мышь"),
        route("keyboard","ввод текст клавиши"),
        route("media","громкость звук пауза воспроизведение"),
        route("presenter","слайды показ вперед назад powerpoint"),
        route("screen","трансляция монитор полный экран","Экран компьютера на телефоне"),
        route("tablet","планшет монитор расширение рабочего стола windows usb wifi superdisplay камера"),
        route("mirror","скрапи скраппи usb wifi adb демонстрация управление горячая клавиша","Экран телефона на компьютере"),
        route("files","папки отправка загрузка скачать","Файлы и передача"),
        route("transfers","передач прогресс продолжить пауза файлы докачка отмена"),
        route("nearby","рядом shareit qr wifi файлы без интернета","Передача между телефонами"),
        route("clipboard","копировать вставить текст clipboard"),
        route("draft","буфер сохраненный текст запись редактор заметка"),
        route("youtube","ютуб видео ролики обложки браузер firefox очередь","YouTube — поиск и пульт"),
        route("audio","устройство воспроизведения переключить аудиовыход наушники монитор динамики колонки громкость","Звук и устройства воспроизведения"),
        route("desktop","температура память процессор яркость","Окна и состояние ПК"),
        route("shortcuts","макрос кнопка горячие клавиши комбинации","Команды и сочетания клавиш"),
        route("apps","приложения запуск поиск","Программы на ПК"),
        route("processes","диспетчер задач завершить pid идентификатор"),
        route("power","выключить включить сон блокировка перезагрузка wake on lan","Питание компьютера"),
        route("shutdown.timer","выключить через время минут час расписание отменить питание после завершения передачи файлов","Таймер выключения ПК"),
        Entry("Сервер включения ПК","Пробуждение через домашний сервер","помощник hp debian wake on lan интернет включить выключенный компьютер",R.drawable.ic_wake) {
            act.openUtility(WakeHelperPage(act))
        },
        route("camera","камера discord дискорд вебка","Телефон как веб-камера"),
        route("microphone","голос звук запись discord дискорд","Телефон как микрофон"),
        route("bluetooth","блютуз джойстик кнопки курки","Bluetooth-пульт и геймпад"),
        route("notifications","оповещения отвечать закрыть","Уведомления телефона"),
        route("communications","смс сообщения принимать набрать контакты"),
        route("gallery","фотографии снимки скачать изображения"),
        setting("Подключение компьютера","Сопряжение, QR-код и поиск в сети","vpn исправить ошибка новый пк","Подключить новый ПК",R.drawable.ic_device),
        setting("Разрешения Android","Доступы и работа в фоне","уведомления камера доступ разрешить","Разрешения Android"),
        setting("Обмен с телефоном","Автоподключение и отправка буфера","синхронизация","Обмен с телефоном",R.drawable.ic_copy),
        setting("Настройки пульта и экрана","Тачпад, кнопки громкости и качество","чувствительность движение у края курсор прокрутка экран трансляция","Пульт и экран",R.drawable.ic_tune),
        setting("Темы и оформление","Цвета и вид приложения","светлая темная фиолетовая кастомизация","Оформление",R.drawable.ic_tune),
        Entry("Обновления приложения","Проверить и установить новую версию","версия github скачать apk",R.drawable.ic_download) {
            act.openUtility(UpdatesPage(act))
        }
    )

    private val separators = Regex("[^\\p{L}\\p{Nd}]+")
    private fun fold(text: String) = text.lowercase(Locale.ROOT).replace('ё','е')
        .replace("wi-fi","wifi").replace("wi‑fi","wifi").replace("wi fi","wifi")
        .replace(separators," ").trim()
    private val index = entries.associateWith { fold("${it.name} ${it.hint} ${it.aliases}") }
    private val list = vbox(act)
    private val results = ScrollView(act).apply { addView(list) }
    private val heading = pageHeading(act,"Все функции")
    private val search = ShortcutSearch(act, act.resources.configuration.let {
        if (it.screenWidthDp / it.fontScale < 390) "Найти функцию" else "Найти функцию: звук, файлы, экран…"
    }) { render(true) }
    private var shown = false
    private var displayed: List<Entry>? = null
    private val columns = act.resources.configuration.let { if (it.screenWidthDp / it.fontScale >= 660) 2 else 1 }
    override val root: View = vbox(act,12).apply {
        addView(heading)
        addView(search.view)
        addView(results,lp(h=0,weight=1f))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val typing = insets.isVisible(WindowInsetsCompat.Type.ime()) && search.editing()
            heading.visibility = if (typing) View.GONE else View.VISIBLE
            insets
        }
    }

    override fun onShow() {
        shown = true
        heading.visibility = View.VISIBLE
        render(false)
    }

    override fun onHide() {
        shown = false
        search.hideKeyboard()
    }

    override fun onHub(ev: String, data: Any?) {
        if (shown && ev in setOf("config","state","modules")) render(false)
    }

    private fun row(item: Entry): View {
        val row = actionRow(act,item.name,item.hint) {
            if (shown && item in displayed.orEmpty() && (item.module == null || Modules.available(act,item.module))) {
                search.hideKeyboard()
                item.open()
            }
        }
        row.addView(dashboardIcon(act,item.icon),0,lp(act.dp(22),act.dp(22),r=12,ctx=act))
        return row
    }

    private fun render(reset: Boolean) {
        if (!shown) return
        val terms = fold(search.text).split(' ').filter(String::isNotEmpty)
        val video = Modules.available(act,"youtube")
        val matches = entries.filter { item ->
            if (item.module != null && !Modules.available(act,item.module)) return@filter false
            val extra = if (video && item.id == "shutdown.timer") " видео ролик youtube ютуб очередь" else ""
            val text = index.getValue(item) + extra
            terms.all { it in text }
        }.sortedBy { item -> if (terms.all { it in fold(item.name) }) 0 else 1 }
        if (reset) results.scrollTo(0,0)
        if (matches == displayed) return
        displayed = matches
        list.removeAllViews()
        if (matches.isEmpty()) {
            list.addView(muted(act,"Ничего не найдено. Попробуйте другое слово или проверьте, включён ли модуль."),lp(t=12,ctx=act))
            list.addView(btn(act,"Менеджер модулей") { search.hideKeyboard();act.openUtility(ModulesPage(act)) },lp(t=10,ctx=act))
        } else if (columns == 1) {
            for (item in matches) list.addView(row(item),lp(t=8,ctx=act))
        } else {
            for (pair in matches.chunked(2)) list.addView(hbox(act).apply {
                addView(row(pair[0]),lp(0,weight=1f,r=4,ctx=act))
                addView(pair.getOrNull(1)?.let(::row) ?: View(act),lp(0,weight=1f,l=4,ctx=act))
            },lp(t=8,ctx=act))
        }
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
            statusText.text = statusText.context.getString(R.string.mirror_timeout)
            root.post{(root as ScrollView).smoothScrollTo(0,0)}
        }
    }
    private fun command(type:String) {
        if(Hub.state!=Hub.State.ONLINE){statusText.text=statusText.context.getString(R.string.mirror_offline);return}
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
        if(ev=="state"&&Hub.state!=Hub.State.ONLINE){waiting=false;Hub.main.removeCallbacks(timeout);statusText.text=statusText.context.getString(R.string.mirror_disconnected);return}
        if(ev!="json"||data !is org.json.JSONObject)return
        if(data.optString("t")=="mirror.state"){
            if(waiting&&data.optBoolean("statusOnly"))return
            val text=data.optString("message")
            if(text.isBlank())return
            waiting=false;Hub.main.removeCallbacks(timeout);statusText.text=text
            root.post{(root as ScrollView).smoothScrollTo(0,0)}
        }else if(data.optString("t")=="denied"&&data.optString("what") in listOf("commands","mirror")){
            waiting=false;Hub.main.removeCallbacks(timeout)
            statusText.text=statusText.context.getString(R.string.mirror_denied)
        }
    }
}
