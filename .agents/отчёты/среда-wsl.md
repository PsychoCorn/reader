# Проверка WSL-среды для Android-сборки

**Дата проверки:** 2026-12-26, 12:12–12:23 (UTC+8).
**Задача:** task-3 — независимо проверить установленный в WSL toolchain и собрать минимальный debug APK.

**Итог:** среда исправна. Свежий login shell даёт Temurin JDK 21.0.13.1+2, Gradle 9.7.0, Android SDK с платформой API 37.0 и нужными build-tools. Минимальный Java-проект в `/tmp/reader-android-smoke` с `compileSdk = 37` и AGP **9.5.3** (последняя стабильная версия по метаданным Google Maven) успешно собрал debug APK: `BUILD SUCCESSFUL`, 33 задачи, APK 876 318 байт, подпись v2 действительна. WSL-окружение я не изменял, `sudo` не использовал, файлы проекта в `C:\Projects\reader` не создавал.

## Версии и пути

| Компонент | Проверенная версия | Путь / примечание |
|---|---|---|
| WSL | Debian GNU/Linux 12 (bookworm), user `iceti` | `HOME=/home/iceti`; ядро `6.18.58.1-microsoft-standard-WSL2`, x86_64 |
| JDK | Temurin **21.0.13.1+2** LTS (`21.0.13.1`, 2026-11-17 LTS); `javac 21.0.13.1` | `/home/iceti/.sdkman/candidates/java/21.0.13.1+2-tem`; `~/.sdkman/candidates/java/current` ведёт туда же |
| Gradle | **9.7.0** (build 2026-08-06 14:07:35 UTC, rev `3defbfc59d757b873d787b2261de5c7f8a00970a`) | `/home/iceti/.sdkman/candidates/gradle/9.7.0/bin/gradle`; launcher и daemon JVM — Temurin 21.0.13.1; Kotlin 2.4.0 внутри Gradle. В `~/.sdkman/candidates/gradle` есть также 9.3.0, но `current` и `env.sh` указывают на 9.7.0 |
| Android SDK | `/home/iceti/Android/Sdk` | платформа, build-tools и platform-tools — см. ниже |
| cmdline-tools | **24.0.0** (`Pkg.Revision=24.0`) | `/home/iceti/Android/Sdk/cmdline-tools/latest`; `sdkmanager` и `android` — в `latest/bin` |
| platform-tools | **37.0.3** | `/home/iceti/Android/Sdk/platform-tools`; `adb`: Android Debug Bridge 1.0.41, Version 37.0.3-16887417 |
| Platform | **`platforms;android-37.0`**, версия пакета **2.0.0** (Android 17, API 37.0; `AndroidVersion.ApiLevel=37.0`, `Pkg.Revision=2`) | каталог `/home/iceti/Android/Sdk/platforms/android-37.0`; каталога `platforms/android-37` **нет** |
| Build-tools | **37.0.0** и **36.0.0** | `/home/iceti/Android/Sdk/build-tools/{37.0.0,36.0.0}`; в обеих есть `aapt2`, `apksigner`, `zipalign`, `d8` |

`sdkmanager --list_installed` перечисляет ровно пять пакетов: `build-tools/36.0.0`, `build-tools/37.0.0`, `cmdline-tools/latest` (24.0.0), `platform-tools` 37.0.3, `platforms/android-37.0` 2.0.0. Других платформ, NDK, эмулятора и system-images нет.

**Лицензия.** Принят только `Android/Sdk/licenses/android-sdk-license` с хешем `24333f8a63b6825ea9c5514f83c2829b004d1fee`. `sdkmanager --list_installed` и сборка проходят без запросов лицензий. Другие файлы лицензий отсутствуют.

**Владелец.** Все проверенные каталоги и файлы принадлежат `iceti:iceti` (каталоги 755, `env.sh` 644). Рекурсивный поиск владельцев, отличных от `iceti`, по SDK, JDK 21, Gradle 9.7.0 и `~/.config/reader-android` дал 0 совпадений. Установка user-local; системные `/usr/bin/java` и `/usr/bin/gradle` не тронуты.

## Окружение и PATH

