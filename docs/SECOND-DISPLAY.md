# Планшет как второй монитор

**Предварительная версия** · Android 1.16.28 (56) · Windows x64 1.14.26
[English](#english) · [Как увидеть себя](#как-увидеть-себя) · [Камера во время работы](#видеозвонок-на-втором-экране) · [Общая инструкция](USER-GUIDE.md#tablet)

«Второй экран» добавляет место для окон справа или слева от обычных мониторов. Например, на планшет можно перенести чат, а на ПК оставить игру. Если нужна копия уже открытого экрана, выберите «Просмотр экрана ПК». Для просмотра достаточно прежнего сопряжения и разрешения на экран.

Модуль выключен по умолчанию. Сейчас он рассчитан на один выделенный виртуальный дисплей и один планшет в локальной сети или по кабелю. Первый запуск на физическом планшете с драйвером ещё предстоит проверить. Для связи через интернет используйте обычную трансляцию.

![Настройки подключения планшета к компьютеру на тестовом устройстве](images/second-display-setup.png)

## Первый запуск

1. Установите [обе части PocketLink](../README.md#download). Сохраните имеющиеся профили и не удаляйте прежнее приложение с Android. На Windows распакуйте весь архив, включая папку `scrcpy`. Не запускайте две копии PocketLink одновременно.
2. Подключите планшет к той же домашней сети, что и ПК. Сам ПК может работать по Ethernet. Если ПК ещё не сохранён на планшете, в Windows откройте **Устройства → Подключить устройство**. Если уже подключён телефон, нажмите **Подключить другое устройство**. На планшете нажмите на статус подключения вверху, затем **Подключить новый ПК → Сканировать QR с ПК**. Код действует пять минут и подходит для одного сопряжения. Если адресов несколько, выберите на ПК адрес домашней сети. При необходимости раскройте **Подключить вручную** и введите адрес и полный код на планшете. Оба устройства останутся подключёнными. Выбор получателя в **Устройства → Куда отправлять с ПК** нужен для действий с компьютера. Если после обновления со старой версии Android ждёт подключения, нажмите на имя ПК в разделе «Мои компьютеры». Камеру и экран нужно включить отдельно.
3. Откройте **Модули → Менеджер модулей** на Android, включите **Второй экран**. В Windows включите этот же модуль в списке модулей и откройте **Инструменты → Второй экран**.
4. Если Windows не видит виртуальный дисплей, выберите **Страница драйвера**. Модулю нужен [Virtual Display Driver 26.12.3](https://github.com/VirtualDrivers/Virtual-Display-Driver/releases/tag/26.12.3), он устанавливается отдельно. Для x64 авторы предлагают Virtual Driver Control. В его разделе **Dashboard** выберите **Display driver lifecycle → Download & install**, проверьте источник и издателя, дождитесь **Driver online**. [Инструкция разработчика](https://github.com/VirtualDrivers/Virtual-Display-Driver#quick-start). При ошибке подписи остановитесь. Оставьте Secure Boot и проверку подписей включёнными.
5. Оставьте **один** виртуальный дисплей. Если виртуальный экран уже занят другой программой, не меняйте её настройки и не резервируйте этот экран. В параметрах дисплея Windows оставьте физический монитор основным. Если включено дублирование, выберите расширение.
6. В PocketLink на ПК нажмите **Проверить**. Перенесите открытые окна с виртуального дисплея на обычные экраны. Выберите **Выделить для планшета** или **Выделить монитор**. Виртуальный экран отключится до начала сеанса. В блоке **Разрешить доступ** включите только свой планшет. Для картинки нужен разрешённый просмотр экрана, для касаний и набора текста дополнительно включите мышь и клавиатуру. Учитываются общие разрешения ПК и разрешения устройства.

## Два направления показа

**Android на ПК** открывается по **Ctrl + Alt + M**. Эта команда показывает на компьютере экран устройства с отладкой по USB. [Настройка клавиш и выбор из двух устройств](PHONE-MIRROR.md#быстрый-вызов-по-usb).

**ПК на планшете** запускается в модуле «Второй экран». Телефон при этом может оставаться подключённым к компьютеру и управлять им.

## Каждый сеанс

- **По Wi-Fi** откройте на планшете **Модули → Второй экран**. Проверьте имя подключённого ПК. Для этого варианта отладка USB не нужна.
- **По USB** сначала выполните сопряжение по сети. Подключите разблокированный планшет кабелем с передачей данных. Включите отладку по USB в параметрах разработчика и подтвердите запрос только своего компьютера. В PocketLink на ПК нажмите **Подготовить USB**. При нескольких кабелях выберите **Планшет для второго экрана** и снова нажмите **Подготовить USB**. На планшете выберите **Подключиться по USB** и при необходимости укажите сопряжённый ПК. Дождитесь метки **USB**. Сетевой режим ADB не требуется.
- Начните с **1080p** и **30** кадров/с. Выберите край, за который будете перемещать окна, и нажмите **Расширить рабочий стол**. Перетащите тестовое окно за край крайнего монитора. Если текст мелкий, откройте параметры дисплея Windows, выберите именно виртуальный экран и подберите масштаб.
- Для родного соотношения сторон попробуйте **Авто**, для более плавной картинки выберите **60**. В режиме «Авто» клиент запрашивает до 2560 × 1600 или 1600 × 2560. Драйвер может предложить другой размер. Изображение сохраняет пропорции, поэтому у краёв иногда остаются поля.
- Коснитесь кнопки с тремя точками. Её можно перетащить к другому краю. В панели доступны клавиатура, **Касания и перо**, **Мышь**, **Только просмотр** и сведения о передаче с фактическим разрешением. Нажмите на поле Windows перед вводом текста. Если Android показывает подсказку о полноэкранном режиме, закройте её один раз.
- **Завершение**. Закройте клавиатуру, затем нажмите «Назад» на планшете или **Остановить** на ПК. Перенесите важные окна на основные экраны перед завершением. При работе по кабелю можно выбрать **Вернуться к обычной связи**, затем закрыть канал USB на ПК. Отключите отладку, когда она больше не нужна.

## Видеозвонок на втором экране

Телефон или планшет может показывать отдельный рабочий стол и передавать на тот же ПК видео с фронтальной камеры. Можно переместить окно звонка на планшет и продолжать работать с мышью, клавиатурой, касаниями и пером.

1. Включите **Веб-камера** в модулях Android и PocketLink для Windows. На ПК установите компонент **PocketLink Camera** из раздела веб-камеры. Разрешите передачу камеры в настройках ПК и в разрешениях сопряжённого устройства. Компонент камеры и драйвер второго дисплея устанавливаются отдельно.
2. Запустите **Второй экран**. Нажмите на три точки у края дисплея, затем на значок видеокамеры. Проверьте имя ПК, нажмите **Включить** и разрешите PocketLink использовать камеру. Без этого действия второй экран сам её не запускает.
3. В Discord или другом приложении для звонков на ПК выберите **PocketLink Camera**. Микрофон подключается отдельно. Проверить кадр можно прямо в PocketLink.
4. Чтобы выключить только видео с камеры, нажмите **зелёную кнопку с камерой**. Она остаётся у края экрана при сворачивании панели, а при наборе текста перемещается к кнопке **Enter**. Таймер на месте кнопки означает, что запуск ещё можно отменить.
5. В PocketLink для Windows откройте **Второй экран**. Когда ПК получает кадры, на карточке «Веб-камера» появится **Видео поступает**. **Остановить камеру** оставит рабочий стол на планшете. **Остановить экран** завершит сеанс монитора вместе с запущенной из него камерой.

### Как увидеть себя

- **На планшете** после запуска камеры появится небольшое окно с вашим изображением. Перетащите его за картинку, чтобы освободить нужную часть рабочего стола. Касание увеличивает окно, повторное возвращает прежний размер. Касания внутри окна остаются на планшете.
- **Скрыть картинку** можно кнопкой **−** в углу. При этом камера продолжает передавать видео. Чтобы вернуть изображение, раскройте панель с тремя точками и нажмите **Показать своё видео**. Во время ввода окно временно скрывается. **Зелёная кнопка с камерой** останавливает передачу.
- **На ПК** в разделе **Второй экран** или **Веб-камера** нажмите **Показать видео**. Кнопка доступна, когда Windows получает кадры от выбранного устройства. Закрыть окно можно крестиком или клавишей Esc. Чтобы прекратить передачу, нажмите кнопку остановки камеры.
- **Без второго монитора** откройте на планшете **Веб-камера → Передняя → Использовать как веб-камеру**. Картинка появится в этом разделе. Если доступна только одна камера, вместо переключателя видно её название. Виртуальный дисплей для этого не нужен.
- **Если камера уже работает**, запустите второй экран. В плавающем окне появится видео с выбранного объектива. Второй раз включать камеру не нужно. После закрытия монитора отдельно запущенная камера продолжит работать. Выключите её зелёной кнопкой или в разделе **Веб-камера**.

В **Сведениях о передаче** на планшете можно сравнить частоту показа рабочего стола и отправки видео на ПК. Это поможет подобрать качество для своей сети. Приложение для звонков может показывать меньше кадров. Если оба потока тормозят, попробуйте сначала 720p и 30 кадров/с для экрана, затем снизьте качество камеры в её разделе и запустите камеру снова.

Поворот меняет ориентацию картинки. Закрытие второго экрана, уход из приложения, сон устройства или потеря связи завершают передачу, запущенную с панели второго экрана.

Кнопка второго экрана всегда запрашивает фронтальную камеру. Выбор объектива в обычном разделе не меняется. Если фронтальная камера недоступна, задняя не включится автоматически. Для экономии трафика заранее откройте настройки **Веб-камеры** и снизьте качество. Если ПК или Android отказал в доступе, монитором можно пользоваться дальше.

## Если что-то пошло не так

| Симптом | Что проверить |
|---|---|
| На ПК нет QR-кода | Откройте «Устройства» и нажмите «Подключить устройство» или «Подключить другое устройство». Если новые сопряжения отключены, разрешите их в настройках только на время подключения. «Новый код» аннулирует предыдущий. |
| Камера включена, но окно не видно | Закройте клавиатуру, раскройте панель и нажмите «Показать своё видео». На ПК проверьте надпись «Видео поступает» и нажмите «Показать видео». Проверьте версии обоих приложений. |
| Нет значка видеокамеры | Нажмите три точки. Убедитесь, что модуль «Веб-камера» включён на обоих устройствах и доступен этому планшету на ПК. [Подключение камеры в Windows 10 и 11](CAMERA.md). |
| Нет кнопки запуска | Откройте «Второй экран» на ПК. Проверьте версию обеих сторон, выделенный монитор, доступ планшета, разрешение на просмотр и подключение по локальной сети или USB. |
| Только просмотр | В панели проверьте режим ввода. На ПК проверьте общую настройку и разрешения планшета на мышь и клавиатуру. Защищённые окна Windows могут не принять ввод. |
| Экран чёрный или связь прерывается | Начните с 720p и 30 кадров/с. Для проверки включите «Совместимость JPEG». Это запасной режим до 15 кадров/с, трафик может вырасти. |
| Пропал USB | Проверьте передачу данных и подтверждение отладки, нажмите «Проверить» и снова подготовьте USB. После разрыва показ возобновляется вручную. |
| Экран остался в Windows | Закончите сеанс на ПК. Если виртуальный экран всё ещё активен, выберите его в параметрах дисплея Windows и отключите. Не меняйте физические экраны. |
| Потерялось окно | Выберите его через Alt+Tab и переместите сочетанием Win+Shift+стрелка влево или вправо на доступный монитор. |

## English

**Preview** · Android 1.16.28 (56) · Windows x64 1.14.26

Second Display adds desktop space on one side of the PC. The in-app labels are currently in Russian. This preview has been exercised against a simulated Windows display. The Redmi Pad Pro front camera also worked with the installed Windows client over the local network. The real extended desktop driver and a live video call still need testing.

1. Update both apps, retain the existing profiles and extract the complete Windows ZIP. Pair once on the same home network. On Windows choose **Устройства → Подключить устройство** (or **Подключить другое устройство** if a phone is already connected). On Android tap the connection status and choose **Подключить новый ПК → Сканировать QR с ПК**. Each code works once and expires in five minutes. Choose **Подключить вручную** on the PC to enter the full code by hand. The phone and tablet can stay connected at the same time. Use **Устройства → Куда отправлять с ПК** to choose a destination. To resume an older paused connection, tap your saved PC in **Мои компьютеры**. Enable **Второй экран** in both module managers.
2. For extended desktop use one dedicated [Virtual Display Driver 26.12.3](https://github.com/VirtualDrivers/Virtual-Display-Driver/releases/tag/26.12.3) display. Follow the [vendor instructions](https://github.com/VirtualDrivers/Virtual-Display-Driver#quick-start). Keep the physical screen primary and use extended mode. Stop if Windows rejects the signature. Never disable signing checks or Secure Boot. The driver is separate from PocketLink.
3. On the PC select **Проверить**, move windows off the virtual display, then choose **Выделить для планшета** or **Выделить монитор**. PocketLink parks the display until a session starts. Under **Разрешить доступ**, enable the trusted tablet and allow screen access. Mouse and keyboard permission is optional for view-only sessions.
4. Use the same LAN or a USB data cable. For USB only, enable USB debugging, authorize your PC, select **Подготовить USB** on Windows and choose the tablet if several devices are present. On Android select **Подключиться по USB**. Check for the USB badge. This feature does not use the Internet relay. [Ctrl + Alt + M](PHONE-MIRROR.md#usb-shortcut-in-windows) mirrors Android to the PC in the opposite direction.
5. On the tablet select **Слева** (left) or **Справа** (right), choose 1080p at 30 fps for the first run, then tap **Расширить рабочий стол**. Drag a window past the outer edge. Try Auto for the tablet aspect ratio or 60 fps for smoothness. JPEG is a compatibility option capped at 15 fps.
6. Tap the movable handle for input modes, keyboard and stream details. Move important windows back before stopping. Close the keyboard and press Back, or select **Остановить** on the PC. Reconnect manually after sleep or cable loss. If necessary, disconnect only the virtual display in Windows Display settings. Turn off USB debugging when finished.

### Video calls while using the second display

Enable **Веб-камера** on Android and Windows, install **PocketLink Camera** in the PC webcam section and grant camera access on the PC for the paired device. The virtual display driver is a separate component.

1. Start **Второй экран**, tap the three-dot handle and then the video camera icon. Check the PC name, tap **Включить** and grant Android camera access. The display never starts a camera on its own.
2. Select **PocketLink Camera** in your Windows calling app. Audio input is separate. Mouse, keyboard, touch and pen continue working while the video is on.
3. Tap the green camera button to stop the webcam and keep the display. The button stays visible when the panel collapses and moves next to **Enter** while you type. Tap the timer icon to cancel a pending start.
4. On Windows, open **Второй экран**. **Видео поступает** means the PC is receiving camera frames. **Остановить камеру** stops the camera only. **Остановить экран** closes the display together with a camera started from that display.

The tablet shows your camera image in a floating window. Drag to move it and tap to resize. Use **−** to hide just the preview, then open the three-dot menu and tap **Показать своё видео** to bring it back. The keyboard hides the preview temporarily. To use the front camera on its own, choose **Веб-камера → Передняя → Использовать как веб-камеру**. A single available lens is labelled directly. Starting the display while the webcam is already running shows the live stream in the same floating window without restarting the camera.

On Windows, select **Показать видео** in **Второй экран** or **Веб-камера** once frames arrive. Esc closes the preview while streaming continues. To end transmission, stop the camera.

On Android, open **Сведения о передаче** to compare the displayed desktop frame rate and the outgoing camera rate. The calling app may show fewer frames. If either video stutters, try a 720p desktop at 30 fps. You can also reduce the quality in the webcam section and restart the camera.

The display uses the front lens only and leaves the standalone lens preference unchanged. Select a lower quality preset in the webcam settings before the call if needed. Rotation keeps the camera session. Closing the display, leaving the app, sleep or connection loss stops a camera started from this panel. A webcam opened separately before the display keeps running when the monitor closes.

[See the illustrated guide](USER-GUIDE.en.md#tablet). Frame rates on a physical tablet depend on the PC, tablet and connection.
