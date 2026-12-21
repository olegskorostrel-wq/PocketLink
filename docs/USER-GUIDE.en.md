# PocketLink user guide

[Русский](USER-GUIDE.md) · **English** · [Downloads](../README.en.md#download) · [Self-hosting](SELF-HOSTING.en.md) · [Wake-on-LAN](WAKE-ON-LAN.en.md)

For Android **1.16.28**, Windows **1.14.26**, Firefox extension **1.5.1** and Chrome or Yandex Browser extension **1.5.3**. The app uses Russian labels. Screenshots show test devices. Your names and addresses will differ.

| I want to… | Go to |
| --- | --- |
| Control a PC at home | [Installation and pairing](#start) → [Mouse, keyboard and screen](#control) |
| Use several PCs or limit a phone’s access | [Devices and permissions](#devices) |
| Pick features and shortcuts | [Modules and home screen](#home) |
| Send files, photos or text | [Phone and PC](#files) · [Two phones without a PC](#nearby) |
| See notifications, read or send SMS | [Phone integration](#phone) |
| Mirror Android or use it for calls on the PC | [Phone screen](#mirror) · [Camera and microphone](#av) |
| Extend the desktop to an Android tablet and use its camera | [Second display](#tablet) |
| Control YouTube and turn the PC off after a video | [Browser extension](#browser) → [Power](#power) |
| Launch apps and automate tasks | [Windows, commands and profiles](#apps) · [Scenarios and macros](#automation) |
| Connect over mobile data | [Away from home](#away) |
| Update the app or resolve an error | [Updates and removal](#updates) · [Troubleshooting](#help) |

<a id="start"></a>
## 1. Connect at home for the first time

For PC control, screen viewing and file transfers, connect both devices to the same trusted network. Ethernet on the PC and Wi-Fi on the phone work together. For Android-to-Android transfers, install the APK on both phones and [skip to nearby sharing](#nearby).

1. Get [the Windows ZIP and Android APK from the same release](https://github.com/olegskorostrel-wq/PocketLink/releases/tag/v1.16.28-preview). On Windows 10/11 x64, **Extract all** into a permanent folder such as `Documents\PocketLink`. Run **PocketLink.exe** there. Keep all adjacent files together. The ZIP includes .NET. The interface needs [Microsoft Edge WebView2 Runtime](https://developer.microsoft.com/microsoft-edge/webview2/).
2. If Windows Firewall prompts you, allow PocketLink on your trusted private network. Leave router ports closed for local use. Reopen the app from the notification area near the clock. Select the Windows features you want in the setup wizard, or skip it.
3. On Android 10 or later, open **PocketLink.apk**. If Android asks for permission to install unknown apps, allow just the app you used to open the verified APK. You can revoke this permission afterwards. When updating, first try the PC already in your list.
4. Tap **Настроить под себя** (Customize). Choose a preset, tap **Продолжить** (Continue), review the switches and tap **Сохранить выбор → Подключить компьютер** (Save selection → Connect computer). To reach Home without a PC, choose **Начать пользоваться** (Get started).
5. In Windows, open **Устройства → Подключить устройство** (Devices → Connect device). With a phone connected, look for **Подключить другое устройство** (Connect another device). On Android, tap the PC card on **Главная** (Home) → **Подключить новый ПК → Сканировать QR с ПК** (Connect new PC → Scan QR from PC). Allow camera access while scanning. Scan the pairing code displayed by Windows.
6. Confirm the expected device on the PC. Without a camera, try **Найти ПК в сети** (Find a PC on the network). Manual setup needs the PC's local IPv4 address and the **full pairing code** from the Windows dialog. Reopen the pairing dialog for a new code if it expired.
7. Check the PC name and connection type on Android. In Windows, select **Устройства → Проверить связь** (Devices → Test connection). Open a blank Notepad document and try moving the pointer from the phone.

<p>
<img src="images/welcome.png" width="22%" alt="Welcome with setup and skip options">
<img src="images/presets.png" width="22%" alt="Minimal, recommended, extended and custom setups">
<img src="images/choose.png" width="22%" alt="Individual module switches">
<img src="images/connect.png" width="22%" alt="Connect a computer or finish setup">
</p>

**Which QR code?** The Windows pairing dialog establishes trust. **QR для телефона** under internet access adds a route to an existing pair. The receiving Android phone displays a separate QR for nearby transfers. Wake Helper issues its own code for waking a PC. Treat all four as private credentials.

<a id="devices"></a>
## 2. Multiple computers and access control

- **Add a PC.** Start PocketLink on the second PC and pair it in the same way. On Home, tap the computer card and select a record under **Мои компьютеры** (My computers). Only one PC is active at a time. Check its name before sharing text or sending a power command.
- **One PC, two Android devices.** In Windows choose **Устройства → Подключить другое устройство** (Connect another device). Scan the new QR code on the second device and confirm. Each code works once for five minutes. Both devices can control the PC on the LAN. Select a destination for outgoing files, text and requests in **Куда отправлять с ПК** without disconnecting the other device. Set permissions individually.
- **After a network change.** Run discovery on the home network if the PC's address changed. If two records share a name or address, choose the intended record and check it against the PC. Verify a new installation with a different certificate fingerprint in person. Reject unexpected identity changes.
- **Limit access.** In Windows, review **Настройки → Что разрешено на ПК** (Settings → Allowed on PC). Then open **Устройства → Устройства и разрешения** (Devices → Devices and permissions) and select the phone. A global denial applies to every phone. For view-only access, allow screen viewing and keep input disabled.
- **Disconnect temporarily.** Tap **Отключить** (Disconnect). Once paired, you can turn off **Разрешить новые сопряжения** (Allow new pairings) on the PC. Use **Автоподключение** (Auto-connect) in phone settings for background reconnection. Review Android battery restrictions if you need this.
- **Revoke access.** Remove a lost phone from trusted devices on the PC. On Android, **Забыть ПК** (Forget PC) removes the local record. Check pending transfers and rules for this computer before removing it. For a lost phone, also [revoke Wake Helper access](WAKE-ON-LAN.en.md#revoke) and [review its Relay room](SELF-HOSTING.en.md#operations).

![Windows Devices page with input, screen and network checks](images/windows-devices.png)

<a id="home"></a>
## 3. Modules and shortcuts

| Android preset | What you get |
| --- | --- |
| Минимальный · Minimal | Pairing, remote control, PC screen, audio, files, clipboard, keys and power |
| Рекомендуемый · Recommended | Core features plus notifications, gallery, YouTube and apps |
| Расширенный · Extended | Every available module. The app asks for permissions separately |
| Индивидуальный · Custom | Choose individual extras |

Open **Модули → Менеджер модулей** (Modules → Module manager) for status, requirements and permissions. Windows has its own **Модули** section. Enable features that need both ends on both devices. Installing the camera or microphone components takes a separate action. You can run the wizard again in Settings.

Tap **Найти функцию** (Find a feature) on Home. Long-press a card to add or remove a favorite. Tap the adjustments icon beside **Избранное** (Favorites). Under **Моя главная** (My Home), drag a row or tap it to change its position. **Компактные карточки** (Compact cards) hides descriptions. **Порядок разделов** (Section order) changes the bottom tabs. **Стандартное расположение** (Default layout) restores the original favorites, density and order and clears recent actions.

Pick a theme and accent in appearance settings. For matching themes, enable **Передавать оформление на ПК** (Send appearance to PC) on Android and **Следовать теме телефона** (Follow phone theme) on Windows. Windows offers **Моя главная** to edit the dashboard and **Все функции** (All features) or **Поиск** (Search) to jump to a tool.

Right-click the tray icon near the clock to send files or clipboard text, open received files or pair another phone. Closing the window keeps the app in the tray. **Завершить PocketLink** (Quit PocketLink) stops the program and remote connection.

A feature removed from Favorites remains searchable. Disabling a module hides its features and retains settings. Check paused rules and re-enable them manually after restoring dependencies. **Очистить данные модуля** (Clear module data) is a reset. For automations it affects macros and history as well.

<p>
<img src="images/home.png" width="29%" alt="Home and favorite actions">
<img src="images/control.png" width="29%" alt="PC controls">
<img src="images/modules.png" width="29%" alt="Module manager and optional features">
</p>

<a id="control"></a>
## 4. Mouse, keyboard and PC screen

| Task | Open Управление (Control) and… |
| --- | --- |
| Move the pointer | Open **Тачпад** (Touchpad). Slide one finger to move. Tap to left-click, tap with two fingers to right-click. Hold in the middle and move to drag |
| Click precisely | Use **Левая**, **Колесо**, **Правая** for left, middle and right clicks. Slide two fingers to scroll. Adjust sensitivity and scroll direction in remote settings |
| Type | Open **Клавиатура** (Keyboard) or the **Клавиши** (Keys) tab. Focus the PC field first, then type and send. Check the recipient confirmation if you changed PCs |
| View the desktop | Under **Экран ПК** (PC screen), choose **Монитор → Старт** (Monitor → Start). Pinch to zoom. Tap **Стоп** to end streaming |
| Click on the image | In screen settings, enable **Касания управляют ПК** (Touches control PC). Tap to left-click, long-press to right-click. Turn this off for view-only use |
| Show the keyboard automatically | Enable **Клавиатура по касанию** (Keyboard on tap) and touch an editable field. If Windows cannot identify the field, tap the keyboard icon |
| Present slides or control music | Open **Презентации** or **Мультимедиа**. In the remote, look for **Показ** (Slides) and **Медиа** (Media). Select the intended PC window |
| Adjust volume | **Микшер** (Mixer) shows apps and outputs. Check the specific app and device. Note the current system output before changing it. Remote settings can map phone volume buttons to PC volume |

<a id="edge-motion"></a>
**Keep moving at the edge.** In **Управление → Тачпад** (Control → Touchpad), rest one finger near an edge of the pad for about 0.4 seconds. The arrow shows the direction. The pointer gradually speeds up. Use a corner for diagonal movement. Move back toward the middle or lift your finger to stop. A quick tap still left-clicks.

To drag a window across a large desktop, start the drag in the middle, slide your finger to the edge and hold it there. Lift your finger to drop the window. To turn this feature off, tap the sliders on the remote and switch off **Движение у края** (Edge motion). You can also find it under **Общие настройки → Пульт и экран → Настройки тачпада** (General settings → Remote and screen → Touchpad settings).

<p>
<img src="images/pad.png" width="29%" alt="Touchpad and mouse buttons">
<img src="images/pad-edge.png" width="29%" alt="Touchpad arrow showing movement toward the upper right corner">
<img src="images/screen.png" width="29%" alt="PC screen before starting a stream">
</p>

**If the pointer moves but clicks fail**, check **Устройства → Мышь и клавиатура** (Devices → Mouse and keyboard) in Windows. Check **Просмотр экрана ПК** (View PC screen) separately. Try a regular Notepad window. If only an elevated dialog is affected, confirm directly on the PC. [Windows restricts simulated input across privilege levels](https://learn.microsoft.com/windows/win32/api/winuser/nf-winuser-sendinput). If the image froze, wait for a fresh frame before clicking again.

**Keyboard shortcuts.** Under **Управление → Горячие клавиши** (Control → Hotkeys), open **Справочник** (Catalog). Search for **Проводник** (File Explorer), review the combination and tap **На панель** (Add to panel). **Выполнить** (Run) immediately sends the shortcut to the active PC window. To create your own, tap **+ Своя кнопка** (Custom button), enter a name, choose one key and tick the modifiers. For example, use `F` and `Ctrl` to search within a document. Save, focus a document on the PC and try it. Long-press a button to manage favorites or edit your custom command.

**Bluetooth.** Enable the module and open **Управление → Геймпад и Bluetooth → Включить Bluetooth-пульт** (Control → Gamepad and Bluetooth → Enable Bluetooth remote). Allow nearby devices, make the phone discoverable if needed and pair it with the PC in system Bluetooth settings. Tap **Выбрать сопряжённый ПК** (Choose paired PC). Gamepad buttons can be remapped. This mode needs Bluetooth HID support on both sides. Pair separately in Bluetooth settings and in PocketLink.


<a id="tablet"></a>
## 4.1. Use a tablet as a second display

Choose **Просмотр экрана ПК** to mirror an existing monitor. Use **Второй экран** to move a window past the desktop edge. This experimental feature works over the LAN or USB and requires a dedicated virtual monitor on Windows. End-to-end testing with a physical tablet and the display driver is pending.

1. [Pair the tablet](#start) and enable **Второй экран** (Second display) in both module managers. In Windows open **Инструменты → Второй экран**.
2. If there is no virtual monitor, select **Страница драйвера** (Driver page). Install [Virtual Display Driver](https://github.com/VirtualDrivers/Virtual-Display-Driver/releases/tag/26.12.3) separately. Keep the physical monitor as your main display. Reserve only one unused virtual monitor. Move existing windows back to the primary screen first.
3. Click **Проверить → Выделить для планшета** (Check → Reserve for tablet) and grant display access to the intended tablet. Enable mouse and keyboard permissions separately to allow input.
4. On the tablet open **Модули → Второй экран**. Wi-Fi only needs a shared network. For a cable, after pairing, enable [USB debugging](#mirror), choose the tablet, click **Подготовить USB** on the PC and tap **Подключиться по USB** on the tablet.
5. Place the tablet to the left or right. Start with 1080p at 30 fps. Tap **Расширить рабочий стол** (Extend desktop) and move a window past the selected edge. Try **Совместимость JPEG** if H.264 shows no picture.

![Tablet placement, image quality and USB settings on a test device](images/second-display-setup.png)

**Camera during a session.** Enable [Веб-камера](#av) on Windows and Android, install the PocketLink Camera component on your PC and grant the tablet camera access. Open the three-dot panel, tap the camera button, check the PC name and select **Включить**. Choose **PocketLink Camera** in your video app. Enable the microphone separately.

Drag the self-view to a corner. Tap to enlarge it. The minus button only hides the preview. The green camera button means video is still being sent. Tap it to stop video while keeping the desktop open. Move your windows back to the main monitor before ending the session.

<a id="files"></a>
## 5. Files, photos and clipboard

**Phone → PC.** Open **Файлы → Передачи** (Files → Transfers). Tap **Выбрать файлы** or **Выбрать папку** to choose files or a folder. Wide screens may show **Отправить файлы на ПК**. In the gallery or file manager use **Share → PocketLink**. Choose the recipient by name. If that PC is offline, queue the file. Tap **Подключить получателя** (Connect recipient) in Transfers when ready. Files for other PCs stay queued. On the PC check **Передачи** (Transfers) and **Настройки → Папка для получаемых файлов** (Received files folder).

**PC → phone.** Open **Файлы → Файлы ПК** (Files → PC files), navigate to a folder, tap the file and choose download to phone. Search covers the entries shown for that folder. Large folders show up to 2,000 entries. If an item is missing, narrow the folder or send it from Windows using **Передачи**. Completed Android downloads appear under **Downloads → PocketLink**.

**Interrupted transfer.** Reconnect to the same PC and review both queues. For a queued or failed upload, tap **Продолжить передачу** (Resume transfer) when available. Large transfers may need space for a temporary copy. Keep the original in place until completion. After cancelling, check the recipient's status. For important files, compare sizes and checksums.

**Phone photos.** Enable **Галерея телефона** (Phone gallery) and grant access to the photos and videos you want to share. In Windows open **Фото и видео** (Photos and videos), select items and save them to the PC. If only some items appear, check which media Android allowed. The system Share menu works for an occasional photo.

**Clipboard.** Copy ordinary text and use **Файлы → Буфер → Отправить буфер на ПК** (Files → Clipboard → Send phone clipboard to PC). **Последнее с ПК** shows the last text received. On the PC use **Буфер → на телефон** (Clipboard → Phone). Automatic sending from Android is available in **Настройки → Обмен с телефоном → Буфер обмена** (Settings → Phone sharing → Clipboard) while the app is open. Add the PocketLink tile to Android Quick Settings to send manually. Disable automatic sharing before copying passwords or codes.

**A separate draft for each PC.** Open **Файлы → Буфер → Черновик** (Files → Clipboard → Draft). You can type offline. Each saved PC has its own draft on this device. Tap **В буфер ПК** and wait for confirmation. When using **Share → PocketLink** for text in another app, check the PC name and preview before sending.

<p>
<img src="images/file-target.png" width="32%" alt="Files queued for two computers">
<img src="images/per-pc-draft.png" width="32%" alt="Draft for the selected PC">
</p>

<a id="nearby"></a>
## 6. Android-to-Android transfers

1. Open **Файлы → Телефон ↔ телефон** (Files → Phone ↔ Phone) on both phones. On the receiver tap **Получить** (Receive). Grant nearby-device or location access when Android requests it for Wi-Fi. The receiver creates a temporary network and displays a QR code.
2. On the sender tap **Отправить** (Send), scan the receiver’s QR code and accept the network connection. Android may report that this network has no internet. Stay connected until the transfer finishes. Nearby discovery uses Bluetooth. Use the QR directly if discovery fails.
3. Tap **Выбрать файлы** (Choose files) and check the receiver. On the receiving phone check the sender, file list and size before tapping **Принять** (Accept). Decline unknown requests.
4. Wait for completion, then check **Downloads → PocketLink**. If interrupted, start receiving again on the same phone, scan the new QR and use **Продолжить очередь** (Resume queue). Tap **Остановить сеанс** (Stop session) when done.

An active mobile hotspot can prevent the receiving network from starting. Turn tethering off for the transfer. Clearing the outgoing queue removes staged copies, so check the result first. This direct link needs no PC, Relay or mobile data.

<a id="phone"></a>
## 7. Notifications, SMS, calls and finding a phone

Enable the relevant modules on both devices. In Android **Настройки → Обмен с телефоном** (Settings → Phone sharing), choose each category independently. Review system access under **Разрешения Android** (Android permissions).

- **Notifications.** Grant PocketLink notification access on Android and open **Уведомления** in Windows. Reply and dismiss depend on the originating app. Android may hide sensitive text. If Android restricts this permission, verify the APK source first. Basic remote control works without notification access.
- **SMS and calls.** Enable only the switches you need. Grant SMS, contacts and phone access as appropriate. In Windows open **Сообщения** (Messages), select a contact and confirm the number. Your phone sends SMS at your carrier’s rates. Call actions depend on Android and its dialer. Call audio does not automatically move to the PC.
- **Find phone.** In Windows use **Устройства → Найти телефон** (Devices → Find phone) for the connected device. Expect an audible signal. Restore the connection first if the phone is unavailable.

Messages and notifications can appear on the PC screen. Turn those categories off before presenting or lending your PC. Revoke system permissions in Android settings at any time.

<a id="mirror"></a>
## 8. Mirror Android on your PC

PocketLink uses scrcpy over ADB to display Android in Windows. To view Windows on Android, use [PC screen](#control) instead.

**USB.** Open **Экран телефона** (Phone screen) in Windows and check the component. Enable Developer options and **USB debugging** on Android. Connect a data cable, unlock the phone and authorize only your own PC. Click **Найти устройства** (Find devices). With a single device, use **Экран телефона и управление** (Phone screen and control). For multiple devices, select the intended serial number and mode and click **Запустить** (Start). End with **Остановить** (Stop), particularly when recording.

**USB shortcut.** With the module enabled, press **Ctrl + Alt + M** even while PocketLink is in the tray. If several USB devices are connected, click a model or press its number. Repeat for a second device. Windows close independently. A new shortcut session starts without audio or recording. Change or disable the shortcut in **Настройки → Горячие клавиши → Экран Android по USB**.

**Wireless, Android 11 or later.** On a trusted network enable **Wireless debugging** in Developer options. Open the pairing-code dialog. In Windows under **Экран телефона**, enter the address and port from that dialog and the code, then click **Сопрячь ADB** (Pair ADB). Now use the address and port from the main Wireless debugging screen with **Подключить по Wi-Fi** (Connect over Wi-Fi). These two ports usually differ. Check the device list and start mirroring.

| Symptom | Check |
| --- | --- |
| Empty list | Data cable, USB port, manufacturer’s driver, shared Wi-Fi or current connection port |
| `unauthorized` | Unlock the phone and accept the prompt for your own PC |
| `offline` | Reconnect the cable or check the current wireless debugging address and port |
| `device` with video but no control | Input mode and manufacturer-specific restrictions on simulated input |
| A black area only in certain apps | The app may protect its content from capture |

Turn off debugging when you finish. Revoke trust on shared computers. ADB grants extensive access to your phone. Never forward its ports to the internet. See the [Android ADB documentation](https://developer.android.com/tools/adb).

<a id="av"></a>
## 9. Use your phone as a webcam and microphone

Both features use PocketLink pairing. Start each stream on the phone. USB debugging is unnecessary.

### Webcam on Windows 10 and 11

[Camera setup](CAMERA.md#english). Use the full Windows ZIP for DirectShow apps on Windows 10 x64 build 19041 or later. The separate Camera 1.1 ZIP is for Windows 11.

On the PC open **Модули → Компоненты на ПК → Проверить файлы** (Modules → PC components → Verify files). If the component is missing or damaged, stop streaming and temporarily disable the module. Click **Установить / восстановить из ZIP** (Install / restore from ZIP) and select the intact `PocketLink-Windows.zip` or `PocketLink-Camera-1.1-component.zip` from the same Windows release. Keep this ZIP compressed. Re-enable the module after verification. **Откатить** (Roll back) restores the previous verified copy if available.

1. Open **Веб-камера** (Webcam) on the PC. Install PocketLink Camera if prompted. Confirm only a verified component. Restart your video calling app if necessary.
2. On Android open **Модули → Веб-камера** (Modules → Webcam). Allow camera access, pick front or rear and start with **720p**. Tap **Использовать как веб-камеру** (Use as webcam).
3. In Discord go to **User Settings → Voice & Video → Camera** and select **PocketLink Camera**. In other apps select the same device and check the preview.
4. For stutter, first check a direct home connection, lighting, phone temperature and whether another app is using the camera. Try 480p. For more detail choose 1080p. The 720p and 1080p modes target up to 30 fps. Internet profiles can further limit the stream.

### Microphone in Discord or a game

1. In Windows open **Микрофон телефона** (Phone microphone) and check [VB-CABLE](https://vb-audio.com/Cable/). If missing, use the installer in PocketLink. Approve the driver prompt in Windows, save your work and restart the computer if requested.
2. On Android open **Модули → Микрофон → Устройство ПК** (Modules → Microphone → PC device). Choose **CABLE Input**. Grant microphone access, tap **Включить микрофон** (Start microphone) and speak. In push-to-talk mode hold **Удерживай, чтобы говорить** while speaking.
3. Check the **CABLE Output** input meter in Windows. In Discord choose **CABLE Output** as your **input device** and your headphones as the **output device**. Run the microphone test. The Windows default playback device can stay unchanged.

**Why the names seem reversed.** PocketLink plays audio *into* the virtual cable through CABLE Input. Discord records *from* it through CABLE Output.

| Where the level disappears | What to check |
| --- | --- |
| On the phone | Microphone permission, Android microphone privacy switch, push-to-talk or another recording app |
| Phone meter moves but Windows does not | Microphone permission for this phone, connection, driver and selected CABLE Input. Stop streaming before switching devices |
| Windows receives audio but Discord does not | Discord input selection, Windows desktop microphone permission, push-to-talk, threshold and noise suppression |

Stop both streams on the phone at the end of the session. Check that the camera and microphone indicators turn off.


<a id="browser"></a>
## 10. Control YouTube

Media keys can pause basic playback. For search, tab selection, queues and end-of-video events, install **PocketLink YouTube** in a browser on the PC running PocketLink.

**Wrong video?** Check the thumbnail and title. Pin the intended tab in the extension and return to the remote. Chrome and Yandex Browser **1.5.3** prefer an active video with sound and skip playlists without a selected video. The permanent Firefox extension in this release is the signed **1.5.1** build.

### Installation

- **Firefox 142 or newer.** Download [the signed PocketLink-Firefox.xpi](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink-Firefox.xpi). Press **Ctrl+Shift+A → gear icon → Install Add-on From File**. Pick the XPI, review permissions and confirm. This is a persistent installation. Remove any temporary copy first. Keep signature checks enabled.
- **Chrome 120+ and compatible Yandex Browser versions.** [Download the extension ZIP](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink-Chrome-Yandex.zip) and extract to a permanent folder. Go to `chrome://extensions` or the extensions page in Yandex Browser. Enable Developer mode and select **Load unpacked**. Choose the folder containing `manifest.json`. Managed browsers may restrict this installation method.

### First connection

1. Enable the YouTube module in Windows PocketLink. Open **Настройки → YouTube в браузере → Подключить расширение** (Settings → YouTube in browser → Connect extension). The window stays available for ten minutes. Open it again if needed.
2. Open **PocketLink YouTube** settings in the intended browser profile. Expand **Подключение к ПК** (PC connection). Match the port to the Windows dialog, usually `48210`. Drag **Перетащите ключ** (Drag key) into **Ключ подключения** (Connection key) and click **Сохранить и подключить** (Save and connect). The browser profile remembers this key. Share it only with the installed extension. Keep the port local.
3. Open or reload a regular `www.youtube.com` tab. Click **Проверить соединение** (Check connection). Choose a tab or automatic selection. If you close a pinned tab, select another one.
4. On Android open **Управление → YouTube** (Control → YouTube). Check the title and pause the video. If autoplay is blocked, start playback once on the PC. Wait until ads finish to change quality or like a video. A like affects the currently signed-in YouTube account.
5. Choose **В очередь** (Add to queue) in search results, start the queue and enable **Следующее видео автоматически** (Play next automatically) if desired. **Пауза очереди** pauses queue progression. Check the player state separately.

<p>
<img src="images/youtube-setup.png" width="29%" alt="Help before the browser extension connects">
<img src="images/youtube.png" width="29%" alt="YouTube controls with a simulated video">
</p>

If disconnected, check the module and phone permission on Windows, then the port, key, browser profile and extension site access. Pair the extension again when changing profiles. **Отключить и забыть ключ** (Disconnect and forget key) removes the stored key.

This screenshot uses a test port. Keep the port shown by **your own** PocketLink Windows app. The key field is empty in the example.

![Connection port and key fields in the PocketLink YouTube settings](images/browser-options.png)

### Update the extension and keep the connection

**Firefox.** Open `about:addons`, click the gear and select **Check for Updates**. When automatic updates are enabled Firefox checks the feed for you. If an older build has no update URL, install the signed XPI over it. Restart Firefox and check the version in the add-on details. [Mozilla instructions](https://support.mozilla.org/en-US/kb/how-update-add-ons).

**Unpacked extension for Chrome and compatible browsers**

1. Open the extensions page in the same profile. Make sure Developer mode is on and locate **PocketLink YouTube**. Keep the extension installed. Close its options tab.
2. Download `PocketLink-Chrome-Yandex.zip` from the [current release](https://github.com/olegskorostrel-wq/PocketLink/releases/latest). The instructions bundled inside ZIP 1.5.1 still link to an earlier release. Use the current release link for updates.
3. Extract the ZIP into the existing extension directory, replacing the extension files. Make sure `manifest.json` is directly inside that directory. If you see an extra nested folder, move its contents up one level.
4. Click the **circular arrow** next to the switch on the **PocketLink YouTube** card. In Chrome this is at the bottom right. Check the version on the card. Refresh your open YouTube tab and click **Проверить соединение** (Check connection) in the extension options.
5. If your browser disallows unpacked extensions, respect the profile restrictions. You can use the signed Firefox add-on instead. [Chrome installation and reload instructions](https://developer.chrome.com/docs/extensions/get-started/tutorial/hello-world).

![The PocketLink YouTube 1.5.1 card in Chrome with a reload button next to the switch](images/browser-reload.png)

<a id="power"></a>
## 11. Power and event-based shutdown

Check the target PC and its power permission and save your work. **Управление → Питание** (Control → Power) offers lock, sleep, hibernate, sign out, restart and shut down, subject to Windows settings. For powering on, first set up [Wake-on-LAN](WAKE-ON-LAN.en.md).

Open **Таймер выключения ПК** (PC shutdown timer) and choose a mode.

| Mode | Steps |
| --- | --- |
| Relative time | Pick a preset or **Свой интервал** (Custom interval) from 1 to 1,440 minutes. Confirm |
| Clock time | **В определённое время ПК** uses the PC's clock and time zone. A time that has already passed means tomorrow |
| One video | Play a regular video in the selected tab. Choose **Выключить после… → После текущего видео YouTube** (Shut down after → Current YouTube video). Check the title and pick a cancellation window. Ads and live streams are ineligible |
| Whole queue | Start a PocketLink queue, enable automatic advance and choose **После очереди YouTube**. Check status again if you change the queue |
| Active transfers | While a PC-to-phone or phone-to-PC transfer is active, choose **После текущих передач PocketLink**. A new transfer, failure or disconnect cancels waiting. Browser downloads and phone-to-phone transfers are outside this mode |

Tap **Обновить состояние** (Refresh status) to confirm Windows accepted the task. An ordinary timer keeps running after the phone disconnects or PocketLink closes while the user stays signed in. It will not wake a sleeping PC. For event-based shutdown keep PocketLink running in the tray and keep the source available. Losing the source or restarting PocketLink on the PC can cancel the wait. To cancel, use **Отменить таймер** (Cancel timer), then refresh status for the same PC.

If a countdown is already running, check the PC name and new interval. Choose **Заменить** (Replace) to change it or **Отмена** (Cancel) to keep the current timer.

<img src="images/timer-confirmation.png" width="32%" alt="Confirmation before replacing an active shutdown timer">

<a id="apps"></a>
## 12. Apps, windows, commands and profiles

- Under **Модули → Программы** (Modules → Programs) find and tap an app to start it. In **Процессы** (Processes), check the name before ending a known program. Save work first. Forced termination can lose data.
- Under **Все функции** (All features), open the program, process or shortcut list. Search by app name, process ID or a key combination such as `Ctrl+C`. Search treats the Russian letters е and ё as equivalent.
- **Состояние ПК** (PC status) shows windows, displays and sensors. Temperature readings depend on hardware and permissions. External monitor brightness requires DDC/CI support.
- Under **Окна** (Windows) select a window by its title. Open, minimize, restore or maximize it, or move it to the left or right half of the desktop. Save changes on the PC before closing it.
- **Screenshot and recording.** Choose the monitor under **Экран ПК** (PC screen). Grant both screen and file access to this phone in Windows. Under **Состояние ПК** tap **Скриншот ПК в загрузки телефона** to receive a JPG or **Записать экран ПК · до 2 минут** to record up to two minutes. Choose **Завершить запись и получить AVI** to stop early. The video has no audio. Stay connected to the same PC until the file arrives. Close any windows containing private information first.
- In Windows open **Команды** (Commands). Create a named action for a file, program, keyboard shortcut, link or sequence. Test it locally. Find **Команды** on the phone via search or the Commands tab in PC tools. Keep actions requiring confirmation manual.
- In Windows open **Профили ПК** (PC profiles). Try an “Evening” profile for volume and appearance. Save it, find it on the phone and apply. Create a regular profile to switch back. Deleting a profile leaves previously applied changes in place.

<a id="automation"></a>
## 13. Scenarios and macros

**Try a harmless reminder.** Enable **Сценарии** and open **Сценарии → Автоматизации → Создать сценарий** (Scenarios → Automations → Create scenario) on Android.

1. In **Название и частота** (Name and frequency) enter “Evening reminder” and choose a minimum repeat interval between 5 and 86,400 seconds.
2. In **Когда** (When), keep the button trigger to test. Add more triggers if needed. Any one can start the rule. For a daily reminder add a schedule, time and weekdays. Remove the button trigger if you no longer want it.
3. Leave **Если** (If) empty or choose **Настроить И / ИЛИ / НЕ**. И (AND) requires every condition. ИЛИ (OR) requires at least one. НЕ (NOT) inverts the result.
4. Under **Тогда → Добавить действие** (Then → Add action), choose **Уведомление на телефоне** (Phone notification) and enter text. Grant PocketLink notification permission if needed. **Иначе** (Else) runs when the conditions fail. Tap a step to replace, reorder or remove it.
5. Tap **Сохранить сценарий → Открыть и запустить → Проверить без действий** (Save scenario → Open and run → Dry run). Review **История выполнения** (Run history). A dry run checks the branch. Then enable the rule and run it normally to verify the notification.

A rule supports up to eight triggers and 32 steps per branch. The action list includes delays, variables, module switches, profiles and calling another scenario with loop protection. Variable names accept Latin letters, digits and underscores. Availability depends on modules, connectivity and permissions. For schedules, review Android background restrictions.

**PC actions.** On Windows allow a specific command for automation. Connect the phone to this PC and choose **Разрешённое действие Windows** (Approved Windows action). Only eligible actions without a confirmation step appear. Use message text as a filter only. Never run message text as a command. Wi-Fi names and notification contents can be spoofed. Keep manual confirmation for sensitive actions.

**Wake on Wi-Fi.** Under **Когда → Добавить событие → Изменение Wi-Fi** (When → Add event → Wi-Fi change), choose connection to a specific network. Android requires precise location permission to read the network name. Match spaces and case. A hidden network name skips this trigger. In **Тогда** choose **Пробудить ПК** (Wake PC) and select the target. Switching the active PC leaves the rule pointed at its original target. Test manual wake first.

**Windows-local scenarios.** Open **Сценарии → Сценарии Windows** on the PC. For example, choose **Программа запущена** (Program started), select a program and add **Показать сообщение на ПК** (Show a PC message). Save, dry-run, then enable. Close and reopen your test program and review history. A Windows-local rule runs on the PC while PocketLink is running, even if the phone is disconnected.

**Templates and transfer.** Fill in filters and actions in a ready-made template. Review copies, imports and templates before enabling them. Use **Импорт и экспорт** for JSON or **Перенос между телефоном и ПК** to preview and transfer disabled copies. Android and Windows support different local events. Re-select compatible actions if needed. Export files can contain private filters.

**Macros** send shortcuts to the focused window. Open **Сценарии → Макросы → + Новый макрос** (Scenarios → Macros → New macro). Enter one shortcut per line. In a blank Notepad document try `home`, then `wait 500`, then `end`. A macro can contain up to 32 steps. Delays range from 100 to 10,000 ms. Save and run it. **Остановить макрос** stops a running macro.

<a id="away"></a>
## 14. Away from home

If you don't have a Relay address yet, start with [self-hosting](SELF-HOSTING.en.md). A cloud file storage account alone does not provide a PocketLink route. For a working Relay, follow these steps.

1. At home, connect the phone to the intended PC over the LAN. Under **Настройки → Доступ вне дома** (Settings → Away from home) in Windows, save your trusted address, such as `wss://relay.example.com`. Replace the hostname. Leave out `/room/…`, credentials and query parameters.
2. Click **Экспорт для сервера** (Export for server). Your Relay administrator adds the file with the room ID and hash to the registry. Skip adding the same room twice. Enable **Разрешить доступ через посредника** (Allow Relay access), click **Сохранить** and wait for the phone-ready status.
3. Click **QR для телефона** (Phone QR). On Android tap the PC card → **Доступ через интернет** (Internet access). Select the same PC and tap **Сканировать QR с ПК**. Confirm the address, enable **Разрешить доступ через интернет** (Allow internet access) and tap **Сохранить параметры** (Save settings). The QR is tied to this pairing and lasts two minutes. Check both clocks and open a fresh QR if needed.
4. Leave the PC on with PocketLink in the tray. **Turn Wi-Fi off on the phone**, verify mobile data connectivity and reconnect. Confirm the displayed route goes through the Relay. Move the pointer in Notepad and transfer a small test file. Turn Wi-Fi back on. Enabling mobile data while Wi-Fi remains active does not prove a cellular route.
5. At home the app normally prefers a direct connection. If another Wi-Fi uses the same address range as home, temporarily enable **Только через посредника** (Relay only) and save. Clear this switch and save again to restore automatic selection.

Adjust **Трафик вне дома** (Away traffic) on Android. Start with **Баланс** (Balanced). Choose **Экономный** (Economy) on limited or metered connections. **Высокое качество** (High quality) needs a stable connection. The setting affects new Relay transfers. Video and large files consume data. Throughput depends on both connections, server limits and app settings.

Each PC has its own room and permission. One PC and one phone can occupy a room at a time. To wake a sleeping PC remotely, use a separately paired [always-on helper on your home LAN](WAKE-ON-LAN.en.md). After Windows starts, PocketLink must run in a signed-in user session.

<a id="updates"></a>
## 15. Updates, backups and removal

- **Android.** The update banner offers **Установить** (Install), **Не сейчас** (Later) and **Больше не показывать** (Stop showing prompts). Later snoozes the reminder for this version for 24 hours. The last option disables future prompts. Re-enable them under **Настройки → Обновления PocketLink** or choose **Проверить сейчас → Скачать обновление → Установить скачанное** (Check now → Download update → Install download). Confirm in Android. Stop if the signature differs. Uninstalling first deletes local keys.
- **Windows.** In Settings find Windows app updates, click **Проверить обновления** (Check for updates), download and choose **Установить и перезапустить** (Install and restart). For a manual update, quit PocketLink from the tray, extract the full archive into a new folder and run it as the same Windows user. Avoid running two copies. Recheck startup settings if the path changed.
- **Before updating**, finish transfers and check timers. Export important rules and back up server settings privately. Keep files containing keys private. A normal in-place update retains the existing pair.
- **Before removing**, cancel timers, stop streams, disable auto-start and revoke trust. Remove the browser extension. The virtual camera and VB-CABLE are separate components. Use their installer or Windows settings to remove them if no other app needs them. Quit from the tray and save received files before removing folders. To close external access see [Relay maintenance](SELF-HOSTING.en.md#operations).

### If Android opens Settings instead of the installer

These screens show an upgrade from 1.16.4 to 1.16.16 on Android 15. Settings labels vary by phone.

1. Check that the source shown is **PocketLink** and that you started the update yourself. Enable **Allow from this source** only for PocketLink. If Android skips this screen, go straight to the confirmation.
2. Go **Back**. If the updates page reappears, tap **Установить скачанное** (Install download) again. The APK is already on your phone.
3. Choose **Update** in the Android dialog. Open PocketLink after installation. You can now turn off **Allow from this source** in Android settings.
4. Open **Обновления PocketLink** (PocketLink updates), check the installed version and tap **Проверить сейчас** (Check now). If you see both **Установлена актуальная версия** (Up to date) and **Скачанный APK уже установлен или устарел** (Downloaded APK already installed or outdated), the upgrade is complete.

<p>
<img src="images/update-permission.png" width="22%" alt="Android permission for PocketLink to request installation">
<img src="images/update-return.png" width="22%" alt="Returning to the Install download button">
<img src="images/update-confirm.png" width="22%" alt="Android asks to confirm the PocketLink update">
<img src="images/update-done.png" width="22%" alt="Successful version check after installing 1.16.16">
</p>

<a id="help"></a>
## 16. Troubleshooting

| Symptom | First checks |
| --- | --- |
| PC missing at home | Start Windows PocketLink. Check private network access and guest isolation. Open **Устройства → Проверить сеть** (Devices → Check network) in Windows. Try the full pairing code and IPv4. Check whether a VPN allows LAN traffic |
| QR rejected | Check code type, device, expiration and system time. Generate a fresh code on the correct device |
| Connected but a button is missing | Search, check hidden cards, modules at both ends, global permissions, phone-specific rights and Android permissions |
| Clicks fail or the keyboard stays hidden | [Check input and screen permissions](#control) in a regular unelevated window |
| Connection drops with screen off | Review auto-connect, notification permission and Android background restrictions. Check PC sleep and tray state |
| Works locally but fails on mobile data | Check the URL, room registration and Windows connection. See [Relay diagnosis by status](SELF-HOSTING.en.md#diagnostics) |
| Slow transfers or stuttering | Compare local and remote routes, Ethernet link speed and Wi-Fi. Pause other transfers and reduce quality. One MB/s equals eight Mb/s |
| No update appears | Compare each version against [GitHub releases](https://github.com/olegskorostrel-wq/PocketLink/releases). Check GitHub access and run a manual check. The extension updates independently |

When reporting a problem, include Android, Windows, PocketLink and extension versions, the connection type, reproduction steps and exact error. Hide device names, addresses, QR codes, keys, messages and personal files in screenshots. Review logs privately and never attach room registries or server configuration.