`/home/iceti/.config/reader-android/env.sh` экспортирует `JAVA_HOME=/home/iceti/.sdkman/candidates/java/21.0.13.1+2-tem`, `ANDROID_HOME=/home/iceti/Android/Sdk`, `ANDROID_SDK_ROOT=$ANDROID_HOME` и добавляет в начало PATH четыре каталога. Модуль подключается из `~/.bashrc` (строка 131) и `~/.bash_profile` (строка 5).

В свежем login shell (`wsl.exe -d Debian --exec bash -lc ...`) фактические значения процесса:

- `JAVA_HOME=/home/iceti/.sdkman/candidates/java/21.0.13.1+2-tem`
- `ANDROID_HOME=/home/iceti/Android/Sdk`
- `ANDROID_SDK_ROOT=/home/iceti/Android/Sdk`
- первые записи PATH: `/home/iceti/Android/Sdk/cmdline-tools/latest/bin`, `/home/iceti/Android/Sdk/platform-tools`, `/home/iceti/.sdkman/candidates/gradle/9.7.0/bin`, `/home/iceti/.sdkman/candidates/java/21.0.13.1+2-tem/bin`, далее `~/.cargo/bin`, `/usr/local/sbin`, … , `/usr/bin`.

Разрешение имён: `java` → Temurin 21.0.13.1; `javac` → он же; `gradle` → Gradle 9.7.0; `sdkmanager` → `cmdline-tools/latest/bin/sdkmanager`; `adb` → `platform-tools/adb`; `android` → `cmdline-tools/latest/bin/android`. В PATH также остаются системные `/usr/bin/java` (Oracle JDK **25.0.2**) и `/usr/bin/gradle` (**4.4.1**), но login shell выбирает более ранние записи. `aapt2` и `apksigner` в PATH не входят — это нормально, они лежат в `build-tools/<версия>/`.

**Bare non-login `wsl.exe -d Debian -- bash -c`** не читает `~/.bash_profile`/`~/.bashrc`: `JAVA_HOME`, `ANDROID_HOME`, `ANDROID_SDK_ROOT` пусты; `java` → `/usr/bin/java` (Oracle 25.0.2), `gradle` → `/usr/bin/gradle` (4.4.1), `sdkmanager`/`adb`/`android` не находятся. После `. "$HOME/.config/reader-android/env.sh"` в том же non-login shell все пять инструментов разрешаются в правильные пути и версии (Temurin 21.0.13.1, Gradle 9.7.0). Для скриптов на `bash -c` модуль нужно подключать явно.

**Особенность inline-вызовов.** Без `--exec` вызов `wsl.exe -d Debian -- bash -lc 'echo "$JAVA_HOME"'` в этом профиле (SHELL пользователя — `/usr/bin/zsh`) раскрывает `$VAR` в тексте команды через оболочку по умолчанию до запуска bash: печатается пустое значение, `$BASH_VERSION` тоже пуст, хотя `env` внутри процесса показывает корректные `JAVA_HOME`/`ANDROID_HOME`, а `command -v java` даёт Temurin. С `--exec` (`wsl.exe -d Debian --exec bash -lc '...'`) bash получает аргумент без преждевременного раскрытия: `BASH_VERSION=5.2.15(1)-release`, `JAVA_HOME` корректен. Поэтому для inline-проверок с `$` нужно использовать `--exec` либо запускать `.sh`-файл/передавать скрипт через stdin; сам login shell и сборка через него работают корректно.

## AGP: независимая проверка версии

Взята не из памяти, а из метаданных Google Maven (HTTP 200):

- `https://dl.google.com/dl/android/maven2/com/android/tools/build/gradle/maven-metadata.xml` — `lastUpdated=20261217175206`; поля `latest`/`release` указывают на `9.7.0-alpha01`, при исключении alpha/beta/rc последние стабильные версии: 9.5.0, 9.5.1, 9.5.2, **9.5.3**; последняя стабильная — **9.5.3**.
- `https://dl.google.com/dl/android/maven2/com/android/application/com.android.application.gradle.plugin/maven-metadata.xml` — тот же `lastUpdated`, `9.5.3` присутствует, последняя стабильная тоже 9.5.3.

