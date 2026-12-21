# Телефон как веб-камера PocketLink

[English](#english)

Эта инструкция относится к Windows 1.14.26 и Android 1.16.28. Для видеосвязи в домашней сети не нужны сервер, USB-отладка, scrcpy или OBS.

## Первое подключение

1. Установите APK поверх текущего PocketLink. На ПК завершите предыдущий клиент через трей, распакуйте весь Windows ZIP в новую папку и запустите `PocketLink.exe` под прежней учётной записью. Не удаляйте данные приложений.
2. Подключите телефон к ПК в домашней сети. Если вы ещё не создавали пару, откройте на ПК **Устройства → Подключить телефон** и отсканируйте QR-код в PocketLink на Android.
3. Включите модуль **Веб-камера** на обоих устройствах. Если его нет среди функций Android, откройте **Модули → Менеджер модулей**. На ПК проверьте разрешение камеры именно для этого телефона.
4. На ПК откройте **Веб-камера → Установить компонент камеры**. Подтвердите установку и перезапустите программу видеосвязи. Уже работающую камеру Windows 11 переустанавливать не требуется.
5. На телефоне откройте **Модули → Веб-камера**. Нажмите значок с ползунками, выберите **Качество → Чёткий** и нужный объектив. Нажмите **Использовать как веб-камеру** и разрешите съёмку.
6. Дождитесь кадра. На ПК нажмите **Показать видео** для проверки. В программе видеосвязи выберите **PocketLink Camera**. Микрофон выбирается отдельно.

## Качество и совместимость

- В домашней сети режим **Чёткий** запрашивает 1920 × 1080 до 30 кадров/с. **Сбалансированный** запрашивает 1280 × 720 до 30 кадров/с. Если телефон не отдаёт выбранное разрешение, PocketLink показывает фактическое после запуска. Для ровного движения при слабой сети начните с 720p. Поставьте телефон горизонтально для широкого кадра.
- На телефоне **Отправка** показывает частоту и объём переданных JPEG. **Приём на ПК** показывает частоту принятых кадров. Программа видеосвязи может дополнительно снизить качество. При передаче через интернет действуют отдельные ограничения.
- В Windows 10 x64 от версии 2004 камера работает в настольных программах с поддержкой DirectShow. В полном архиве есть `Camera10/PocketLink.Camera10Setup.exe` для 32- и 64-битных программ. Приложения, которые ищут камеры только через другие интерфейсы, могут её не увидеть. Для удаления откройте **Веб-камера → Обслуживание камеры → Удалить камеру из Windows**.
- В Windows 11 используется системная виртуальная камера. Для её компонента требуется .NET 8 Desktop Runtime x64. Камера создаётся по запросу и остаётся доступной до остановки на ПК, отключения модуля или выхода из клиента.

## Если видео пропадает после сворачивания

Дождитесь видео на Android и только потом перейдите в другое приложение. Передачу можно остановить из уведомления PocketLink. Для проверки настроек нажмите **Веб-камера → значок с ползунками → Работа в фоне → Разрешения Android**. Проверьте показ уведомлений и строку **Работа в фоне без ограничений**. Ограничения производителя могут дополнительно находиться в настройках батареи телефона.

Если в PocketLink на ПК видны видео и частота, а в программе звонка устройства нет, перезапустите программу и повторно выберите камеру. Если на ПК нет кадров, проверьте связь, доступ к камере и не открыло ли её другое приложение на телефоне. После остановки, отзыва доступа или потери соединения запустите камеру вручную. Пустое устройство в списке не означает, что телефон продолжает снимать.

## English

Install the Android APK over the existing installation. Exit the old Windows client from the tray, extract the full archive into a new folder and run `PocketLink.exe` under the same Windows account. Pair over the home network if needed. Enable **Веб-камера** on both devices and allow camera access for that specific phone.

1. In the Windows client open **Веб-камера → Установить компонент камеры**. Confirm and restart your calling application.
2. On Android open **Модули → Веб-камера**. Use the sliders icon and choose **Качество → Чёткий** for up to 1080p at 30 fps. For slower networks choose **Сбалансированный** for up to 720p at 30 fps.
3. Choose the lens, tap **Использовать как веб-камеру**, allow capture and wait for video. On Windows choose **Показать видео** to check it. Select **PocketLink Camera** in your calling app. Audio input is separate.

Windows 10 x64 build 19041 or newer uses a DirectShow source for 32-bit and 64-bit desktop programs. Applications that only support other capture interfaces may not list it. On Windows 11 the Media Foundation component uses .NET 8 Desktop Runtime x64.

Wait for the first frame before leaving the Android app. Stop transmission from the notification. If necessary, check **Работа в фоне → Разрешения Android** in the webcam settings and review battery restrictions. A listed camera can show black while the phone is idle. After a disconnect, permission revocation or stop, explicitly start capture again on the phone.
