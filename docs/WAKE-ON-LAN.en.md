# Wake a PC from your phone

[Русский](WAKE-ON-LAN.md) · **English** · [User guide](USER-GUIDE.en.md) · [Run Relay](SELF-HOSTING.en.md) · [Downloads](../README.en.md#download)

**At home** the phone can send a Wake-on-LAN packet directly over the LAN. **Away from home** you need an always-on Linux host in the computer's network and a working Relay. A home server can do both jobs. A public VPS can run Relay but usually has no route to the sleeping PC's local broadcast network.

[Local test](#pc) · [Install](#install) · [Allow targets](#targets) · [Register a room](#registry) · [Show the QR](#pair) · [Verify wake](#test) · [Revoke access](#revoke) · [Troubleshooting](#help)

<a id="pc"></a>
## 1. Start with a local wake test

1. Connect the PC to the router or switch over Ethernet. The adapter needs standby power during sleep. Follow the motherboard manual to enable Wake-on-LAN or PCIe wake in UEFI. Setting names vary. Leave unrelated options alone.
2. Open the **wired adapter's** properties in Windows Device Manager. If offered, enable **Wake on Magic Packet** and allow the device to wake the computer. To limit wake events to magic packets, use the corresponding checkbox. Note your previous settings.
3. In PowerShell identify the active physical adapter marked `Up`, its MAC address and its IPv4 address and prefix length on the same interface. Avoid the VPN, Wi-Fi and virtual switch addresses. The last command lists devices armed for wake by Windows.

```powershell
Get-NetAdapter -Physical | Select-Object Name, Status, MacAddress, LinkSpeed
Get-NetIPAddress -AddressFamily IPv4 | Select-Object InterfaceAlias, IPAddress, PrefixLength
powercfg.exe /devicequery wake_armed
```

4. Save the PC in PocketLink by [pairing normally](USER-GUIDE.en.md#start). Make sure the Windows app is running and allow Android to connect over the LAN. Save your work and put the PC to sleep only when safe.
5. Connect the phone to home Wi-Fi. Open **Control → Power → Wake over the network (Управление → Питание → Включить по сети (Wake-on-LAN))**. Pick a PC if prompted. Confirm it actually wakes up. For local-only use, you can stop here.

Test sleep first. Support after shutdown depends on the motherboard, driver and power state. A successful sleep test does not establish a successful boot from shutdown. See [Microsoft's explanation of wake behavior](https://learn.microsoft.com/en-us/troubleshoot/windows-client/setup-upgrade-and-drivers/wake-on-lan-feature). Resolve hardware issues and Wi-Fi client isolation first if the local test fails.

<a id="install"></a>
## 2. Install Wake Helper 1.0.0 on the home Linux host

The helper accepts approved requests and sends a packet to a fixed network adapter. It grants no desktop access. First connect the awake Windows PC and phone through [your own Relay](SELF-HOSTING.en.md#connect).

- Use a home Debian host in the same broadcast domain as the PC. Keep it awake. Reserve both addresses in DHCP. Confirm local IPv4 addresses and the network prefix.
- [Download and test the bundle](SELF-HOSTING.en.md#package) **on the home host** if you have not already extracted and tested it there. One Relay on a VPS is sufficient.
- These Bash commands assume systemd and a fresh installation. Use the same regular account with sudo. Preserve any existing helper identity.

```bash
ip -br -4 address
ip route
sudo apt install qrencode
```

```bash
(
  set -eu
  cd "$HOME/pocketlink-1.16.28/relay"
  app=/opt/pocketlink/relay
  data=/var/lib/pocketlink-helper
  sudo test ! -e "$app"
  sudo test ! -e "$data"
  sudo test ! -e /etc/systemd/system/pocketlink-wake-helper.service
  test -x /usr/bin/node
  test -d node_modules/ws
  sudo useradd --system --user-group --home-dir /nonexistent --shell /usr/sbin/nologin pocketlink-helper
  sudo install -d -o root -g root -m 755 "$app"
  sudo cp -R -- *.mjs package*.json node_modules helper "$app/"
  sudo chown -R root:root "$app"
  sudo chmod -R u+rwX,go+rX,go-w "$app"
  sudo install -o root -g root -m 644 helper/deploy/pocketlink-wake-helper.service /etc/systemd/system/pocketlink-wake-helper.service
  sudo install -d -o pocketlink-helper -g pocketlink-helper -m 700 "$data"
  sudo -u pocketlink-helper /usr/bin/node "$app/helper/manage.mjs" init --data "$data"
  sudo -u pocketlink-helper cp -p "$data/config.json" "$data/config.before-setup.json"
)
```

The service gets its own system account. The key, certificate and configuration live under `/var/lib/pocketlink-helper`. The directory is owned by `pocketlink-helper` with mode `0700`. State files require mode `0600`. Keep the entire directory private. Never rerun `init` as an upgrade step.

<a id="targets"></a>
## 3. Allow your computer

The example keeps the listener on `127.0.0.1:48205`. Requests arrive through Relay and WoL broadcasts leave via the Linux machine's Ethernet interface. Keep TCP 48205 and UDP 7/9 closed to the internet.

| Example | Use your own value |
| --- | --- |
| `192.168.50.10` | IPv4 address of the **home Linux host** on the interface facing the PC. Important on multi-adapter systems |
| `192.168.50.20` and `24` | Private IPv4 and actual `PrefixLength` of the **Windows PC**. The calculated broadcast in this example is `192.168.50.255` |
| `02:11:22:33:44:55` | MAC address of the wired PC adapter. Replace Windows hyphens with colons |
| `desktop` and `Desktop` | Stable target ID and a recognizable display name. IDs accept English letters, digits, hyphens and underscores |
| `wss://relay.example.com` | Trusted Relay address. Keep the helper's generated room and key separate from Windows |
| `port:9` and `pcFingerprint:''` | UDP 9 or 7. A blank fingerprint lets you choose the saved PC on the phone. To restrict binding, use the exact PC certificate fingerprint as 64 lowercase hex characters |

Substitute real values **before running**. For several computers, add comma-separated objects with unique IDs to the `targets` array. The block preserves generated secrets and expects an unconfigured identity.

```bash
(
  set -eu
  cd /opt/pocketlink/relay
  sudo -u pocketlink-helper /usr/bin/node --input-type=module <<'JS'
import {readJson, validateConfig, atomic} from './helper/core.mjs'
const file = '/var/lib/pocketlink-helper/config.json'
const config = readJson(file)
if (config.targets.length || config.relay.enabled) throw Error('Already configured')
config.name = 'Home'
config.udpSource = '192.168.50.10'
config.targets = [
  {id:'desktop', name:'Desktop', mac:'02:11:22:33:44:55',
   ipv4:'192.168.50.20', prefix:24, port:9, pcFingerprint:''}
]
config.relay.url = 'wss://relay.example.com'
config.relay.enabled = true
if (config.relay.url === 'wss://relay.example.com' || config.targets[0].mac === '02:11:22:33:44:55') {
  throw Error('Replace the example domain and MAC address')
}
atomic(file, validateConfig(config))
console.log('Saved', config.targets.length, 'target(s)')
JS
)
```

<a id="registry"></a>
## 4. Register the separate helper room

Create a single-entry room export. If `~/extra-room.json` already exists, store your earlier export privately first. The command refuses to overwrite it.

```bash
(
  set -euC
  umask 077
  cd /opt/pocketlink/relay
  sudo -u pocketlink-helper /usr/bin/node helper/manage.mjs relay-registry --data /var/lib/pocketlink-helper > "$HOME/extra-room.json"
  node --input-type=module - "$HOME/extra-room.json" <<'JS'
import {loadRooms} from './guard.mjs'
if (loadRooms(process.argv[2]).size !== 1) throw Error('Expected one room')
console.log('One helper room ready')
JS
)
```

If Relay is on a different machine, transfer `extra-room.json` there over trusted SSH. You need **only this export**. Follow [add a room](SELF-HOSTING.en.md#operations) to merge it with the Windows room. After `reload` verify that the count went up by one. Keep the export privately for revocation. Return to the home Linux host.

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now pocketlink-wake-helper
sudo systemctl --no-pager status pocketlink-wake-helper
sudo journalctl -u pocketlink-wake-helper -n 15 --no-pager
```

An `active` status means the process started. The next step checks connectivity from the phone.

<a id="pair"></a>
## 5. Display the entire QR image and pair the phone

Run on the home Linux host. Replace `desktop` with your ID. For multiple targets, supply a comma-separated list without spaces, e.g. `--targets desktop,laptop`. Include only computers this phone may wake.

```bash
(
  set -eu
  data=/var/lib/pocketlink-helper
  cli=/opt/pocketlink/relay/helper/manage.mjs
  sudo -u pocketlink-helper /usr/bin/node "$cli" fingerprint --data "$data"
  sudo -u pocketlink-helper /usr/bin/node "$cli" pair --data "$data" --targets desktop --qr
  tmp=$(mktemp "$HOME/pocketlink-qr.XXXXXXXX.png")
  sudo -u pocketlink-helper cat "$data/pairing.png" > "$tmp"
  printf '%s\n' "$tmp"
)
```

The output contains the certificate SHA-256 fingerprint and a private temporary image path. **The QR is valid for one new pairing within 10 minutes.** The image and `pairing.json` also carry helper room credentials. Keep them out of messages, cloud storage and web servers even after expiration.

If the terminal crops the image, open the **PNG** in a picture viewer on a trusted PC. In PowerShell replace the username, server and generated filename with your own values. Keep binary data out of terminal text output.

```powershell
$image = Join-Path $env:TEMP ("PocketLink-" + [guid]::NewGuid().ToString() + ".png")
scp admin@linux-host:~/pocketlink-qr.XXXXXXXX.png $image
if ($LASTEXITCODE -eq 0) { Invoke-Item -LiteralPath $image }
```

1. On Android open **Control → Power → Configure wake server → Scan QR (Управление → Питание → Настроить сервер включения ПК → Сканировать QR)**. Scan the helper QR. The regular Windows and internet access QR codes serve different purposes.
2. In **Trust this helper? (Доверять этому помощнику?)** match all 64 SHA-256 characters against the server output. Cancel if different. If they match, tap **Connect (Подключить)**. For this loopback setup, enable **Relay only (Только через посредника)** on the helper card.
3. Tap **Check server (Проверить сервер)**, confirm the expected target, tap **Bind to power button (Привязать к кнопке включения)** and choose the matching saved Windows PC. This maps the wake button. Windows pairing remains separate.
4. Close the viewer. Remove the temporary PNG copies created on both machines and the helper's `pairing.png` and `pairing.json` when no longer needed. Keep keys, configuration and `state.json`. Generate a new QR for each additional phone.

<a id="test"></a>
## 6. Verify over mobile data

Save your work. Make sure you have another way to wake the PC if the test fails. With the PC awake, **turn Wi-Fi off on the phone**, verify mobile data and tap **Check server (Проверить сервер)**. Put the PC to sleep and wait for it to disconnect. Then choose **Wake over the network (Включить по сети)** or **Send wake signal (Отправить сигнал включения)** for the intended target. Check these three results separately.

| Result | What it confirms |
| --- | --- |
| Server responded | The phone authenticated to the helper |
| Signal sent | A UDP packet was sent on the home network. There is no acknowledgement from a sleeping adapter |
| PC woke and reconnected through Relay | Wake succeeded and Windows is running PocketLink with remote access |

Try typing in an empty Notepad window. Restore Wi-Fi and your previous network settings. Keep the Windows lock screen enabled. The app may require an active user session.

<a id="revoke"></a>
## 7. Revocation and maintenance

**Revoke this phone (Отозвать доступ этого телефона)** removes trust at the helper. **Remove from phone only (Удалить только с телефона)** erases local settings alone. For a lost phone, inspect the device list, journal and certificate expiry on the Linux host.

```bash
cli=/opt/pocketlink/relay/helper/manage.mjs
data=/var/lib/pocketlink-helper
sudo -u pocketlink-helper /usr/bin/node "$cli" devices --data "$data"
sudo -u pocketlink-helper /usr/bin/node "$cli" log --data "$data"
sudo -u pocketlink-helper openssl x509 -in "$data/helper.crt.pem" -noout -enddate
```

Match the ID and name. Replace `PHONE-UUID` with the **exact ID from the phone entry**. Verify that it disappears. Revoke the phone separately in Windows if it could control the PC.

```bash
cli=/opt/pocketlink/relay/helper/manage.mjs
data=/var/lib/pocketlink-helper
sudo -u pocketlink-helper /usr/bin/node "$cli" revoke --data "$data" --device 'PHONE-UUID'
sudo -u pocketlink-helper /usr/bin/node "$cli" devices --data "$data"
```

- Check allowed targets after changing the network adapter, WoL port, PC fingerprint or network. Grants are pinned to target settings. Revoke outdated permissions, remove the old local record after revocation and issue a new QR. Scanning again for an already paired helper may update addresses only.
- Before changes, stop only `pocketlink-wake-helper` and make a protected backup of the complete `/var/lib/pocketlink-helper` directory with permissions and ownership preserved. Store encrypted backups. Avoid restoring access to revoked devices. Upgrade code separately from data. Restart the service and check from the phone.
- Initial certificate validity is 365 days. Check the expiry in advance. Replacing the certificate changes the fingerprint and requires renewed trust verification. If the room is compromised, remove it from the registry [independently of Windows](SELF-HOSTING.en.md#operations).

<a id="help"></a>
## 8. Troubleshooting

| Symptom | Check |
| --- | --- |
| `init` or `pair` fails | Ownership, 0700/0600 permissions, Node.js path, OpenSSL and `qrencode`. The Linux service must be running for `pair` |
| QR cropped or expired | Open the PNG, check the clocks on both devices and issue a fresh code |
| Helper unreachable | Check the service, both PC and helper room entries, Relay reachability from both sides and the helper enable switch |
| Wrong or missing target | Verify `--targets`, selected pairing and fingerprint. Avoid assigning by a similar name alone |
| Signal sent, PC asleep | Check MAC, subnet, prefix, `udpSource`, VLAN, isolation, Ethernet standby power and UEFI/driver wake options. Compare with the local test in step 1 |
| PC awake, control unavailable | Check sign-in, tray startup and the [PC's own room](SELF-HOSTING.en.md#diagnostics) |
