# Run your own PocketLink server

[Русский](SELF-HOSTING.md) · **English** · [User guide](USER-GUIDE.en.md) · [Downloads](../README.en.md#download) · [Wake a sleeping PC](WAKE-ON-LAN.en.md)

**Goal** — control your Windows PC with the phone's Wi-Fi turned off, over mobile data. Only the gateway needs a public address. Both clients connect out. Local control on the same home network works without a server.

| Step | What to do |
| --- | --- |
| 1 | [Choose a location and a gateway](#plan) |
| 2 | [Download and test the server](#package) |
| 3 | [Export the Windows room](#room) |
| 4 | [Install Relay](#install) |
| 5 | Choose **one** — [Caddy](#caddy) or [Cloudflare Tunnel](#tunnel) |
| 6 | [Connect Android and verify over cellular](#connect) |
| 7 | [Add a PC, revoke access or recover a backup](#operations) |
| 8 | [Troubleshooting and limits](#diagnostics) |

<a id="plan"></a>
## 1. What you need

```text
Android ── WSS ──▶ hostname:443 ──▶ Caddy or cloudflared ──▶ Relay (127.0.0.1:47881)
Windows ── WSS ──▶ same hostname                                 │
Optional Wake Helper ── WSS ──▶ a separate room ─────────────────┘
```

**Relay** connects two peers in a room. It provides no file storage. Export one room for each Windows computer. Each room supports one PC and one remote phone at a time. To wake a sleeping computer you also need a [helper on your home LAN](WAKE-ON-LAN.en.md). It uses a different room from the Windows PC.

| Hosting environment | Choose | Check first |
| --- | --- | --- |
| Home mini PC or laptop with a public IP, or a VPS | [A. Caddy](#caddy) | DNS name you control, inbound TCP 80 and 443 to Caddy, DNS access. Use dynamic DNS if the public IP changes |
| Behind carrier-grade NAT or no inbound ports | [B. Cloudflare Tunnel](#tunnel) or a VPS with Caddy | A tunnel needs a domain in Cloudflare, access to the service on both networks and outbound connectivity |
| A site or Nextcloud already on 443 | Add a hostname to the current reverse proxy or use a separate tunnel | Back up the current configuration. Keep existing sites intact and use one listener per address and port |

This is a fresh installation on **Debian 13 with systemd**, Bash, sudo and SSH. Use an ordinary administrator's account in its home directory. PowerShell blocks run on Windows. Substitute your own values for `admin`, `linux-host` and `relay.example.com`. Keep the Relay host on. These commands do not run on a stock Android phone without a Linux systemd environment.

**Trust boundary.** Relay checks the room against a hash. Windows and Android also authenticate their protected session using the paired devices. The WSS termination point and Relay can see addresses, room paths, the key header, timing and traffic volume. Choose a server and proxy operator you trust. Keep full URLs, headers and contents out of logs. Never post QR codes, SSH passwords, credentials or room registries to GitHub, chats or third-party validators.

**Do not forward ports to Windows.** Keep control, discovery, browser extension, ADB, Wake-on-LAN UDP, helper and `47881` ports private. Relay accepts connections only through a local proxy. Keep a working secure management path to Linux. Review SSH access before changing firewall rules.

<a id="package"></a>
## 2. Download and verify

The [server bundle](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview/PocketLink-Wake-Helper-1.0.0-sources.zip) includes **Relay 1.3.1**, **Wake Helper 1.0.0**, service templates, tests and these guides. The filename version refers to the helper. Use [this release](https://github.com/olegskorostrel-wq/PocketLink/releases/tag/v1.16.28-preview) with Android 1.16.28 and Windows 1.14.26. This bundle refreshes the guides and screenshots. If you already run Relay 1.3.1 and Wake Helper 1.0.0, keep your installation, rooms and pairings. The following commands are for a fresh install.

```bash
sudo apt update
sudo apt install ca-certificates curl unzip nodejs npm openssl
/usr/bin/node --version
npm --version
```

Check that `/usr/bin/node` receives security fixes. Use at least 20.11 with active distribution support or a [supported Node.js LTS](https://nodejs.org/en/about/previous-releases). If you install Node.js elsewhere, adjust the service paths. A version manager inside your home directory is unavailable to a service with `ProtectHome=true`. See the [Debian 13 package](https://packages.debian.org/trixie/nodejs).

The following block creates a new directory. If it already exists, stop and check the existing installation. Compare the digest with the asset SHA-256 on GitHub as well. A checksum downloaded from the same source helps detect transfer corruption.

```bash
(
  set -eu
  umask 077
  mkdir "$HOME/pocketlink-1.16.28"
  cd "$HOME/pocketlink-1.16.28"
  base='https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.28-preview'
  zip=PocketLink-Wake-Helper-1.0.0-sources.zip
  curl -fL "$base/SHA256SUMS.txt" -o SHA256SUMS.txt
  curl -fL "$base/$zip" -o "$zip"
  grep -F "  $zip" SHA256SUMS.txt | sha256sum -c -
  unzip -q "$zip"
  cd relay
  npm ci --ignore-scripts --no-audit --no-fund
  npm test
  node helper/check.mjs
  node helper/check-wss.mjs
)
```

Look for `OK` next to the archive, `PASS` messages and a clean exit. Tests use disposable rooms, local ports and a test certificate. Your public DNS, carrier and Ethernet adapter still need real checks. Resolve any errors before installing the service. If you downloaded in a browser, transfer the ZIP and `SHA256SUMS.txt` over SSH, then continue from the checksum step in the same directory with `zip` set as shown.

<a id="room"></a>
## 3. Start with the PC and phone at home

1. [Install the apps](USER-GUIDE.en.md#start), pair over your home network and try moving the cursor.
2. In Windows open **Settings → Away from home (Настройки → Доступ вне дома)**. Enter `wss://relay.example.com` with your hostname. Leave **Allow relay access (Разрешить доступ через посредника)** off and press **Save (Сохранить)**. Use only a WSS address without `/room/…`, user information or query parameters.
3. Choose **Export for server (Экспорт для сервера)**. Save a new `PocketLink-room.json` in a private folder. It holds a single room ID and key hash. The raw access key stays out of the export. Manual access details and QR screenshots are unsuitable substitutes.
4. Open PowerShell in that folder. Verify the Linux host and SSH fingerprint through a trusted channel. Copy the file to a fresh name after checking it is unused.

```powershell
scp -o StrictHostKeyChecking=ask .\PocketLink-room.json admin@linux-host:~/first-room.json
```

If Relay is already running, copy as `extra-room.json` and skip to [adding a room](#operations). Use `first-room.json` for the first installation.

<a id="install"></a>
## 4. Install Relay on Linux

For **A**, leave `proxy=caddy`. For **B**, change that line to `proxy=cloudflare` before running the block. The stock template defaults to Cloudflare. This block makes a copy using your selection. Relay must trust only the address header supplied by its local proxy.

```bash
(
  set -eu
  umask 077
  cd "$HOME/pocketlink-1.16.28/relay"
  proxy=caddy
  case "$proxy" in caddy|cloudflare) ;; *) exit 1 ;; esac
  reg=/etc/pocketlink-relay
  app=/opt/pocketlink-relay
  sudo test ! -e "$app"
  sudo test ! -e "$reg"
  sudo test ! -e /etc/systemd/system/pocketlink-relay.service
  test -x /usr/bin/node
  test -d node_modules/ws
  work=$(mktemp -d)
  chmod 600 "$HOME/first-room.json"
  node make-room.mjs --registry "$work/rooms.json" "$HOME/first-room.json"
  sed "s/^Environment=RELAY_PROXY=.*/Environment=RELAY_PROXY=$proxy/" deploy/pocketlink-relay.service > "$work/relay.service"
  grep -Fx "Environment=RELAY_PROXY=$proxy" "$work/relay.service"
  sudo useradd --system --user-group --home-dir /nonexistent --shell /usr/sbin/nologin pocketlink-relay
  sudo install -d -o root -g root -m 755 "$app"
  sudo cp -R -- *.mjs package*.json node_modules "$app/"
  sudo chown -R root:root "$app"
  sudo chmod -R u+rwX,go+rX,go-w "$app"
  sudo install -d -o root -g pocketlink-relay -m 750 "$reg"
  sudo install -o root -g pocketlink-relay -m 640 "$work/rooms.json" "$reg/rooms.json"
  sudo install -o root -g root -m 644 "$work/relay.service" /etc/systemd/system/pocketlink-relay.service
  sudo systemctl daemon-reload
  sudo systemctl enable --now pocketlink-relay
  sudo systemctl --no-pager status pocketlink-relay
)
```

The service runs under a dedicated account. Root owns the code and the service has read-only registry access. Confirm `active (running)`. If a directory or account already exists, inspect it instead of deleting it to rerun this block.

```bash
curl -sS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:47881/
sudo ss -ltnp 'sport = :47881'
```

Expect **404** at the root and a listener on **127.0.0.1:47881**. There is no landing page. Now choose just one of the following options.

<a id="caddy"></a>
## 5A. Caddy on a host with a public address

1. Point the hostname's A record at the public IPv4 address. Add AAAA only for reachable IPv6. In this example DNS points directly to Caddy, with no second proxy in front. A router port forward alone cannot overcome carrier-grade NAT.
2. On a new server, allow inbound TCP 80 and 443 **to Caddy**. At home, forward them to the Linux machine with a stable LAN address. Check the host firewall and any VPS network rules. See [Caddy's certificate issuance and renewal guide](https://caddyserver.com/docs/automatic-https).
3. If Caddy is already installed, skip package installation and use your active configuration path. Back it up. Append the dedicated block printed from `Caddyfile.example` and replace `relay.example.com`. Keep other sites intact. If another proxy owns 443, add equivalent rules for a separate hostname there or use option B.

```bash
sudo apt install caddy
cd "$HOME/pocketlink-1.16.28/relay"
cat deploy/Caddyfile.example
sudo cp -an /etc/caddy/Caddyfile "/etc/caddy/Caddyfile.before-pocketlink.$(date +%s)"
sudoedit /etc/caddy/Caddyfile
```

The template accepts WebSocket GET requests only on `/room/` with 32 lowercase hexadecimal characters. It overwrites `X-Real-IP` with the actual client address and proxies to loopback. Never pass a client-supplied value through. Keep browser login pages and CAPTCHA off this application route.

```bash
sudo caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile &&
  sudo systemctl reload caddy
sudo systemctl --no-pager status caddy
```

Check validation before reloading. On failure, restore your Caddyfile backup, validate again and check your other sites. Continue to the [phone test](#connect).

<a id="tunnel"></a>
## 5B. Cloudflare Tunnel without inbound ports

Check availability, [service terms](https://www.cloudflare.com/terms/) and limits on traffic type and volume. For sustained video or large transfers, consider option A on a host you control. The tunnel routes traffic through a third party.

1. Add your domain to your account. Install `cloudflared` using the [official repository and locally managed tunnel guide](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/do-more-with-tunnels/local-management/create-local-tunnel/). This example requires `/usr/bin/cloudflared`, outbound port 7844 to Cloudflare and an unused hostname. No inbound port forwarding is required.
2. In a trusted session as your regular user, create a dedicated tunnel and authorize in the Cloudflare page. Keep tunnels serving other applications unchanged. Here we use a new tunnel named `pocketlink`.

```bash
cloudflared tunnel login
cloudflared tunnel create pocketlink
cloudflared tunnel route dns pocketlink relay.example.com
```

3. Set `uuid=` to the UUID printed at creation and `domain=` to the same hostname you registered. The block expects the tunnel credential file under `~/.cloudflared`. If you created the tunnel on a different machine, securely transfer only its `<UUID>.json`. The service does not need the account-wide `cert.pem`. Protect it separately as an administrative key.

```bash
(
  set -eu
  umask 077
  cd "$HOME/pocketlink-1.16.28/relay"
  uuid='REPLACE-WITH-TUNNEL-UUID'
  domain='relay.example.com'
  printf '%s\n' "$uuid" | grep -Eq '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$'
  printf '%s\n' "$domain" | grep -Eq '^[a-z0-9.-]+$'
  test "$domain" != relay.example.com
  test -x /usr/bin/cloudflared
  src="$HOME/.cloudflared/$uuid.json"
  test -s "$src"
  dst=/etc/pocketlink-tunnel
  sudo test ! -e "$dst"
  sudo test ! -e /etc/systemd/system/pocketlink-tunnel.service
  work=$(mktemp -d)
  sed -e "s/<UUID>/$uuid/g" -e "s/relay\.example\.com/$domain/g" deploy/cloudflared.yml.example > "$work/config.yml"
  sudo useradd --system --user-group --home-dir /nonexistent --shell /usr/sbin/nologin pocketlink-tunnel
  sudo install -d -o root -g pocketlink-tunnel -m 750 "$dst"
  sudo install -o root -g pocketlink-tunnel -m 640 "$src" "$dst/$uuid.json"
  sudo install -o root -g pocketlink-tunnel -m 640 "$work/config.yml" "$dst/config.yml"
  sudo -u pocketlink-tunnel /usr/bin/cloudflared tunnel --config "$dst/config.yml" ingress validate
  sudo install -o root -g root -m 644 deploy/pocketlink-tunnel.service.example /etc/systemd/system/pocketlink-tunnel.service
  sudo systemctl daemon-reload
  sudo systemctl enable --now pocketlink-tunnel
  sudo systemctl --no-pager status pocketlink-tunnel
)
```

4. Verify that both services show `active (running)`, WebSockets work and Relay uses `RELAY_PROXY=cloudflare`. Use an application hostname without interactive web login. Leave other sites' protections in place. Check `sudo journalctl -u pocketlink-tunnel -n 25 --no-pager`.

<a id="connect"></a>
## 6. Connect the phone and verify over cellular

Try this on another network using your actual hostname. Leave certificate validation enabled.

```bash
curl -sS -o /dev/null -w '%{http_code}\n' https://relay.example.com/
```

A **404** at the root is expected. It cannot verify WebSockets. Complete the end-to-end test in the apps.

1. With the phone still connected over the LAN, enable **Allow relay access (Разрешить доступ через посредника) → Save (Сохранить)** on Windows. Wait for the phone-waiting status. Leave PocketLink running in the tray.
2. Select **QR for phone (QR для телефона)**. On Android open the correct PC card → **Internet access (Доступ через интернет) → Scan PC QR (Сканировать QR с ПК)**. Check the hostname, enable **Allow internet access (Разрешить доступ через интернет)**, then **Save settings (Сохранить параметры)**. The code is specific to this pair and expires after two minutes.
3. **Turn Wi-Fi off on the phone.** Verify cellular internet and rule out Ethernet, USB tethering or a VPN back to the home LAN. If needed, enable **Relay only (Только через посредника)** for this PC. Reconnect and confirm the relay route in PocketLink.
4. Open an empty Notepad window, type a few words, transfer a small test file and check its contents. Try the screen at a low quality setting. Mobile data charges may apply.
5. Restore Wi-Fi and automatic route selection. Check that the direct route works at home. If your router lacks NAT loopback, Windows itself may be unable to reach the public name from home. Point the same hostname at the LAN address of Caddy in local DNS while keeping certificate hostname verification.

You can stop here if this works. To wake a PC from sleep, continue with [Wake Helper](WAKE-ON-LAN.en.md). Windows needs a signed-in session with PocketLink running after wake. Relay cannot launch the app before sign-in.

<a id="operations"></a>
## 7. Other computers, revocation and maintenance

### Add a PC or a helper

Keep each original single-room export in private storage under a descriptive name. You can later remove that exact entry. The registry accepts 1–128 entries. The number of simultaneously active rooms has a separate limit. Only one administrator should edit the registry at a time.

Export the **other** PC's room following [step 3](#room) or get the [helper export](WAKE-ON-LAN.en.md#registry). Store any previous export privately, then transfer the new one as `~/extra-room.json`. Verify its origin. In this block `make-room.mjs` merges both inputs, preserves the existing entries and rejects duplicates. It generates a new file independently of the live registry.

```bash
(
  set -eu
  umask 077
  reg=/etc/pocketlink-relay
  work=$(mktemp -d)
  sudo cat "$reg/rooms.json" > "$work/base.json"
  chmod 600 "$HOME/extra-room.json"
  node /opt/pocketlink-relay/make-room.mjs --registry "$work/merged.json" "$work/base.json" "$HOME/extra-room.json"
  sudo cmp -s "$work/base.json" "$reg/rooms.json"
  backup="$reg/rooms.json.$(date +%Y%m%d-%H%M%S)"
  sudo test ! -e "$backup"
  sudo cp -p "$reg/rooms.json" "$backup"
  printf '%s\n' "$backup"
  sudo install -o root -g pocketlink-relay -m 640 "$work/merged.json" "$reg/rooms.new"
  sudo mv "$reg/rooms.new" "$reg/rooms.json"
  sudo systemctl reload pocketlink-relay
  sudo journalctl -u pocketlink-relay --since "1 minute ago" --no-pager
)
```

Look for a backup path and a **fresh** `relay.registry loaded count=… disconnected=…` log line with the expected total. Reusing the same export produces a duplicate error. Keep the existing registry intact when this happens. For an additional PC, get the QR from that PC. For another phone, create its own LAN pairing and QR. Never copy another phone's settings.

### Cut off access

- Lost phone — revoke it under **Devices → Devices and permissions (Устройства → Устройства и разрешения)** on every affected computer. If applicable, [revoke the helper permission too](WAKE-ON-LAN.en.md#revoke). Removing local phone settings leaves server trust in place.
- Temporarily disable internet control — turn off **Allow relay access (Разрешить доступ через посредника)** in Windows, save and check the connection status.
- To remove one of several rooms, copy **its original single-entry export** to `~/revoke-room.json`. This block verifies both the ID and the hash, refuses to remove the last room and keeps credentials out of output.

```bash
(
  set -eu
  umask 077
  reg=/etc/pocketlink-relay
  work=$(mktemp -d)
  sudo cat "$reg/rooms.json" > "$work/base.json"
  cd /opt/pocketlink-relay
  node --input-type=module - "$work/base.json" "$HOME/revoke-room.json" "$work/edited.json" <<'JS'
import {loadRooms} from './guard.mjs'
import {writeFileSync} from 'node:fs'
const [registry, file, out] = process.argv.slice(2)
const rooms = loadRooms(registry), target = loadRooms(file)
if (target.size !== 1 || rooms.size <= 1) throw Error('Expected one export and at least two active entries')
const [[id, hash]] = target
if (!rooms.get(id)?.equals(hash)) throw Error('Room does not match')
rooms.delete(id)
const entries = [...rooms].map(([key, value]) => [key, value.toString('hex')])
writeFileSync(out, JSON.stringify(Object.fromEntries(entries)), {flag:'wx', mode:0o600})
JS
  node /opt/pocketlink-relay/make-room.mjs --registry "$work/checked.json" "$work/edited.json"
  sudo cmp -s "$work/base.json" "$reg/rooms.json"
  backup="$reg/rooms.json.$(date +%Y%m%d-%H%M%S)"
  sudo test ! -e "$backup"
  sudo cp -p "$reg/rooms.json" "$backup"
  printf '%s\n' "$backup"
  sudo install -o root -g pocketlink-relay -m 640 "$work/checked.json" "$reg/rooms.new"
  sudo mv "$reg/rooms.new" "$reg/rooms.json"
  sudo systemctl reload pocketlink-relay
  sudo journalctl -u pocketlink-relay --since "1 minute ago" --no-pager
)
```

Verify the lower `count` and disconnection of the affected session. If the sole room is no longer needed, stop the service with `sudo systemctl disable --now pocketlink-relay`, then disable only its hostname or dedicated tunnel. An empty registry is invalid. Changing DNS or re-exporting the same hash does not rotate a leaked key. Retire a compromised room until new credentials are available and revoke affected device pairings. Keep other PC settings intact.

### Backups, recovery and upgrades

- Protect copies of `/etc/pocketlink-relay/rooms.json`, the unit and overrides, gateway settings and tunnel credentials. The helper requires a separate complete identity backup. Room hashes cannot restore lost client keys. Restrict access to staging files and remove only temporary copies you created after verification.
- `relay.registry rejected` means the last good registry is still active **in memory**. Fix the disk copy before restarting. Substitute the printed filename below to restore a verified backup. Avoid restoring revoked or compromised entries.

```bash
(
  set -eu
  reg=/etc/pocketlink-relay
  backup="$reg/rooms.json.YYYYMMDD-HHMMSS"
  sudo test -f "$backup"
  sudo install -o root -g pocketlink-relay -m 640 "$backup" "$reg/rooms.restore"
  sudo mv "$reg/rooms.restore" "$reg/rooms.json"
  sudo systemctl reload pocketlink-relay
  sudo journalctl -u pocketlink-relay -n 8 --no-pager
)
```

- To upgrade, download the new release into a different directory, verify its digest, run `npm ci` and the tests. Prepare a new, service-read-only directory of code and dependencies as in step 4. Compare the unit templates and keep your own proxy and registry settings. During a maintenance window, stop the service, replace just the code directory and keep the previous one available. Run `sudo systemctl daemon-reload` if the unit changed. Start the service and repeat step 6. Restore the previous directory and matching unit if checks fail. Never run two instances on the same port.
- When retiring an installation, disable only the services, DNS record and virtual host dedicated to PocketLink. Keep your backups and check other sites.

<a id="diagnostics"></a>
## 8. Troubleshooting

```bash
sudo systemctl is-active pocketlink-relay
sudo journalctl -u pocketlink-relay -n 30 --no-pager
timedatectl status
```

| Symptom | Check |
| --- | --- |
| Service exits at startup | Node.js path, `node_modules/ws`, registry readability for `pocketlink-relay`, a free local port, valid `RELAY_PROXY` |
| DNS, clock or certificate error | Hostname in both clients, A/AAAA records, time, expiry and certificate chain. Keep TLS checks enabled |
| 404 in the app or 400 at negotiation | Use WSS without a custom path. Preserve the WebSocket path and headers in the proxy. A regular browser tab cannot test this route |
| 403 | Compare the latest PC export with its registry entry. Check for swapped PC and helper rooms or external access rules |
| 409 | Another PC or phone has taken that role, or the previous session is closing. Disconnect the extra client and let the old session end |
| 429 | Stop retrying for at least a minute. Check credentials, the actual client IP header and peers sharing one address |
| 502, 503 or tunnel disconnect | Local port, proxy and Relay status, socket and room limits, tunnel provider availability |
| Wi-Fi works but mobile data fails | Confirm Wi-Fi is off, cellular internet works, the route and VPN are correct, internet access is enabled at both ends and the PC is awake |
| Pointer works but video stutters | Pause large transfers, reduce quality, check PC upload, latency and server limits. A nearby speed test does not measure the whole relay path |
| Sleeping PC disappeared | Requires a [Wake Helper](WAKE-ON-LAN.en.md), a WoL-capable network adapter and standby power |

### Capacity and protection

The sample service allows up to 64 sockets and 8 active rooms, refills the per-address connection budget at 60 attempts per minute and temporarily blocks for 60 seconds after 8 authentication failures. IPv6 addresses share a /64 budget. The **aggregate across all rooms in both directions** is capped at 8 MiB/s (about 67 Mb/s before overhead). A per-stream limit of 32 MiB/s does not override the aggregate. Concurrent transfers share this capacity.

Application limits help contain memory use, repeated connection attempts and bandwidth used by Relay itself. They cannot guarantee availability under a DDoS that saturates the upstream link. Choose suitable upstream protection, expose only required services, keep software up to date and monitor latency, traffic and other sites. Never test protection by attacking the server. To adjust limits use `sudo systemctl edit pocketlink-relay` with a `[Service]` section and individual `Environment=NAME=value` lines from the template. After restarting, test both networks.
