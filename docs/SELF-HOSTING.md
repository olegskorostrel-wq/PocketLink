# Свой сервер PocketLink

**Русский** · [English](SELF-HOSTING.en.md) · [Приложение](USER-GUIDE.md) · [Скачать](../README.md#download) · [Включение спящего ПК](WAKE-ON-LAN.md)

**Результат** — телефон с выключенным Wi-Fi управляет вашим Windows-ПК через мобильную сеть. Публичный адрес получает только шлюз. Телефон и ПК сами устанавливают исходящие соединения. Для управления дома в одной сети этот сервер не нужен.

| Шаг | Что сделать |
| --- | --- |
| 1 | [Выбрать размещение и способ подключения](#plan) |
| 2 | [Скачать и проверить сервер](#package) |
| 3 | [Получить файл комнаты Windows](#room) |
| 4 | [Установить Relay](#install) |
| 5 | Выбрать **один** вариант — [Caddy](#caddy) или [Cloudflare Tunnel](#tunnel) |
| 6 | [Подключить устройство и проверить мобильную сеть](#connect) |
| 7 | [Добавить ещё один ПК, отозвать доступ и восстановить резервную копию](#operations) |
| 8 | [Разобраться с ошибками и ограничениями](#diagnostics) |

<a id="plan"></a>
## 1. Что потребуется

```text
Android ── WSS ──▶ домен:443 ──▶ Caddy или cloudflared ──▶ Relay (127.0.0.1:47881)
Windows ── WSS ──▶ тот же домен                                 │
Сервер пробуждения (по желанию) ── WSS ──▶ отдельная комната ───┘
```

**Relay** соединяет две стороны одной комнаты. Он не хранит фотографии и не заменяет облачный диск. На каждый Windows-ПК нужен один экспорт комнаты. В одной комнате одновременно работают один ПК и один удалённый телефон. Для включения спящего ПК нужен отдельный [помощник в домашней сети](WAKE-ON-LAN.md). Его комната отличается от комнаты Windows.

| Где размещать | Что выбрать | Что проверить заранее |
| --- | --- | --- |
| Домашний мини-ПК или ноутбук с публичным адресом, VPS | [А. Caddy](#caddy) | Своё DNS-имя, входящие TCP 80 и 443 до Caddy, доступ к DNS. Для динамического адреса нужен обновляемый DNS |
| За CGNAT, входящие подключения запрещены | [Б. Cloudflare Tunnel](#tunnel) или VPS с Caddy | Для туннеля нужны домен в Cloudflare, доступ к сервису из обеих сетей и разрешённые исходящие соединения |
| Уже есть сайт или Nextcloud на 443 | Новый поддомен в существующем прокси либо отдельный туннель | Сохраните текущие настройки. Не заменяйте чужой сайт и не запускайте два сервера на одном адресе и порту |

Ниже — чистая установка на **Debian 13 с systemd**, Bash, sudo и SSH. Запускайте команды от обычного администратора в его домашнем каталоге. Блоки PowerShell выполняются на Windows. Замените `admin`, `linux-host` и `relay.example.com` своими значениями. Машина с Relay должна оставаться включённой. Обычный Android-телефон без Linux с systemd не подходит для этих команд.

**Граница доверия.** Посредник проверяет комнату по хешу. Windows и Android дополнительно проверяют защищённую сессию сопряжённых устройств. Узел завершения WSS и сам Relay могут видеть адреса, путь комнаты, заголовок с ключом, время и объём передачи. Доверяйте владельцу сервера и выбранному прокси. Не включайте запись заголовков, URL комнат и содержимого соединений в логи. Не отправляйте QR, пароль SSH, ключи или реестр в GitHub, чат и публичные сервисы проверки.

**Ничего не пробрасывайте на Windows-ПК.** Не публикуйте порты управления, обнаружения, браузерного расширения, ADB, UDP Wake-on-LAN, помощника или `47881`. Relay принимает соединения только через локальный прокси. Для администрирования оставьте проверенный защищённый доступ. Не меняйте правила SSH вслепую.

<a id="package"></a>
## 2. Загрузка и проверка

В [архиве сервера](https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.25-preview/PocketLink-Wake-Helper-1.0.0-sources.zip) есть **Relay 1.3.1**, **Wake Helper 1.0.0**, шаблоны служб, тесты и эти руководства. Номер в имени архива относится к помощнику. Используйте [именно этот выпуск](https://github.com/olegskorostrel-wq/PocketLink/releases/tag/v1.16.25-preview) для Android 1.16.25 и Windows 1.14.23. В архиве обновлены руководства и снимки экрана. Если Relay 1.3.1 и Wake Helper 1.0.0 уже настроены, сохраните текущую установку, комнаты и сопряжения. Команды ниже предназначены для новой установки.

```bash
sudo apt update
sudo apt install ca-certificates curl unzip nodejs npm openssl
/usr/bin/node --version
npm --version
```

Проверьте, что `/usr/bin/node` — современная версия Node.js с исправлениями безопасности от поставщика. Для приведённых команд используйте как минимум 20.11 с действующей поддержкой дистрибутива либо [поддерживаемую LTS-версию Node.js](https://nodejs.org/en/about/previous-releases). Если пользуетесь другой установкой, проверьте пути в службах. Менеджер версий из домашнего каталога службе с `ProtectHome=true` недоступен. [Пакет Debian 13](https://packages.debian.org/trixie/nodejs).

Следующий блок создаёт новый каталог. Если он уже существует, остановитесь, не затирайте действующую установку. Сверьте хеш также с SHA-256 актива на странице GitHub. Контрольная сумма из того же источника помогает заметить повреждение при загрузке.

```bash
(
  set -eu
  umask 077
  mkdir "$HOME/pocketlink-1.16.25"
  cd "$HOME/pocketlink-1.16.25"
  base='https://github.com/olegskorostrel-wq/PocketLink/releases/download/v1.16.25-preview'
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

Ожидайте `OK` у архива, строки `PASS` и завершение без ошибок. Тесты используют временные комнаты, локальные порты и тестовый сертификат. Они не подтверждают работу вашего публичного DNS, сети оператора или сетевой карты. Если есть ошибка, не переходите к установке службы. Если скачали файлы в браузере, перенесите ZIP и `SHA256SUMS.txt` по SSH, затем выполните блок с шага проверки контрольной суммы в том же каталоге.

<a id="room"></a>
## 3. Сначала Windows и телефон дома

1. Установите [приложения](USER-GUIDE.md#start). Создайте обычную пару в домашней сети и проверьте движение курсора.
2. В PocketLink Windows откройте **Настройки → Доступ вне дома**. Введите `wss://relay.example.com` со своим доменом. Оставьте **Разрешить доступ через посредника** выключенным, нажмите **Сохранить**. Нужен только адрес WSS, без `/room/…`, логина и строки запроса.
3. Нажмите **Экспорт для сервера** и сохраните новый `PocketLink-room.json` в приватную папку. Внутри одна запись — идентификатор комнаты и хеш ключа. Файл не содержит открытый ключ доступа. Не используйте вместо него ручные реквизиты подключения или снимок QR.
4. Откройте PowerShell в папке экспорта, проверьте имя и SSH-отпечаток Linux-машины по своему каналу. Скопируйте файл под новым именем. Убедитесь, что такого файла ещё нет.

```powershell
scp -o StrictHostKeyChecking=ask .\PocketLink-room.json admin@linux-host:~/first-room.json
```

Если Relay уже работает, сразу переходите к [добавлению комнаты](#operations), скопировав экспорт под именем `extra-room.json`. Для первой установки используйте `first-room.json`.

<a id="install"></a>
## 4. Установка Relay на Linux

Для **А** оставьте `proxy=caddy`. Для **Б** перед запуском замените строку на `proxy=cloudflare`. Шаблон службы в исходниках по умолчанию использует Cloudflare. Скрипт ниже создаёт для вас копию с выбранным значением. Relay должен доверять только заголовку адреса от своего локального прокси.

```bash
(
  set -eu
  umask 077
  cd "$HOME/pocketlink-1.16.25/relay"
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

Служба работает под отдельной учётной записью, код принадлежит root, реестр доступен службе только для чтения. Убедитесь, что видите `active (running)`. Если блок остановился на проверке существующего пути или пользователя, изучите нынешнюю установку. Не удаляйте каталоги для повторного запуска.

```bash
curl -sS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:47881/
sudo ss -ltnp 'sport = :47881'
```

Нормальный результат — **404** от корня и прослушивание **127.0.0.1:47881**. Обычной стартовой веб-страницы у Relay нет. Теперь выберите только одну из двух схем.

<a id="caddy"></a>
## 5А. Caddy на сервере с публичным адресом

1. Направьте A-запись поддомена на внешний IPv4 сервера. Добавляйте AAAA только при работающем входящем IPv6. Для этого примера DNS должен вести прямо к Caddy, без дополнительного обратного прокси. Если у провайдера CGNAT, проброс одного порта на домашнем роутере задачу не решит.
2. Для свежего сервера откройте входящие TCP 80 и 443 **до Caddy**. При домашнем NAT направьте их на Linux-хост со стабильным локальным адресом. Проверьте и межсетевой экран хоста, и сетевые правила VPS. [Как Caddy получает и продлевает сертификат](https://caddyserver.com/docs/automatic-https).
3. Если Caddy уже работает, пропустите установку пакета. Используйте действующий путь конфигурации. Сделайте резервную копию, добавьте отдельный блок из `Caddyfile.example` и замените `relay.example.com`. Другие блоки оставьте на месте. Если 443 уже принадлежит другому прокси, используйте его с отдельным хостом и эквивалентными правилами либо вариант Б.

```bash
sudo apt install caddy
cd "$HOME/pocketlink-1.16.25/relay"
cat deploy/Caddyfile.example
sudo cp -an /etc/caddy/Caddyfile "/etc/caddy/Caddyfile.before-pocketlink.$(date +%s)"
sudoedit /etc/caddy/Caddyfile
```

Шаблон пропускает только WebSocket-запросы GET к `/room/` с 32 строчными шестнадцатеричными символами, заменяет `X-Real-IP` адресом клиента и отправляет их на loopback. Не копируйте пользовательское значение этого заголовка. Не включайте веб-авторизацию или CAPTCHA на маршруте приложения.

```bash
sudo caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile &&
  sudo systemctl reload caddy
sudo systemctl --no-pager status caddy
```

Проверяйте `validate` до перезагрузки. При ошибке верните свою копию Caddyfile, повторите проверку, убедитесь в доступности прежних сайтов. Далее — [проверка с телефона](#connect).

<a id="tunnel"></a>
## 5Б. Cloudflare Tunnel при отсутствии входящих портов

Проверьте доступность Cloudflare, [условия сервиса](https://www.cloudflare.com/terms/) и ограничения на объём и тип трафика. Если планируется постоянное видео или крупные передачи, оцените вариант А на собственном хосте. Сетевой маршрут проходит через внешнего оператора.

1. Добавьте домен в свой аккаунт. Установите `cloudflared` из [официального репозитория и инструкции для локального туннеля](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/do-more-with-tunnels/local-management/create-local-tunnel/). Для примера нужен `/usr/bin/cloudflared`, выход к Cloudflare на порт 7844 и свободное DNS-имя. Проброс входящих портов не нужен.
2. Создайте выделенный туннель в доверенной сессии от своего обычного пользователя. Авторизуйтесь в открывшейся странице Cloudflare. Если туннель уже используется для другого приложения, не переписывайте его настройки. Ниже выбран новый туннель с именем `pocketlink`.

```bash
cloudflared tunnel login
cloudflared tunnel create pocketlink
cloudflared tunnel route dns pocketlink relay.example.com
```

3. Укажите UUID из результата создания и тот же поддомен в строках `uuid=` и `domain=`. Скрипт ожидает файл учётных данных туннеля в `~/.cloudflared`. Если вы создавали туннель с другого компьютера, по защищённому каналу перенесите только его `<UUID>.json`. Сертификат аккаунта `cert.pem` службе не нужен. Храните его отдельно, как административный ключ.

```bash
(
  set -eu
  umask 077
  cd "$HOME/pocketlink-1.16.25/relay"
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

4. Проверьте `active (running)` у обеих служб, работающие WebSockets и `RELAY_PROXY=cloudflare` у Relay. На поддомене приложения не должно быть интерактивного входа в браузере. Для других сайтов не ослабляйте защиту. Для проверки используйте команду `sudo journalctl -u pocketlink-tunnel -n 25 --no-pager`.

<a id="connect"></a>
## 6. Телефон, Windows и реальная проверка вне дома

Проверьте с другой сети, заменив имя. Не отключайте проверку сертификатов.

```bash
curl -sS -o /dev/null -w '%{http_code}\n' https://relay.example.com/
```

**404** на корне допустим, но сам по себе не доказывает работу WebSocket. Окончательная проверка проходит в приложении.

1. Пока телефон и Windows соединены напрямую, включите в Windows **Разрешить доступ через посредника → Сохранить**. Дождитесь ожидания телефона. Оставьте PocketLink в трее.
2. Выберите **QR для телефона**. На Android в карточке нужного компьютера откройте **Доступ через интернет → Сканировать QR с ПК**. Сверьте поддомен, включите **Разрешить доступ через интернет**, нажмите **Сохранить параметры**. Код привязан к этой паре и действует две минуты.
3. **Выключите Wi-Fi на телефоне.** Проверьте, что мобильная сеть работает, нет подключения Ethernet, USB-модема или VPN с маршрутом в домашнюю сеть. При необходимости для этого ПК включите **Только через посредника**. Переподключитесь и проверьте именно статус посредника.
4. Откройте пустой Блокнот, введите пару слов, передайте небольшой пробный файл и проверьте содержимое. После этого проверьте экран с экономичным качеством. Мобильный оператор учитывает трафик.
5. Верните Wi-Fi и обычный режим выбора сети. Дома проверьте прямое подключение. Если роутер не поддерживает обращение к собственному внешнему адресу из LAN, Windows тоже может не видеть Relay. Настройте внутренний DNS для того же имени на локальный адрес Caddy, сохраняя проверку имени сертификата.

Если всё работает, остановитесь здесь. Для включения ПК после сна переходите к [Wake Helper](WAKE-ON-LAN.md). После пробуждения Windows должна войти в сеанс с работающим PocketLink. Один Relay не запускает программу до входа в систему.

<a id="operations"></a>
## 7. Другие компьютеры, отзыв и обслуживание

### Добавить ПК или помощника

Сохраните исходные файлы комнат по отдельности под понятными именами в закрытом архиве. Они пригодятся для удаления ровно одной записи. Зарегистрировать можно 1–128 записей, число одновременно активных комнат ограничено отдельно. Все операции с реестром выполняйте по одной, не параллельно.

Экспортируйте комнату **другого** ПК по [шагу 3](#room) или получите [экспорт помощника](WAKE-ON-LAN.md#registry). Передайте на сервер как `~/extra-room.json`, предварительно убрав предыдущий экспорт в своё приватное хранилище. Проверьте происхождение файла. В блоке ниже `make-room.mjs` объединяет обе записи, сохраняет остальные и отклоняет дубликаты. Файл создаётся отдельно от действующего реестра.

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

Должны появиться путь резервной копии и **новая** строка `relay.registry loaded count=… disconnected=…` с ожидаемым количеством. Повторный запуск с тем же экспортом вернёт ошибку дубликата. Это не повод заменять реестр одной комнатой. После добавления ПК получите новый QR именно на нём. Для второго телефона создайте отдельную пару и QR в LAN, не копируйте настройки первого телефона.

### Закрыть доступ

- Отвязать потерянный телефон — отзовите его в **Устройства → Устройства и разрешения** на каждом ПК. При наличии помощника [отзовите и его разрешение](WAKE-ON-LAN.md#revoke). Удаление настроек только на телефоне не отзывает доверие на сервере.
- Временно запретить интернет-доступ у ПК — выключите **Разрешить доступ через посредника** в Windows, сохраните и проверьте состояние подключения.
- Для исключения одной комнаты из нескольких скопируйте **её собственный первоначальный экспорт с одной записью** в `~/revoke-room.json`. Следующий блок проверяет совпадение ID и хеша, отказывается удалить последнюю комнату и не печатает реквизиты.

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

Проверьте уменьшение `count` и отключение затронутого соединения. Если это единственная комната и доступ больше не нужен, остановите `sudo systemctl disable --now pocketlink-relay`, затем отключите только её поддомен или выделенный туннель. Пустой реестр не допускается. Смена DNS или повторный экспорт того же хеша не меняет скомпрометированный ключ. При утечке выведите комнату из эксплуатации до получения новых реквизитов и отзовите затронутые пары. Не стирайте все настройки ПК.

### Резервные копии, восстановление, обновления

- Защитите копии `/etc/pocketlink-relay/rooms.json`, службы и её переопределений, конфигурации прокси и файлов туннеля. Для помощника нужна отдельная копия всей идентичности. Хеши комнат не позволяют восстановить утраченные ключи клиентов. Ограничьте доступ к подготовленным файлам, удалите только свои временные копии после проверки.
- `relay.registry rejected` означает, что Relay сохранил предыдущий реестр **в памяти**. До перезапуска исправьте файл на диске. Чтобы вернуть проверенную копию, подставьте имя из вывода операции. Не восстанавливайте отозванные или скомпрометированные комнаты.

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

- Для обновления скачайте новый выпуск в отдельный каталог, проверьте хеш, запустите `npm ci` и тесты. Подготовьте новый неизменяемый для службы каталог кода с зависимостями, как на шаге 4. Сравните шаблоны служб, сохраните свой прокси и реестр. В согласованное время остановите службу, замените только каталог кода, оставив предыдущий для отката. При изменении unit-файла выполните `sudo systemctl daemon-reload`. Запустите службу и повторите шаг 6. При ошибке верните старый каталог и соответствующий unit-файл. Не запускайте две копии на одном порту.
- Для полного завершения работы отключайте только созданные для PocketLink службы, запись DNS и отдельный виртуальный хост. Сохраните резервные копии и проверьте другие сайты.

<a id="diagnostics"></a>
## 8. Диагностика

```bash
sudo systemctl is-active pocketlink-relay
sudo journalctl -u pocketlink-relay -n 30 --no-pager
timedatectl status
```

| Что произошло | Что проверить |
| --- | --- |
| Служба сразу завершается | Указанный путь к Node.js, наличие `node_modules/ws`, чтение реестра пользователем `pocketlink-relay`, свободный локальный порт и допустимый `RELAY_PROXY` |
| Ошибка DNS, времени или сертификата | Сравните поддомен в обоих клиентах, A/AAAA, часы, срок действия и цепочку сертификата. Не отключайте TLS |
| 404 в приложении или 400 при согласовании | Должен быть WSS без добавленного пути. Прокси должен сохранить путь и заголовки WebSocket. Тест в обычной вкладке браузера здесь не подходит |
| 403 | Сравните последний экспорт этого ПК с записью в реестре. Проверьте, не перепутали ли комнаты помощника и ПК. Проверьте внешние правила доступа |
| 409 | Место ПК или телефона уже занято, либо предыдущая сессия закрывается. Отключите лишний клиент и дождитесь завершения старого соединения |
| 429 | Подождите не менее минуты без новых попыток. Проверьте ошибку ключа, заголовок реального IP и количество клиентов за одним адресом |
| 502, 503 или обрыв туннеля | Локальный порт, статус прокси и Relay, лимиты соединений и комнат, доступность провайдера туннеля |
| По Wi-Fi всё хорошо, по мобильной сети нет | Проверьте закрытый Wi-Fi, работоспособность интернета у оператора, маршрут, VPN, включённый доступ на обеих сторонах и запущенный ПК |
| Курсор работает, изображение заикается | Остановите крупные передачи, уменьшите качество, проверьте исходящую скорость ПК, задержку и ограничения сервера. Измерение до ближайшего тестового узла не показывает весь путь до посредника |
| ПК уснул и пропал | Нужен отдельный [помощник пробуждения](WAKE-ON-LAN.md), сетевая карта с WoL и питание ПК |

### Нагрузка и защита

В шаблоне службы — максимум 64 сокета, 8 одновременных комнат, лимит попыток соединения с пополнением 60 в минуту на адрес, временная блокировка на 60 секунд после 8 ошибок авторизации. У IPv6 учитывается сеть /64. Общая пропускная способность для всех комнат **в обе стороны суммарно** ограничена 8 МиБ/с (около 67 Мбит/с до накладных расходов). Ограничение отдельного потока 32 МиБ/с не отменяет общего. При нескольких передачах они делят канал.

Ограничения приложения помогают сдерживать расход памяти, частые подключения и перегрузку канала самим Relay. Они не гарантируют доступность при DDoS, который забивает внешний канал ещё до сервера. Выбирайте провайдера с подходящей защитой, ограничьте входящие службы, обновляйте систему и следите за задержками, трафиком и доступностью других сервисов. Не проверяйте защиту нагрузочной атакой. Для изменений используйте `sudo systemctl edit pocketlink-relay`, секцию `[Service]` и отдельные строки `Environment=ИМЯ=значение` из шаблона. После перезапуска проверьте обе сети.
