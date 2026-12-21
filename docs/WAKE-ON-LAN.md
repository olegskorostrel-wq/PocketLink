# Как включить ПК с телефона

**Русский** · [English](WAKE-ON-LAN.en.md) · [Руководство](USER-GUIDE.md) · [Сервер Relay](SELF-HOSTING.md) · [Скачать](../README.md#download)

**Дома** телефон может отправить пакет Wake-on-LAN прямо в локальную сеть. **Вне дома** нужен включённый Linux-хост в сети компьютера и настроенный Relay. Один и тот же домашний сервер может выполнять обе роли. Публичный VPS может быть посредником, но обычно не видит локальную сеть спящего ПК.

[Проверить ПК](#pc) · [Установить помощник](#install) · [Разрешить компьютеры](#targets) · [Добавить комнату](#registry) · [Показать QR](#pair) · [Проверить пробуждение](#test) · [Отозвать доступ](#revoke) · [Ошибки](#help)

<a id="pc"></a>
## 1. Сначала проверьте пробуждение дома

1. Соедините ПК с роутером или коммутатором через Ethernet. Оставьте питание сетевой карты в режиме сна. В UEFI по инструкции к плате включите Wake-on-LAN или пробуждение по PCIe. Названия зависят от платы. Не меняйте остальные параметры наугад.
2. В диспетчере устройств Windows откройте свойства **проводного** адаптера. Если доступны, включите **Wake on Magic Packet** и разрешение адаптеру выводить ПК из сна. Для пробуждения только специальным пакетом используйте соответствующий флажок. Запишите исходные значения.
3. В PowerShell определите физический адаптер со статусом `Up`, его MAC, IPv4 и длину префикса той же сети. Не берите адрес VPN, Wi-Fi или виртуального коммутатора. Последняя команда показывает устройства, которым Windows разрешила пробуждение.

```powershell
Get-NetAdapter -Physical | Select-Object Name, Status, MacAddress, LinkSpeed
Get-NetIPAddress -AddressFamily IPv4 | Select-Object InterfaceAlias, IPAddress, PrefixLength
powercfg.exe /devicequery wake_armed
```

4. Сохраните ПК в PocketLink [обычным сопряжением](USER-GUIDE.md#start). Убедитесь, что в Windows работает PocketLink. Дайте телефону подключиться к ПК по LAN. Сохраните документы и переведите ПК в сон только когда это безопасно.
5. Подключите телефон к домашнему Wi-Fi. Откройте **Управление → Питание → Включить по сети (Wake-on-LAN)** и при необходимости выберите ПК. Проверьте, что он действительно проснулся. Если требуется только домашнее управление, на этом всё.

Начинайте со сна. После полного выключения поддержка зависит от платы, драйвера и состояния питания. Успех при сне не доказывает запуск после завершения работы. См. [описание режимов пробуждения Microsoft](https://learn.microsoft.com/en-us/troubleshoot/windows-client/setup-upgrade-and-drivers/wake-on-lan-feature). Если локальный пакет не помогает, сначала разберитесь с аппаратной частью и изоляцией Wi-Fi.

<a id="install"></a>
## 2. Установите Wake Helper 1.0.0 на домашний Linux-хост

Помощник принимает только разрешённые запросы и посылает пакет выбранной сетевой карте. Он не даёт доступ к рабочему столу. Для работы вне дома сначала подключите бодрствующий ПК и телефон через [свой Relay](SELF-HOSTING.md#connect).

- Поставьте домашний Debian-хост в ту же широковещательную сеть, что и ПК. Убедитесь, что он сам не засыпает. Закрепите в DHCP адреса помощника и ПК. Сверьте локальные адреса и префикс.
- Выполните [загрузку и проверку архива](SELF-HOSTING.md#package) **на домашнем хосте**, если там ещё нет распакованного и проверенного каталога. Не нужно ставить второй Relay, если используете VPS.
- Команды ниже рассчитаны на Bash, systemd и чистую установку. Работайте от того же обычного пользователя с sudo. Не меняйте существующую идентичность.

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

Служба получает отдельную учётную запись. В `/var/lib/pocketlink-helper` создаются ключ, сертификат и настройки. Каталог принадлежит `pocketlink-helper` с режимом `0700`, файлы состояния — `0600`. Никогда не публикуйте содержимое каталога. Не запускайте `init` повторно для обновления.

<a id="targets"></a>
## 3. Разрешите свой компьютер

Пример оставляет помощник на `127.0.0.1:48205`. Входящие запросы идут через Relay, рассылка WoL идёт с Ethernet Linux-хоста. Внешний доступ к TCP 48205 и UDP 7/9 не нужен.

| В примере | Чем заменить |
| --- | --- |
| `192.168.50.10` | IPv4 **домашнего Linux-хоста** на интерфейсе, ведущем к ПК. Особенно важно при двух сетевых картах |
| `192.168.50.20` и `24` | Локальный IPv4 и фактический `PrefixLength` **Windows-ПК**. В этом примере широковещательный адрес вычислится как `192.168.50.255` |
| `02:11:22:33:44:55` | MAC проводной карты ПК. Замените дефисы Windows двоеточиями |
| `desktop` и `Desktop` | Постоянный ID цели и понятное название. Для ID используйте латинские буквы, цифры, дефис или подчёркивание |
| `wss://relay.example.com` | Адрес доверенного Relay. Комнату и ключ Windows сюда не копируйте |
| `port:9`, `pcFingerprint:''` | UDP 9 либо 7. Пустое поле оставляет выбор сопоставления на телефоне. Для ограничения одной парой можно задать точный отпечаток сертификата ПК из 64 строчных шестнадцатеричных символов |

Вставьте свои значения **до запуска**. Для нескольких ПК добавьте объекты в массив `targets` через запятую с разными ID. Существующие случайные ключи сохраняются. Блок рассчитан на первое заполнение пустой конфигурации.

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
## 4. Добавьте отдельную комнату помощника

Создайте экспорт из одной записи. Если `~/extra-room.json` уже существует, сначала сохраните предыдущий экспорт отдельно. Команда не перезаписывает этот файл.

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

Если Relay на другом сервере, передайте туда `extra-room.json` по проверенному SSH. Понадобится **только этот экспорт**. Объедините его с комнатой Windows по [инструкции добавления комнаты](SELF-HOSTING.md#operations). После успешного `reload` проверьте увеличение числа комнат на одну. Сохраните копию экспорта отдельно для отзыва. Вернитесь на домашний Linux-хост.

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now pocketlink-wake-helper
sudo systemctl --no-pager status pocketlink-wake-helper
sudo journalctl -u pocketlink-wake-helper -n 15 --no-pager
```

Статус `active` подтверждает запуск процесса. Связь с телефоном проверяется на следующем шаге.

<a id="pair"></a>
## 5. Покажите QR целиком и подключите телефон

Выполните на домашнем Linux-хосте. Замените `desktop` своим ID. Для нескольких целей передайте список без пробелов, например `--targets desktop,laptop`. Указывайте только те компьютеры, которые можно включать этому телефону.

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

Команда покажет SHA-256 сертификата и путь к приватной временной картинке. **QR действует 10 минут для одного нового сопряжения.** Изображение и `pairing.json` также содержат параметры доступа к комнате помощника. Их нельзя пересылать, сохранять в облаке или размещать на веб-сервере даже после истечения кода.

Если терминал обрезает код, откройте **PNG** целиком в просмотрщике на доверенном ПК. В PowerShell замените пользователя, сервер и имя файла на точные значения из предыдущего вывода. Не выводите бинарные данные текстом в терминал.

```powershell
$image = Join-Path $env:TEMP ("PocketLink-" + [guid]::NewGuid().ToString() + ".png")
scp admin@linux-host:~/pocketlink-qr.XXXXXXXX.png $image
if ($LASTEXITCODE -eq 0) { Invoke-Item -LiteralPath $image }
```

1. На Android откройте **Управление → Питание → Настроить сервер включения ПК → Сканировать QR**. Используйте именно QR помощника. Обычный код Windows и код доступа через интернет выполняют другие задачи.
2. В окне **Доверять этому помощнику?** сверьте все 64 символа SHA-256 с результатом на сервере. Отмените при расхождении. При совпадении нажмите **Подключить**. Для схемы с loopback включите для этого помощника **Только через посредника**.
3. Нажмите **Проверить сервер**, убедитесь, что видите нужную цель. Нажмите **Привязать к кнопке включения** и укажите соответствующий сохранённый Windows-ПК. Это привязка цели к кнопке, обычное доверие Windows остаётся отдельным.
4. Закройте просмотрщик. Уберите созданные для этой операции временные копии PNG с обеих машин, а также `pairing.png` и `pairing.json` у помощника, когда они больше не нужны. Сохраните ключи, настройки и `state.json`. Для другого телефона создайте новый QR.

<a id="test"></a>
## 6. Проверьте по мобильной сети

Сохраните работу. Убедитесь, что есть другой способ разбудить ПК, если опыт не удастся. Сначала с бодрствующим ПК **выключите Wi-Fi на телефоне**, проверьте мобильный интернет и нажмите **Проверить сервер**. Затем переведите ПК в сон, дождитесь отключения ПК в PocketLink и нажмите **Включить по сети** или **Отправить сигнал включения** у цели. Проверьте последовательно три результата.

| Результат | Что это доказывает |
| --- | --- |
| Сервер ответил | Телефон аутентифицировался у помощника |
| Сигнал отправлен | UDP-пакет передан в домашнюю сеть. Подтверждения от спящей сетевой карты ещё нет |
| ПК проснулся и снова подключился через Relay | Сработало пробуждение, Windows запустила PocketLink и доступна с телефона |

Проверьте ввод в пустом Блокноте. Верните Wi-Fi и исходные настройки сети. Не выключайте блокировку Windows ради автоматического входа. Приложение может потребовать активный сеанс пользователя.

<a id="revoke"></a>
## 7. Отзыв и обслуживание

**Отозвать доступ этого телефона** удаляет доверие у помощника. **Удалить только с телефона** стирает лишь локальные данные. При потере телефона проверьте список, журнал и срок сертификата на Linux-хосте.

```bash
cli=/opt/pocketlink/relay/helper/manage.mjs
data=/var/lib/pocketlink-helper
sudo -u pocketlink-helper /usr/bin/node "$cli" devices --data "$data"
sudo -u pocketlink-helper /usr/bin/node "$cli" log --data "$data"
sudo -u pocketlink-helper openssl x509 -in "$data/helper.crt.pem" -noout -enddate
```

Сверьте ID и имя. Замените `PHONE-UUID` **точным ID записи телефона**. Проверьте, что она исчезла. Повторите отзыв в Windows, если телефон управлял ПК.

```bash
cli=/opt/pocketlink/relay/helper/manage.mjs
data=/var/lib/pocketlink-helper
sudo -u pocketlink-helper /usr/bin/node "$cli" revoke --data "$data" --device 'PHONE-UUID'
sudo -u pocketlink-helper /usr/bin/node "$cli" devices --data "$data"
```

- При замене сетевой карты, порта WoL, отпечатка ПК или сети проверьте разрешённые цели. Сопоставления закреплены за параметрами цели. Отзовите устаревшие разрешения, удалите старую локальную запись после отзыва, создайте новый QR. Повторное сканирование у уже подключённого помощника может обновить только адреса.
- Перед изменениями остановите только `pocketlink-wake-helper` и сделайте закрытую резервную копию всего `/var/lib/pocketlink-helper` с правами и владельцем. Храните её зашифрованной. При восстановлении не возвращайте доступ ранее отозванным устройствам. Обновляйте код отдельно от данных. Перезапустите службу и проверьте состояние с телефона.
- Сертификат первой установки создаётся на 365 дней. Проверьте срок заранее. Замена сертификата меняет отпечаток и требует повторной проверки доверия. При компрометации комнаты удалите её из реестра [отдельно от Windows](SELF-HOSTING.md#operations).

<a id="help"></a>
## 8. Если не работает

| Симптом | Что проверить |
| --- | --- |
| Ошибка команды `init` или `pair` | Владельца и режим 0700/0600, путь к Node.js, OpenSSL, `qrencode`. Для `pair` нужен запущенный Linux-сервис |
| QR не помещается или истёк | Откройте PNG, проверьте часы обоих устройств и создайте новый одноразовый код |
| Не виден помощник | Убедитесь, что работает его служба, его комната присутствует вместе с комнатой ПК, Relay доступен с обеих сторон и включён переключатель помощника |
| Виден другой ПК или нет цели | Проверьте `--targets`, выбранную пару и отпечаток. Не назначайте чужую цель по похожему имени |
| Сигнал отправлен, ПК спит | Проверьте MAC, сеть и префикс, `udpSource`, VLAN, изоляцию, питание Ethernet и параметры пробуждения в UEFI/драйвере. Сравните с локальным тестом из шага 1 |
| ПК проснулся, управление не вернулось | Проверьте вход в Windows, запуск PocketLink в трее и [комнату самого ПК](SELF-HOSTING.md#diagnostics) |
