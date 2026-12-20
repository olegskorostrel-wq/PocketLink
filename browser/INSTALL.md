# PocketLink YouTube · Firefox 1.5.1 · Chrome / Yandex 1.5.3

[Русская инструкция с подключением](../docs/USER-GUIDE.md#browser) · [English setup guide](../docs/USER-GUIDE.en.md#browser)

## Установка

Для Firefox используйте подписанный XPI 1.5.1. Исходники расширения в репозитории и пакет Chrome и Яндекс Браузера имеют версию 1.5.3. В ней пульт отдаёт приоритет активному ролику со звуком, а страница плейлиста без выбранного видео больше не перехватывает управление. Чтобы выбрать конкретное видео, закрепите его вкладку в расширении.

1. **Firefox 142+** — скачайте [подписанное Mozilla дополнение](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.25-preview/PocketLink-Firefox.xpi). Нажмите **Ctrl+Shift+A → шестерёнка → Установить дополнение из файла**. Выберите XPI и подтвердите. Для постоянной установки не используйте режим временной отладки.
2. **Chrome 120+ и совместимые версии Яндекс Браузера** — скачайте [архив](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.25-preview/PocketLink-Chrome-Yandex.zip). Извлеките всё в постоянную папку, откройте страницу расширений, включите режим разработчика и загрузите папку с `manifest.json` как распакованное расширение.
3. В Windows включите YouTube и откройте **Настройки → YouTube в браузере → Подключить расширение**. В настройках дополнения откройте **Подключение к ПК**. Сверьте порт, перетащите ключ в поле и нажмите **Сохранить и подключить**. Используйте тот же компьютер и нужный профиль браузера.
4. Обновите обычную вкладку YouTube, проверьте соединение и на телефоне выберите **Управление → YouTube**. В приватных окнах пульт недоступен. Если браузер требует действие пользователя для запуска видео или полноэкранного режима, выполните его на ПК.

Настройки хранятся в профиле. Устанавливайте подписанный XPI поверх старого. Если автоматические обновления Firefox включены, расширение с настроенным адресом обновлений проверяет GitHub. Для распакованного расширения закройте вкладку настроек, замените файлы в той же папке и нажмите круговую стрелку на карточке PocketLink YouTube. Сверьте номер версии и обновите вкладку YouTube. [Инструкция со снимками](../docs/USER-GUIDE.md#browser). [Обработка данных](../browser/privacy.html).

## Setup

Use the signed 1.5.1 XPI for Firefox. The extension source and the Chrome and Yandex package are at 1.5.3. This version prefers an active video with sound and skips playlist pages with no selected video. Pin a tab in the extension to control a specific player.

1. **Firefox 142+** — get the [Mozilla-signed add-on](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.25-preview/PocketLink-Firefox.xpi). Use **Ctrl+Shift+A → gear → Install Add-on From File**. Pick the XPI and confirm. This installs permanently without temporary debugging.
2. **Chrome 120+ and compatible Yandex Browser versions** — get the [ZIP](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.25-preview/PocketLink-Chrome-Yandex.zip). Extract to a permanent folder. Open the extensions page, enable Developer mode and load the folder with `manifest.json` as an unpacked extension.
3. Enable YouTube in PocketLink Windows and go to **Settings → YouTube in browser → Connect extension (Настройки → YouTube в браузере → Подключить расширение)**. In the extension options open **Подключение к ПК**. Match the port, drag the key into the field and select **Сохранить и подключить**. Use the same computer and the intended browser profile.
4. Reload a regular YouTube tab and test the connection. In Android open **Control → YouTube (Управление → YouTube)**. Private tabs are excluded. Your browser may require starting playback or entering full screen on the PC.

Settings stay in the browser profile. Install a signed XPI over the old version. With Firefox auto-updates enabled, builds with an update URL check GitHub for updates. For an unpacked extension, close the options tab, replace the files in the original directory and click the circular arrow on the PocketLink YouTube card. Check the version and reload the YouTube tab. [Illustrated steps](../docs/USER-GUIDE.en.md#browser). The connection key stays in local browser storage and is used with the local Windows app. Video information, player state and search results reach your paired phone through PocketLink. Searches use YouTube in your current browser. [Data disclosure in Russian](../browser/privacy.html).
