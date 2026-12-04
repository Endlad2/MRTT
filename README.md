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

## Скачать

Свежий APK - в [Releases](https://github.com/ttrroyy/mrtt/releases/latest). Нужен Android 9 или новее; сборки есть для arm64-v8a, armeabi-v7a, x86_64 и универсальная. Сервер для Linux на amd64, arm64 и armv7 лежит внутри APK, в папке `assets`: APK открывается как обычный zip-архив.

## Особенности

**Два вида звонков.** Трафик может идти через TURN-серверы VK или MAX, по UDP или TCP. Транспорт DTLS-SRTP или WRAP-SRTP выбирается вручную или автоматически.

**Деплой сервера.** Сервер разворачивается на VPS по SSH прямо из приложения, после установки приложение выдаёт ссылку на подключение. Сервер под все архитектуры уже лежит внутри APK, отдельно ничего скачивать не нужно. Сервер MRTT 1.0 при деплое заменяется новым, его данные сохраняются в резервную копию.

**Привязка VK и MAX на сервере.** Аккаунт VK или MAX можно привязать к VPS и раздать доступ по ссылке: пользователю не нужен свой аккаунт.

**TURN через DNS.** Если звонки закрыты, доступ к TURN можно получить через DNS-туннель MDTT на своём домене.

**Каскад.** Трафик можно выпустить в интернет через второй VPS: вход и выход настраиваются из приложения.

**Профили и подписки.** Ссылки `mrtt://` и подписки `mrttsub://`, группы профилей, исключения для приложений и сайтов.

## CSQTT 2.5.0 и 2.1.9

В [Releases](https://github.com/ttrroyy/mrtt/releases) сохранены сборки CSQTT 2.5.0 Legacy и 2.1.9 Legacy: клиент, сервер и деплой работают так же, как в оригинале. Они распространяются по лицензии PolyForm Noncommercial 1.0.0, см. `LICENSE` в соответствующих тегах.

## Лицензия

[GNU GPL v3](LICENSE). Файлы с отдельными лицензионными заголовками сохраняют свои лицензии. Шрифт Geologica распространяется по [SIL Open Font License 1.1](app/src/main/assets/licenses/Geologica-OFL.txt).

## Благодарности

- [qWDTT](https://github.com/SpaceNeuroX/proxy-turn-vk-android): ядро клиента и сервера, на котором основан MRTT
- [WDTT](https://github.com/amurcanov/proxy-turn-vk-android): исходный проект, из которого вырос qWDTT
- [CSQTT](https://github.com/amurcanov/csqtt): туннель через TURN-серверы звонков VK
- [pion](https://github.com/pion): TURN, DTLS и SRTP на Go

## Обсуждение и поддержка

[Группа в Telegram](https://t.me/raw_comm)

Понравилось - ставь ⭐ репозиторию: это помогает другим найти проект.
