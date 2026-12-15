# PocketLink

**Русский** · [English](README.en.md) · [Руководство](docs/USER-GUIDE.md) · [Свой сервер](docs/SELF-HOSTING.md) · [Wake-on-LAN](docs/WAKE-ON-LAN.md) · [Все выпуски](https://github.com/olegskorostrel-wq/PocketLink/releases)

Управляйте компьютером с Android, смотрите экран, передавайте файлы между устройствами, используйте телефон как камеру и микрофон. Дома достаточно общей сети. Для доступа через мобильный интернет можно развернуть свой сервер. Для обмена между двумя телефонами компьютер не нужен.

**[Скачать APK](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.17-preview/PocketLink.apk)** · **[Скачать для Windows](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.17-preview/PocketLink-Windows.zip)** · [Все компоненты и версии](#download) · [Как подключить телефон](docs/USER-GUIDE.md#start)

**Новое в Android 1.16.17** · [Задержите палец у края тачпада](docs/USER-GUIDE.md#edge-motion), чтобы курсор продолжил движение. Отрывать палец и начинать новый жест больше не нужно.

<p>
<img src="docs/images/home.png" width="29%" alt="Главная PocketLink">
<img src="docs/images/control.png" width="29%" alt="Пульт, экран и питание компьютера">
<img src="docs/images/modules.png" width="29%" alt="Управление дополнительными возможностями">
</p>

<a id="download"></a>
## Скачать PocketLink

Для первого подключения скачайте **два верхних файла** из раздела **Assets** в [выпуске Android 1.16.17](https://github.com/olegskorostrel-wq/PocketLink/releases/tag/v1.16.17-preview). Если уже установлена [Windows 1.14.12](https://github.com/olegskorostrel-wq/PocketLink/releases/tag/windows-v1.14.12), достаточно обновить APK. Остальные компоненты устанавливайте по необходимости.

| Скачать | Для чего нужен файл |
| --- | --- |
| **[Android 1.16.17 · APK](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.17-preview/PocketLink.apk)** | Android 10 и новее. Тестовый канал GitHub, код версии 48 |
| **[Windows 1.14.12 · ZIP](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.17-preview/PocketLink-Windows.zip)** | Windows 10/11 x64. Извлеките всё и запустите `PocketLink.exe` |
| [Firefox 1.5.1 · XPI](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.17-preview/PocketLink-Firefox.xpi) | Постоянное расширение YouTube с подписью Mozilla, Firefox 142+ |
| [Chrome и Яндекс Браузер 1.5.1 · ZIP](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.17-preview/PocketLink-Chrome-Yandex.zip) | Распакованное расширение для Chrome 120+ и совместимых версий Яндекс Браузера |
| [PocketLink Camera 1.1](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.17-preview/PocketLink-Camera-1.1-component.zip) | Компонент виртуальной камеры Windows 11. Сначала попробуйте установку в приложении |
| [Свой сервер и инструкции · ZIP](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.17-preview/PocketLink-Wake-Helper-1.0.0-sources.zip) | Relay 1.3.1, Wake Helper 1.0.0, примеры служб и оба языка документации |
| [Контрольные суммы SHA-256](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.17-preview/SHA256SUMS.txt) | Отдельная строка для каждого из шести файлов |

Для проверки загрузки в PowerShell откройте папку с файлом. Подставьте имя скачанного файла и сравните результат с одноимённой строкой списка и хешем актива GitHub.

```powershell
Get-FileHash -Algorithm SHA256 -LiteralPath .\PocketLink-Windows.zip
```

Если хеш не совпал, остановитесь. При обновлении Android устанавливайте APK поверх приложения, сохраняя данные. Стандартные архивы GitHub **Source code** содержат исходники. Для запуска Windows скачайте именно **PocketLink-Windows.zip**. В публичной части проекта находятся Android, расширения и серверные инструменты. Клиент Windows распространяется в готовом виде.

После распаковки архива сервера откройте **PocketLink.ru.html** или **PocketLink.en.html**. Руководства с иллюстрациями работают офлайн. Для скачивания программ, пакетов Linux и обновлений нужен интернет. Офлайн-руководства описывают версию 1.16.16. Новый жест показан в [актуальной инструкции](docs/USER-GUIDE.md#edge-motion).

## Первое подключение

1. Подключите телефон и ПК к одной домашней сети. ПК может быть соединён с роутером кабелем. Откройте обе программы, выберите нужные функции или пропустите мастер.
2. В Windows выберите **Устройства → Подключить телефон**. На Android нажмите карточку ПК → **Подключить новый ПК → Сканировать QR с ПК**.
3. Проверьте имя и подтвердите запрос на ПК. Откройте пульт на Android и попробуйте переместить курсор в пустом Блокноте.

[Пошаговое подключение со снимками и ручным вводом](docs/USER-GUIDE.md#start) · [Не удаётся подключиться](docs/USER-GUIDE.md#help)

## Что вы хотите сделать

| Задача | Открыть раздел |
| --- | --- |
| Сохранить второй ПК, ограничить доступ, поменять главную | [Устройства](docs/USER-GUIDE.md#devices) · [Модули и оформление](docs/USER-GUIDE.md#home) |
| Нажимать кнопки, вводить текст, смотреть экран ПК | [Пульт и экран](docs/USER-GUIDE.md#control) |
| Перенести файлы или скопировать текст | [ПК и телефон](docs/USER-GUIDE.md#files) · [Два Android](docs/USER-GUIDE.md#nearby) |
| Получать уведомления, работать с SMS или вывести экран Android | [Обмен с телефоном](docs/USER-GUIDE.md#phone) · [scrcpy](docs/USER-GUIDE.md#mirror) |
| Выбрать телефон в Discord | [Камера, микрофон и VB-CABLE](docs/USER-GUIDE.md#av) |
| Подключить YouTube и выключить ПК после ролика | [Расширение](docs/USER-GUIDE.md#browser) · [Таймеры и питание](docs/USER-GUIDE.md#power) |
| Управлять программами и запускать сценарии | [Программы и профили](docs/USER-GUIDE.md#apps) · [Автоматизация](docs/USER-GUIDE.md#automation) |
| Управлять ПК через мобильную сеть | [Развернуть Relay](docs/SELF-HOSTING.md) · [Подключить клиентов](docs/USER-GUIDE.md#away) |
| Разбудить спящий компьютер из другой сети | [Установить помощник дома](docs/WAKE-ON-LAN.md) |
| Обновить версию или сообщить об ошибке | [Обновление](docs/USER-GUIDE.md#updates) · [Диагностика](docs/USER-GUIDE.md#help) · [Issues](https://github.com/olegskorostrel-wq/PocketLink/issues) |

**Берегите доступ.** Подтверждайте только свои устройства. Для управления через интернет не открывайте порт приложения Windows на роутере. В сообщениях об ошибке скрывайте QR-коды, адреса, ключи, уведомления и личные файлы. Снимки в инструкции сделаны с тестовыми данными.
