<img src="icon.png" width="96" align="right" alt="">

# Dimobox ISO Maker

Android-приложение от **Dimobox**: делает образ `.iso` из файлов и папок прямо на телефоне. Удобно, например, чтобы собрать папку с игрой в образ для эмулятора.

**[⬇ Скачать последнюю версию](../../releases/latest)** (файл `DimoboxIsoMaker-<версия>.apk`)

> Исходный код опубликован 14 декабря 2026 года. Готовые сборки находятся во вкладке Releases.

## Возможности

- добавление файлов (сразу несколько) и папок целиком, со всеми подпапками; можно смешивать;
- переключатель «Содержимое папок — сразу в корень образа» (для папки с игрой это то, что нужно эмулятору);
- формат ISO 9660 (имена вида `SLUS_200.62;1`, как ждут эмуляторы) + Joliet (длинные и русские имена для Windows и 7-Zip);
- файлы больше 4 ГБ;
- сборка в фоне с уведомлением и прогрессом, можно свернуть приложение; есть отмена;
- «Поделиться» готовым ISO и приём файлов через «Поделиться → В ISO (Dimobox)»;
- Android 5.0 и новее.

## Установка

Скачайте APK из [Releases](../../releases/latest), откройте его на телефоне и разрешите установку из этого источника, если Android спросит.

---

## English

Android app by **Dimobox** that builds `.iso` images (ISO 9660 + Joliet, files over 4 GB supported) from files and folders right on the phone, e.g. a game folder for an emulator. Source code published on December 14, 2026. Prebuilt packages are available under Releases. Download from [Releases](../../releases/latest). Android 5.0+.

---

Автор / author: **Dimobox** · [Telegram](https://t.me/dimobox_official) · [YouTube](https://youtube.com/@dimabox_tests) · [Boosty](https://boosty.to/dimobox)

## Сборка из исходников / Build from source

Нужны JDK 17 и Android SDK 34. Укажите путь к SDK через ANDROID_HOME или локальный local.properties, затем запустите:

    .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest

APK появится в app/build/outputs/apk/debug/. [Авторство / Attribution](CONTRIBUTING.md).
