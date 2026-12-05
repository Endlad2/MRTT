<div align="center">

<img src="docs/icon.svg" width="128" alt="MRTT">

# MRTT

**Туннель через TURN-серверы звонков VK и MAX**

![Android](https://img.shields.io/badge/Android-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![Go](https://img.shields.io/badge/Go-00ADD8?style=for-the-badge&logo=go&logoColor=white)

[![Downloads](https://img.shields.io/github/downloads/ttrroyy/mrtt/total?label=downloads-total&color=brightgreen)](https://github.com/ttrroyy/mrtt/releases)

</div>

Android-клиент и сервер для туннеля через звонки. Клиент поднимает VPN на устройстве и передаёт трафик через TURN-серверы звонков VK или MAX, а сервер на VPS принимает его и выпускает в интернет. Для провайдера соединение выглядит как обычный звонок.

## Особенности

**Два режима.** В клиентском режиме приложение само входит в твой аккаунт VK или MAX. В режиме серверной привязки аккаунт VK или MAX привязывается к VPS, и тогда конфиги можно раздавать другим людям: своего аккаунта им не нужно. Доступ к TURN в этом режиме всегда идёт через DNS-туннель MDTT. В обоих режимах нет анонимной авторизации.

**Деплой сервера.** Сервер ставится на VPS прямо из приложения, после установки приложение выдаёт ссылку на подключение. Сервер MRTT 1.0 при деплое заменяется новым, его данные сохраняются в резервную копию.

**Каскад.** Трафик можно выпустить в интернет через второй VPS.

**Профили и подписки.** Ссылки `mrtt://` и подписки `mrttsub://`, группы профилей, исключения для приложений и сайтов.

## Desktop / packet mode

`go_client` собирается и работает не только на Android: есть сборки под Linux
(amd64/arm64), Windows (amd64) и macOS (amd64/arm64). TUN на десктопе открывает
не клиент, а родительское приложение — например LaLune, — поэтому используется
режим `-mode packet`.

```sh
./mrtt-client-linux-amd64 -mode packet -listen 127.0.0.1:9000 \
  -peer <server>:56003 -password <пароль> -vk <хеш> [другие флаги]
```

**UDP-эндпоинт пакетов.** Клиент слушает адрес из `-listen` (по умолчанию
`127.0.0.1:9000`) и обменивается с приложением сырыми IPv4/IPv6-пакетами: одна
датаграмма — ровно один IP-пакет, в обе стороны. TUN внутри процесса не
открывается, `-tun-fd-sock` в этом режиме игнорируется.

**Строка конфигурации.** Сервер по-прежнему назначает адрес клиенту, поэтому
клиент запрашивает raw-конфиг так же, как `rawtun`. Когда приходит `RAWCONF`,
кроме обычного баннера в stdout печатается одна машиночитаемая строка:

```
MRTT_RAWCONF|<ip>|<dns-csv>|<mtu>
```

Например `MRTT_RAWCONF|10.8.0.2|1.1.1.1,8.8.8.8|1400`. По ней приложение
настраивает свой TUN (адрес, DNS, MTU) и после этого шлёт пакеты на UDP-эндпоинт.
Ждать TUN fd и указывать `-tun-fd-sock` не нужно.

**Учётные данные.** Приложение может обновлять TURN-креды, просто перезаписывая
файл: `-max-turn-file <путь>` (или переменная окружения `MRTT_MAX_TURN_FILE`)
для личной сессии MAX (`-personal-max`) и `-vk-creds-file <путь>` для аккаунта
VK. Клиент перечитывает их, когда креды в памяти отсутствуют или истекли, и
только потом печатает `VK_AUTH_REQUIRED`.

**Совместимость.** `-mode rawtun` (TUN внутри процесса) остаётся режимом по
умолчанию и работает только на Android и Linux; на Windows и macOS клиент
завершается с подсказкой использовать `-mode packet`. Управление через stdin
(`PAUSE`, `RESUME`, `STOP`) и обмен `VK_AUTH_REQUIRED`/`TURN_CREDS` в packet
mode работают так же, как в rawtun.

**Сборка.** Десктопные бинарники собирает workflow `.github/workflows/release.yml`
(`mrtt-client-<goos>-<goarch>` и `mdtt-client-<goos>-<goarch>`). Для Android
есть `scripts/build-android.sh <triple>` (один ABI, `libmrtt.so`) и
`scripts/package-android.sh` (`dist/mrtt-android-multiabi.zip` с
`jniLibs/<abi>/libmrtt.so` и `libmdtt.so` для `arm64-v8a`, `armeabi-v7a`,
`x86_64` плюс файл `LATEST` с текущим git-коммитом).

## Лицензия

[GNU GPL v3](LICENSE). Файлы с отдельными лицензионными заголовками сохраняют свои лицензии. Шрифт Geologica распространяется по [SIL Open Font License 1.1](app/src/main/assets/licenses/Geologica-OFL.txt).

## CSQTT 2.5.0 и 2.1.9

В [Releases](https://github.com/ttrroyy/mrtt/releases) сохранены сборки CSQTT 2.5.0 Legacy и 2.1.9 Legacy: клиент, сервер и деплой работают так же, как в оригинале. Они распространяются по лицензии PolyForm Noncommercial 1.0.0, см. `LICENSE` в соответствующих тегах.

## Благодарности

- [qWDTT](https://github.com/SpaceNeuroX/proxy-turn-vk-android): ядро клиента и сервера, на котором основан MRTT
- [WDTT](https://github.com/amurcanov/proxy-turn-vk-android): исходный проект, из которого вырос qWDTT
- [CSQTT](https://github.com/amurcanov/csqtt): туннель через TURN-серверы звонков VK
- [pion](https://github.com/pion): TURN, DTLS и SRTP на Go

## Обсуждение и поддержка

[Группа в Telegram](https://t.me/raw_comm)

Понравилось - ставь ⭐ репозиторию: это помогает другим найти проект.
