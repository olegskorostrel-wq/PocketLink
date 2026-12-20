# Какие параметры scrcpy есть в PocketLink

Windows 1.14.23 · scrcpy 5.0.1 · [Как подключить Android](PHONE-MIRROR.md) · [English](#english)

В **Экран телефона → Новое окно** выберите готовый режим. Для точной настройки разверните **Дополнительные параметры scrcpy**. Режим заполняет список аргументов. Измените его перед запуском. Каждый строковый элемент массива передаётся scrcpy как один аргумент. Кнопка **Параметры и сочетания** открывает справку из комплекта, где указаны допустимые значения и клавиши в окне scrcpy.

## Что можно выбрать мышью

В одиннадцати режимах используются 18 разных параметров. Во всех режимах, кроме OTG, PocketLink дополнительно передаёт `--no-clipboard-autosync`. Числа обозначают верхние пределы размера и частоты кадров. Итог зависит от экрана, кодека и устройства.

| Режим | Параметры |
|---|---|
| Экран и управление | `--max-size=1920` `--max-fps=60` `--video-bit-rate=8M` |
| Экран без звука | `--max-size=1920` `--max-fps=60` `--video-bit-rate=8M` `--no-audio` |
| Слабый ПК / Wi-Fi | `--max-size=1280` `--max-fps=30` `--video-bit-rate=4M` |
| Качество H.265 | `--video-codec=h265` `--max-size=2560` `--max-fps=60` `--video-bit-rate=16M` |
| Экран + запись MKV | `--max-size=1920` `--max-fps=60` `--record=PocketLink-phone-…mkv` |
| Только звук телефона | `--no-video` `--no-control` |
| Камера телефона | `--video-source=camera` `--camera-facing=back` `--no-audio` |
| Виртуальный дисплей Android | `--new-display=1920x1080` `--keyboard=uhid` `--mouse=uhid` |
| USB OTG | `--otg` `--keyboard=aoa` `--mouse=aoa` |
| Ввод UHID и геймпад | `--gamepad=uhid` `--keyboard=uhid` `--mouse=uhid` |
| Погасить экран телефона | `--turn-screen-off` `--stay-awake` |

- **Ctrl + Alt + M** запускает по USB режим без звука. Для уже работающего окна настройки сохраняются.
- Когда нужны два окна, выберите каждый аппарат в списке. Повторный запуск для того же серийного номера оставляет открытое окно. Для явного параметра выбора устройства сначала сбросьте список. Выбор вручную через аргументы и режим OTG используются по одному сеансу. Опция `--kill-adb-on-close` несовместима с двумя сеансами.
- Режим записи выбирает новое имя при каждом запуске. Для собственного пути укажите доступный каталог и свободное имя. Перед запуском PocketLink проверяет путь и занятые имена других своих сеансов. При изменении параметров вручную имя файла тоже нужно менять самостоятельно.
- Режим без окна может не принимать команду закрытия окна Windows. Для ограниченной записи без просмотра задайте `--time-limit=60` на одну минуту. Дождитесь сохранения файла. Принудительное завершение процесса может испортить запись.
- **Виртуальный дисплей Android** показывает дополнительное пространство приложений телефона на ПК. Чтобы использовать планшет для расширения рабочего стола Windows, откройте [Второй экран](SECOND-DISPLAY.md).

## Перечень из комплекта

В файле `scrcpy/SCRCPY-OPTIONS.txt` 112 позиций, включая три самостоятельных сокращения `-G`, `-K`, `-M`. Для остальных приведены длинные имена без значений и коротких синонимов. **Жирным** выделены параметры готовых режимов. Остальные передаются вручную. Выбор устройства в списке также задаёт `--serial`. Для USB и Wi-Fi PocketLink умеет отдельно искать устройства, сопрягать и подключать ADB.

| Назначение | Параметры |
|---|---|
| Запись и длительность | **`--record`** `--record-format` `--record-orientation` `--time-limit` |
| Выбор устройства, ADB и туннель | `--select-usb` `--select-tcpip` `--force-adb-forward` `--kill-adb-on-close` `--port` `--serial` `--tcpip` `--tunnel-host` `--tunnel-port` |
| Диагностика, справка и списки | `--help` `--list-apps` `--list-cameras` `--list-camera-sizes` `--list-displays` `--list-encoders` `--no-terminal-title` `--pause-on-exit` `--print-fps` `--version` `--verbosity` |
| Камера | `--camera-ar` **`--camera-facing`** `--camera-fps` `--camera-high-speed` `--camera-id` `--camera-size` `--camera-torch` `--camera-zoom` |
| Звук | `--audio-bit-rate` `--audio-buffer` `--audio-codec` `--audio-codec-options` `--audio-dup` `--audio-encoder` `--audio-source` `--audio-output-buffer` **`--no-audio`** `--no-audio-playback` `--require-audio` |
| Ввод и буфер обмена | `-G` **`--gamepad`** `-K` **`--keyboard`** `--legacy-paste` `-M` **`--mouse`** `--mouse-bind` **`--no-control`** **`--no-clipboard-autosync`** `--no-key-repeat` `--no-mouse-hover` **`--otg`** `--prefer-text` `--raw-key-events` `--shortcut-mod` `--show-touches` |
| Питание, система и приложения | `--disable-screensaver` `--keep-active` `--no-cleanup` `--no-power-on` `--power-off-on-close` `--push-target` **`--turn-screen-off`** `--screen-off-timeout` `--start-app` **`--stay-awake`** |
| Дисплей и ориентация | `--angle` `--capture-orientation` `--crop` `--display-id` `--display-ime-policy` `--display-orientation` **`--new-display`** `--no-vd-destroy-content` `--no-vd-system-decorations` `--orientation` `--flex-display` |
| Окно и отрисовка | `--always-on-top` `--background-color` `--fullscreen` `--no-mipmaps` `--no-window` `--no-window-aspect-ratio-lock` `--render-driver` `--render-fit` `--window-borderless` `--window-title` `--window-x` `--window-y` `--window-width` `--window-height` |
| Видео и воспроизведение | **`--video-bit-rate`** `--hwdec` `--ignore-video-encoder-constraints` **`--max-size`** **`--max-fps`** `--min-size-alignment` `--no-playback` `--no-downsize-on-error` **`--no-video`** `--no-video-playback` `--video-buffer` **`--video-codec`** `--video-codec-options` `--video-encoder` **`--video-source`** |
| Варианты для Linux | `--v4l2-sink` `--v4l2-buffer` |

Параметры V4L2 из последней строки относятся к Linux и недоступны на Windows. Для звука обычно требуется Android 11+, для камеры Android 12+. Поддержку конкретной камеры и кодека проверяйте на самом устройстве. Защищённое видео может отображаться чёрным. На ПК сохраняется только конец журнала, поэтому длинные диагностические списки могут обрезаться.

Проверка сопоставляет эту таблицу и аргументы режимов с локальным справочником. Использование параметра в таблице не подтверждает, что конкретная комбинация работает на каждом устройстве.

## English

Open **Экран телефона** (Android screen). Pick one of the 11 presets or expand **Дополнительные параметры scrcpy** to edit the JSON array of arguments. The first table lists each preset. All except OTG also disable automatic clipboard sync. The second table lists all 112 entries in the bundled 5.0.1 reference. Bold names are used by presets. V4L2 is Linux-only. See **Параметры и сочетания** for allowed values and in-window shortcuts.

For two screens, select each device in the list. Remove manual device selectors and `--kill-adb-on-close`. Each preset recording gets a new MKV name. If you edit the arguments, provide a new unused output path for each recording. For a windowless recording, set a time limit before starting. Windows may be unable to close a process without a window. The virtual Android display preset shows Android apps on the PC. For the other direction, see [Windows desktop extension](SECOND-DISPLAY.md).
