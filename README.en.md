# PocketLink

[Русский](README.md) · **English** · [User guide](docs/USER-GUIDE.en.md) · [Self-hosting](docs/SELF-HOSTING.en.md) · [Wake-on-LAN](docs/WAKE-ON-LAN.en.md) · [All releases](https://github.com/olegskorostrel-wq/PocketLink/releases)

Control a Windows computer from Android, view its screen, share files across devices, or use your phone as a webcam and microphone. At home the devices just need a shared network. For access over mobile data you can host your own relay. Two Android devices can also share files without a PC.

**[Download APK](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink.apk)** · **[Download for Windows](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink-Windows.zip)** · [All components and versions](#download) · [Pair your phone](docs/USER-GUIDE.en.md#start)

**[Phone webcam for Windows 10 and 11](docs/CAMERA.md#english)** · Up to 1080p at 30 fps, background streaming and a frame counter.

**Use a phone and tablet with one PC at the same time.** [Pair another device](docs/USER-GUIDE.en.md#devices), [extend the desktop to your tablet](docs/USER-GUIDE.en.md#tablet) or press **Ctrl + Alt + M** in Windows to [mirror Android over USB](docs/USER-GUIDE.en.md#mirror).

<p>
<img src="docs/images/home.png" width="29%" alt="PocketLink home">
<img src="docs/images/control.png" width="29%" alt="Remote, screen and computer power">
<img src="docs/images/modules.png" width="29%" alt="Optional modules">
</p>

<a id="download"></a>
## Download PocketLink

Start with **PocketLink.apk** and **PocketLink-Windows.zip** from [the same release](https://github.com/olegskorostrel-wq/PocketLink/releases/tag/v1.16.28-preview). If you already use PocketLink, update both apps from Settings to keep your current pairing.

| Download | What it is for |
| --- | --- |
| **[Android 1.16.28 · APK](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink.apk)** | Android 10 or later. GitHub preview channel, version code 56 |
| **[Windows 1.14.26 · ZIP](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink-Windows.zip)** | Windows 10 (2004+) / 11 x64. Extract everything and run `PocketLink.exe` |
| [Firefox 1.5.1 · XPI](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink-Firefox.xpi) | Mozilla-signed permanent YouTube extension for Firefox 142+ |
| [Chrome and Yandex Browser 1.5.3 · ZIP](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink-Chrome-Yandex.zip) | Unpacked extension for Chrome 120+ and compatible Yandex Browser versions |
| [PocketLink Camera 1.1](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink-Camera-1.1-component.zip) | Windows 11 virtual camera component. Try the in-app installer first |
| [Server and guides · ZIP](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink-Wake-Helper-1.0.0-sources.zip) | Relay 1.3.1, Wake Helper 1.0.0, example service files and guides in both languages |
| [SHA-256 checksums](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/SHA256SUMS.txt) | One line per download for the six files above |

To verify a download, open PowerShell in its directory. Substitute the actual filename. Compare the output with the matching line in the checksum list and the asset digest on GitHub.

```powershell
Get-FileHash -Algorithm SHA256 -LiteralPath .\PocketLink-Windows.zip
```

Stop on any mismatch. When updating Android, install the APK over the existing app to preserve data. GitHub's automatic **Source code** archives contain sources. To run Windows, get **PocketLink-Windows.zip**. The public repository contains Android, browser extensions and server tools. The Windows client is distributed as a ready-to-run build.

Extract the server bundle and open **PocketLink.ru.html** or **PocketLink.en.html** for the illustrated offline manuals. Software downloads and updates require internet access. You can keep existing installations of Relay 1.3.1 and Wake Helper 1.0.0.

## First connection

1. Put the phone and PC on the same home network. A wired PC and a phone on Wi-Fi work together. Open both apps, choose features or skip setup.
2. On Windows choose **Devices → Connect device (Устройства → Подключить устройство)**. On Android tap the PC card → **Connect new PC → Scan PC QR (Подключить новый ПК → Сканировать QR с ПК)**.
3. Check the device name and approve on the PC. Open the Android remote and try moving the pointer in a blank Notepad window.

[Follow the illustrated setup, including manual pairing](docs/USER-GUIDE.en.md#start) · [Connection troubleshooting](docs/USER-GUIDE.en.md#help)

The current interface uses Russian labels. The English guide gives the matching labels alongside the steps.

## What would you like to do?

| Task | Go to |
| --- | --- |
| Save a second PC, limit permissions or organize Home | [Devices](docs/USER-GUIDE.en.md#devices) · [Modules and appearance](docs/USER-GUIDE.en.md#home) |
| Click, type or view the PC screen | [Remote and screen](docs/USER-GUIDE.en.md#control) |
| Extend the desktop and use the front camera | [Second display and video calls](docs/USER-GUIDE.en.md#tablet) |
| Transfer files or copy text | [PC and phone](docs/USER-GUIDE.en.md#files) · [Two Android devices](docs/USER-GUIDE.en.md#nearby) |
| Get notifications, use SMS or mirror Android | [Phone features](docs/USER-GUIDE.en.md#phone) · [scrcpy](docs/USER-GUIDE.en.md#mirror) |
| Use your phone in Discord | [Camera, microphone and VB-CABLE](docs/USER-GUIDE.en.md#av) |
| Connect YouTube and turn off the PC after a video | [Browser extension](docs/USER-GUIDE.en.md#browser) · [Power and timers](docs/USER-GUIDE.en.md#power) |
| Manage applications and run rules | [Apps and profiles](docs/USER-GUIDE.en.md#apps) · [Automation](docs/USER-GUIDE.en.md#automation) |
| Control a PC over mobile data | [Deploy Relay](docs/SELF-HOSTING.en.md) · [Connect clients](docs/USER-GUIDE.en.md#away) |
| Wake a sleeping computer from another network | [Set up a home helper](docs/WAKE-ON-LAN.en.md) |
| Update or report a problem | [Updates](docs/USER-GUIDE.en.md#updates) · [Troubleshooting](docs/USER-GUIDE.en.md#help) · [Issues](https://github.com/olegskorostrel-wq/PocketLink/issues) |

**Protect access.** Approve only devices you know. Keep Windows app ports off the public internet. Remove QR codes, addresses, keys, messages and personal files from bug reports. Guide screenshots use test data.