Выбрана **AGP 9.5.3**. По [странице релиза AGP 9.5](https://developer.android.com/build/releases/agp-9-5-0-release-notes): максимальный поддерживаемый API — 37; Gradle — минимум и по умолчанию 9.6.0; SDK Build Tools — минимум и по умолчанию 36.0.0; JDK — минимум и по умолчанию 17; NDK по умолчанию 28.2.13676358 (не устанавливался). Установленные Gradle 9.7.0 (≥ 9.6.0), Temurin 21 (≥ 17) и build-tools 36.0.0 удовлетворяют требованиям.

## Smoke-проект и сборка

Проект создан только в WSL: `/tmp/reader-android-smoke` (вне репозитория). Это проверочный, а не каркас проекта: Java-only приложение с одним плагином `com.android.application` 9.5.3 (без Kotlin-плагина, AndroidX, Compose, Readium и внешних зависимостей приложения), `namespace`/`applicationId` `com.example.readersmoke`, `compileSdk = 37`, `minSdk = 24`, `targetSdk = 37`, Java source/target 17, одна Activity и строковый ресурс. Репозитории — `google()`, `mavenCentral()` (+ `gradlePluginPortal()` для плагинов). Wrapper не генерировался: использован системный `gradle` 9.7.0.

Запуск (скрипт-обёртка создаёт проект и собирает его в одной сессии WSL):

```text
wsl.exe -d Debian -- bash -lc 'bash /mnt/c/Users/iceti/AppData/Local/Temp/reader-wsl-verify/orchestrate-smoke.sh'
```

Внутри проекта выполнялась команда:

```text
cd /tmp/reader-android-smoke
gradle --no-daemon --console=plain --info :app:assembleDebug
```

**Результат:** код возврата 0; `BUILD SUCCESSFUL in 2m 39s` (холодная сборка 12:18:05–12:20:45 UTC+8), `33 actionable tasks: 33 executed`. В логе сборки совпадений `WARNING`/`warning:`/`deprecat` не найдено. Скачаны AGP 9.5.3 (маркер плагина и `gradle-9.5.3`) и зависимости в `~/.gradle/caches`; `AAPT2 aapt2-9.5.3-16666295-linux` взят из Maven-артефакта AGP, а не из build-tools.

**APK присутствовал после сборки:** `/tmp/reader-android-smoke/app/build/outputs/apk/debug/app-debug.apk`, размер **876 318 байт**, владелец `iceti:iceti`, режим 644, SHA-256:

```text
604050b07f372866106aeccd3e0164ea57616cef3e396560f964cf201e059fd7
```

Независимая проверка APK инструментами из `build-tools/37.0.0` (код возврата 0 у обеих):

- `aapt2 dump badging`: `package: name='com.example.readersmoke' versionCode='1' versionName='1.0'`, `compileSdkVersion='37'`, `platformBuildVersionName='17'`, `minSdkVersion:'24'`, `targetSdkVersion:'37'`, `launchable-activity: com.example.readersmoke.MainActivity`, `application-debuggable`;
- `apksigner verify --verbose --print-certs`: `Verifies`, `Verified using v2 scheme (APK Signature Scheme v2): true` (v1/v3 — false), один подписант — `C=US, O=Android, CN=Android Debug`, SHA-256 сертификата `acbde15d15bacebb7edcc7f10d5d2d63fda786c17d2c7feb4c2f6e26e655a2e5`;
- содержимое APK: 15 файлов, в том числе `classes.dex`, `classes2.dex`–`classes4.dex`, `AndroidManifest.xml`, `resources.arsc`.

**Какие build-tools выбрал AGP.** Проект не задаёт `buildToolsVersion`. Проба через init-скрипт (без правки проекта) показала модель AGP: `buildToolsVersion = 36.0.0`, `compileSdkVersion = android-37.0`, `compileSdk = 37`, `namespace = com.example.readersmoke`. То есть `compileSdk = 37` разрешается в установленную платформу `android-37.0`, а добавленные ведущим (lead) build-tools 36.0.0 — это как раз минимум и значение по умолчанию AGP 9.5.

**Дополнительно** тот же проект с явным `buildToolsVersion = "37.0.0"`: `BUILD SUCCESSFUL in 24s` (тёплый кэш), 33 задачи, проба подтверждает `buildToolsVersion=37.0.0`; APK того же размера и с тем же SHA-256. Таким образом, обе установленные версии build-tools пригодны для сборки.

## Оговорки и ограничения

- **`/tmp` в WSL не постоянен.** В Debian действует `/usr/lib/tmpfiles.d/tmp.conf` с правилом `D /tmp 1777 root root -`, поэтому при перезапуске дистрибутива `/tmp` очищается. За время проверки WSL перезапускался (записи `wtmp`: 12:13, 12:15, 12:16), и каталог `/tmp/reader-android-smoke` исчезал: первая попытка сборки после такого перезапуска упала с `cd: /tmp/reader-android-smoke: No such file or directory`. Успешная сборка, проверка APK и копирование артефактов выполнены в одном сеансе WSL. После завершения сеанса APK в `/tmp` может уже отсутствовать; копии сохранены вне репозитория в `C:\Users\iceti\AppData\Local\Temp\reader-wsl-verify\artifacts\` (`app-debug.apk`, `app-debug-bt37.apk`, `build.log`, `build-bt37.log`, `aapt2-badging*.txt`, `apksigner.txt`, `output-metadata.json`, `buildtools-probe.log`, исходники в `reader-android-smoke*-src.tar.gz`). Для реальной работы проект нельзя держать в `/tmp`; сборку и проверку нужно запускать в одном сеансе либо хранить на постоянном диске.
- **Версия `sdkmanager`.** Пакет cmdline-tools — 24.0.0, но `sdkmanager --version` печатает `1.1.17205650 (Android CLI)` и предупреждение: `sdkmanager` объявлен устаревшим, предлагается `android sdk`; `android --version` печатает `1.1.17205650`. Это не ошибка установки: `Pkg.Revision=24.0` в `source.properties`, а установленный пакет `cmdline-tools/latest` показан как 24.0.0.
- **Платформа называется `android-37.0`, а не `android-37`.** Установлен пакет `platforms;android-37.0` 2.0.0 (Android 17, API 37.0); `platforms/android-37` отсутствует. AGP с `compileSdk = 37` корректно использует `platforms/android-37.0/android.jar` (подтверждено логом и моделью AGP).
- **AGP/JDK.** Сборка проверена на Temurin 21.0.13.1; AGP 9.5 требует JDK не ниже 17. Системная Oracle JDK 25.0.2 остаётся `/usr/bin/java` для non-login shell, но login shell и сборка используют Temurin 21. Сборка на JDK 25 не проверялась. Предварительный релиз AGP 9.7.0-alpha01 намеренно не использовался.
- **Что не устанавливалось:** Android Studio, эмулятор, system-images, NDK и другие платформы; соответствующих каталогов и команд (`emulator`, `ndk-build`) нет. Никакие AndroidX-библиотеки и движки рендеринга в smoke-проект не подключались. Ставились только AGP и его транзитивные зависимости в кэш Gradle.
- **Что не проверялось:** запуск APK на устройстве/эмуляторе, инструментальные и UI-тесты, release-сборка, Kotlin-исходники, Gradle wrapper, настоящий каркас `reader` и `minSdk 28` из плана. Smoke-проверка ограничена сборкой debug APK и его проверкой `aapt2`/`apksigner`. `adb` проверен только по версии; устройств не подключалось.

## Источники

- [Google Maven — метаданные `com.android.tools.build:gradle`](https://dl.google.com/dl/android/maven2/com/android/tools/build/gradle/maven-metadata.xml) (сохранены в артефактах как `agp-maven-metadata.xml`)
- [Google Maven — метаданные маркера `com.android.application`](https://dl.google.com/dl/android/maven2/com/android/application/com.android.application.gradle.plugin/maven-metadata.xml)
- [Android Gradle plugin 9.5 release notes — Compatibility](https://developer.android.com/build/releases/agp-9-5-0-release-notes)

Связанные документы проекта: [план работ](../план.md), [правила проекта](../../AGENTS.md).
