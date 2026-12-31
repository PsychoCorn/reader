---
name: reader-developer
description: "Локальный скилл разработчика проекта reader. Используй перед изменением кода, тестов, зависимостей или документации reader: он задаёт архитектурные границы, обязательный процесс проверки и локальные особенности сборки Android-приложения."
---

# Разработчик проекта reader

Ты работаешь в Android-проекте reader на Kotlin, Jetpack Compose и Gradle. Скилл локальный для этого репозитория и задаёт рабочий процесс, инварианты архитектуры и проверки. Перед правкой сверяйся с `AGENTS.md` и актуальными `docs/`: если скилл разошёлся с кодом и документацией, правы код и проверенный факт, а скилл нужно поправить.

## 1. Сначала контекст, потом правка

1. Прочитай `AGENTS.md`.
2. Прочитай `docs/README.md` и релевантные документы: `docs/каркас-приложения.md`, `docs/темы-и-стиль.md`, `docs/контракт-рендеринга.md` (или другие по задаче).
3. Посмотри последние записи в `.agents/отчёты/` и при необходимости `.agents/план.md`, чтобы знать, что уже менялось и какие регрессии ловили.
4. Найди и прочитай реальные исходники и тесты изменяемой области. Не доверяй пересказу из отчёта или предыдущего диалога без проверки по файлам.
5. Сформулируй минимальный объём правки и способ проверки. Не расширяй задачу до редизайна или новых функций без запроса.

Правила источников истины:

- `docs/` — только фактически реализованное и проверенное состояние; не писать туда планы и предположения.
- `.agents/` — планы, отчёты, черновики и рабочие материалы.
- `AGENTS.md` — правила проекта.
- После завершения этапа/задачи обновить `docs/`, записать результат, отклонения и ограничения в `.agents/отчёты/`, обновить `.agents/план.md` при изменении статуса этапа. Документы проекта — на русском языке.

## 2. Текущая база (на 31.12.2026)

- Реализован этап 1: контракт рендеринга, фейковый движок/сессия/поверхность и оболочка. **Реальных PDF, EPUB, FB2, DOCX, HTML и TXT пока нет**; фейк имитирует только `stage1-fake-demo`. Не описывать форматы как поддержанные и не добавлять обходные ветви по формату в UI.
- Пять модулей: `:core:design`, `:rendering:api`, `:testing:rendering`, `:feature:reader`, `:app`.
- Оболочка: Compose-дизайн-система `:core:design`, темы «Стандартная» / «Стандартная · тёмная», диалог «Оформление», адаптивная заглушка фейковой поверхности, сворачиваемое меню с автоскрытием, прогресс-бар без концевой точки-стоп.
- `ReaderFragment` — тонкий Android-хост; `ReaderViewModel` — единственный владелец активного сеанса и UI-состояний меню. `ReaderAssembly` в `:app` — единственная точка сборки движка и binder.
- На 31.12.2026 проект собирается под Android SDK 37, `minSdk 28`, `targetSdk 37`, Kotlin 2.5.0, Gradle 9.7.0. Версии — в `gradle/libs.versions.toml` и `docs/каркас-приложения.md`.

## 3. Архитектурные инварианты

### Границы модулей

- `:rendering:api` — публичный контракт. Не импортировать туда движки, testing, Compose и Android-UI; не добавлять зависимость от реализации.
- `:core:design` — только дизайн-система и Compose/coroutines; без контракта рендеринга, testing и feature-зависимостей.
- `:feature:reader` в main-коде зависит среди проектов только от `:rendering:api` и `:core:design`. В main-коде `:feature:reader` нет импортов `DocumentFormat`, `FakeRenderingEngine`, `FakeSurfaceBinder`, реализаций движков и `when`/`if` по `format` или `engineId`. Это проверяет `verifyArchitecture`.
- Фейковый движок и его binder регистрируются только в `ReaderAssembly` (`:app`).
- Не подключать AndroidX PDF, Readium, WebView-адаптеры и т. п. без явной задачи и архитектурного решения; они не входят в текущий граф.
- Если нужна новая библиотека, обоснуй её, добавь в каталог версий и проверь AAR metadata под установленный `compileSdk 37`; не поднимать Compose BOM вслепую (более новые версии могут требовать SDK 37.1).

### Сессия, состояние и жизненный цикл

- `ReaderUiState`: `Idle`, `Loading(displayName)`, `Ready`, `Failed(reason)`. UI показывает действия только по `ReaderCapabilities`/`RenderState` через `ReaderActions.from`; не хардкодить доступность кнопок.
- `open(source)` увеличивает поколение запроса, отменяет прошлое открытие/наблюдение, закрывает прежний сеанс; поздний результат устаревшего поколения не должен попасть в UI.
- `ReaderViewModel` не держит Activity/View. `bindSurface(host)` выдаёт `BoundSurface?` только для `Ready` и при наличии binder; `BoundSurface` принадлежит view lifecycle и закрывается в `onDestroyView`, а ViewModel и сеанс переживают пересоздание View.
- Состояние и события сеанса собираются в `viewModelScope`; `close()` идемпотентен и возвращает `Idle`; `onCleared()` закрывает сеанс. Проверяй отмену корутин и гонки при быстрых `open`/`close`/повороте.
- `ReaderFragment` собирает `uiState`, тему и настройки меню в пределах `STARTED`; `FragmentSurfaceHost` передаёт binder-у Activity, `childFragmentManager`, контейнер и `viewLifecycleOwner` фрагмента.

### Темы, контраст и оболочка

- Тема оболочки (`AppThemeDefinition`, `AppThemeController`, `ReaderDesignTheme`, `LocalAppTheme`) отделена от темы документа (`ReaderTheme` в `RenderPreferences`). Не смешивать: `AppThemeController` не должен менять `RenderPreferences`.
- В интерфейсе/API темы называются `StandardLight`/`StandardDark` («Стандартная»/«Стандартная · тёмная», id `standard-light`/`standard-dark`). «iOS 27» — только описание визуального ориентира в документации/комментариях, не имя темы в UI.
- `ReaderDesignTheme` обязан предоставлять `LocalContentColor = colorScheme.onSurface` (и `LocalAppTheme`). Без этого `Text` без явного цвета становится чёрным в тёмной теме. Не удалять и не переносить `MaterialTheme` наружу так, чтобы `LocalContentColor` терялся.
- Цвета брать из `MaterialTheme.colorScheme`/`AppThemeState`, не хардкодить тёмные/светлые hex в `ReaderChrome`. Для декоративных цветов стекла использовать `theme.glassColors()`.
- Стеклянная панель: фоновые слои рисуются с формой через `background(brush, shape)`/`border(..., shape)`, без `Modifier.shadow` и offscreen `clip`-слоёв на полупрозрачной панели. `Modifier.shadow` на ней уже давал светлый прямоугольный артефакт на устройстве; не возвращать.
- Панель учитывает `statusBarsPadding()`; верхний системный inset не должен приводить к перекрытию статус-баром или лишней пустой полосе над панелью.
- Заглушка фейковой поверхности адаптивна к теме: `FakeSurfaceBinder.setPlaceholderDark(isDark)` перекрашивает активный `TextView`; светлая плашка с тёмным текстом в светлой теме, тёмная со светлым в тёмной. `ReaderDependencies.onReaderThemeApplied(theme)` → `MainActivity` → `ReaderAssembly.updateDemoPlaceholderTheme` → binder. Не заменять обратно на фиксированную тёмную или светлую плашку.
- В `ProgressInfo` у `LinearProgressIndicator` установлены `gapSize = 0.dp` и `drawStopIndicator = {}`: синяя точка-стоп справа не должна появляться ни при 0%, ни при 100%. Не удалять эти параметры.
- Диалог «Оформление» и настройки документа — Material3-компоненты со своими contentColor; при изменении палитры проверять контраст и не ломать тёмную тему.

### Сворачиваемое меню и автоскрытие

Это самая регрессионно опасная область. Текущая модель поведения:

- Раскрытое меню начинается сверху под статус-баром, **без зарезервированной полосы над панелью**, и **без круглой кнопки** в раскрытом состоянии. Свернуть его можно касанием вне панели (`onMenuOutsideTap`) или таймером бездействия. Кнопка не должна входить в семантику раскрытого меню и не должна перехватывать касания.
- В свёрнутом состоянии видна только круглая стеклянная кнопка `MenuCornerButton` в правом верхнем углу (contentDescription «Открыть меню»); она раскрывает меню. В раскрытом состоянии кнопка скрыта (`AnimatedVisibility(visible = !menuLayoutExpanded)`), плавно исчезает при раскрытии и появляется после завершения закрытия (`fade + scale`).
- `ReaderViewModel.menuExpanded` и `menuAutoHideMillis` — `StateFlow`; таймер в `viewModelScope`. По умолчанию 3000 мс, варианты в «Оформлении»: «Никогда» (0), 1, 3, 5, 10 секунд; API `setMenuAutoHideMillis` принимает 0..60000 мс. Любое взаимодействие с меню/панелью сбрасывает отсчёт.
- `setMenuTimerHeld(held)` — **счётчик удержаний**, а не boolean: `true`/парный `false` от каждого открытого блока (встроенные «Настройки», оглавление, диалог «Оформление»). Ноль удержаний → `scheduleMenuAutoHide()`; вложенные блоки не должны снимать защиту раньше времени. После закрытия последнего блока таймер запускается заново с полной задержкой.
- В `DisposableEffect` сохраняй ключ/флаг в локальную `val` и читай именно её в `onDispose`. Чтение live-delegated состояния в `onDispose` уже приводило к тому, что таймер не освобождался после закрытия диалога/настроек.
- `menuLayoutExpanded = menuExpanded || menuVisibility.currentState`, где `menuVisibility` — `MutableTransitionState` для `AnimatedVisibility`. Во время exit-анимации раскладка остаётся раскрытой; после её окончания корень сжимается до области кнопки.
- `ReaderFragment` не должен менять `ComposeView` LayoutParams сразу по `viewModel.menuExpanded`. Размер/gravity меняет колбэк `onMenuLayoutExpandedChanged`, который `ReaderChrome` отправляет через `LaunchedEffect(menuLayoutExpanded)`; при закрытии хост остаётся `MATCH_PARENT`/верх-лево до конца exit-анимации, затем становится `WRAP_CONTENT`/верх-право. Кнопка — прямой потомок корневого `Box` с `align(TopEnd)`, не строка внутри колонки: иначе она смещалась при закрытии.
- Таймер не должен блокироваться навсегда после открытия/закрытия настроек. Добавляй/обновляй тесты на удержание, возобновление и повторное ручное раскрытие.

### Зависимости и проект

- AGP 9.5.3 включает встроенный Kotlin; отдельный `org.jetbrains.kotlin.android` не применять. Compose compiler plugin 2.5.0 выравнивает KGP.
- `compileSdk = 37`, `targetSdk = 37`, `minSdk = 28`, JVM target 17.
- `gradle.properties` настроен на экономию памяти: `org.gradle.jvmargs=-Xmx1280m -XX:MaxMetaspaceSize=512m`, `org.gradle.parallel=false`, `org.gradle.workers.max=2`, `kotlin.compiler.execution.strategy=in-process`, `org.gradle.caching=false`. Не возвращать параллельные демоны/кэш без необходимости.

## 4. Как вносить изменения

1. Делай минимальную связную правку в границах нужных модулей. Не переписывай чужие файлы без причины.
2. Сохраняй существующие публичные контракты и совместимость тестов; при необходимости меняй API осознанно и обновляй все вызовы/документацию.
3. Для бага сначала воспроизведи его тестом (или хотя бы зафиксируй сценарий), затем исправляй. Не ослабляй существующие проверки и ожидания ради «зелёного» прогона.
4. Пиши тесты по слою:
   - чистая логика/ViewModel — `ReaderViewModelTest`, `ReaderActionsTest`, `ReaderFailureMessagesTest` (JUnit, `runTest`, `StandardTestDispatcher`);
   - Compose-семантика/диалоги/меню — `ReaderChromeRobolectricTest` (`createComposeRule`, Robolectric SDK 35);
   - реальный Android-хост и lifecycle — `ReaderActivityRobolectricTest`, `ReaderMenuHostRobolectricTest` (`ActivityScenario`/`createEmptyComposeRule`);
   - темы — `AppThemeControllerTest` (`:core:design`); контракт — тесты `:rendering:api`/`:testing:rendering`.
5. В тестах таймеров меню помни: `viewModelTest` в `ReaderViewModelTest` теперь ставит `Dispatchers.setMain` до `runTest` и сбрасывает его после завершения `runTest` (иначе фоновый `delay` падает после сброса Main). Не возвращай старую обёртку со сбросом в `finally` вокруг `block()`.
6. Для Compose-тестов с анимацией используй `mainClock.autoAdvance = false`, затем `advanceTimeBy(...)`, `waitForIdle()`; проверяй и промежуточное состояние (например, что корень ещё широкий и кнопка ещё не показана), и конечное. Для реальных таймеров в Robolectric можно сочетать реальную `ReaderViewModel` с `shadowOf(Looper.getMainLooper()).idleFor(...)`.
7. Не коммить и не тащить в проект локальные временные файлы, скачанный adb, `.cp`-файлы, логи, `.gradle`/`build`.
8. Временные изменения для диагностики удаляй до конца работы; перед финалом проверь `git diff`/`git status`.

## 5. Сборка и проверки в этой среде

Windows-хост маломощный (около 7.7 ГБ RAM); WSL2 может падать при параллельных Gradle test-worker. Рабочая схема — собрать и прогонять тесты в ext4-копии WSL, затем вернуть APK в проект.

Синхронизация исходников (выполнять в WSL Debian):

```bash
rsync -a --exclude ".gradle/" --exclude ".kotlin/" --exclude "build/" --exclude "*/build/" \
  --exclude "buildSrc/.gradle/" --exclude "buildSrc/.kotlin/" \
  /mnt/c/Projects/reader/ /home/iceti/reader-build/
```

Сборка, шлюз, чистые Gradle-тесты и подготовка runtime jar для прямого JUnit:

```bash
cd /home/iceti/reader-build
./gradlew --no-daemon --max-workers=1 --console=plain \
  :core:design:testDebugUnitTest :rendering:api:testDebugUnitTest :testing:rendering:testDebugUnitTest \
  :feature:reader:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin \
  verifyArchitecture :app:assembleDebug \
  :feature:reader:bundleLibRuntimeToJarDebug :app:bundleDebugClassesToRuntimeJar
```

Если память позволяет, штатные `./gradlew testDebugUnitTest` и `verifyArchitecture` также можно запускать. Если Gradle test-worker падает/вешает WSL, запускай Robolectric-тесты напрямую маленькой JVM после обновления runtime jar:

```bash
cd /home/iceti/reader-build/feature/reader
CP=$(cat /home/iceti/feature-reader.cp)
java -Djava.awt.headless=true -Xmx768m -XX:MaxMetaspaceSize=384m \
  --add-opens=java.base/java.io=ALL-UNNAMED -cp "$CP" org.junit.runner.JUnitCore \
  io.github.psychocorn.reader.feature.reader.ReaderActionsTest \
  io.github.psychocorn.reader.feature.reader.ReaderFailureMessagesTest \
  io.github.psychocorn.reader.feature.reader.ReaderViewModelTest \
  io.github.psychocorn.reader.feature.reader.ReaderChromeRobolectricTest

cd /home/iceti/reader-build/app
CP=$(cat /home/iceti/app.cp)
java -Djava.awt.headless=true -Xmx768m -XX:MaxMetaspaceSize=384m \
  --add-opens=java.base/java.io=ALL-UNNAMED -cp "$CP" org.junit.runner.JUnitCore \
  io.github.psychocorn.reader.ReaderAssemblyTest \
  io.github.psychocorn.reader.ReaderActivityRobolectricTest \
  io.github.psychocorn.reader.ReaderMenuHostRobolectricTest
```

Важно про `/home/iceti/*.cp`: это локальные сгенерированные classpath-файлы вне репозитория. После изменения зависимостей тестов/модулей обнови их (Gradle init-скрипт, печатающий `testDebugUnitTest.classpath`) и обязательно пересобери runtime jar/классы. Уже был случай, когда новый app-тест падал `NoSuchMethodError`, потому что прямой JUnit использовал старый app runtime jar, хотя Gradle-сборка прошла. Не трактуй такой сбой как ошибку кода, пока не проверил свежесть classpath/runtime jar; но и не скрывай реальные падения тестов.

После успешной сборки скопируй APK обратно в Windows-проект и проверь его:

```bash
SRC=/home/iceti/reader-build/app/build/outputs/apk/debug
DST=/mnt/c/Projects/reader/app/build/outputs/apk/debug
cp "$SRC/app-debug.apk" "$DST/app-debug.apk"
cp "$SRC/output-metadata.json" "$DST/output-metadata.json"
sha256sum "$DST/app-debug.apk"
"$ANDROID_HOME/build-tools/37.0.0/aapt2" dump badging "$DST/app-debug.apk" | grep -E '^package:|^minSdkVersion:|^targetSdkVersion:'
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --verbose "$DST/app-debug.apk" | grep -E 'Verifies$|Verified using v2'
```

APK: `C:\Projects\reader\app\build\outputs\apk\debug\app-debug.apk`. В отчёте указывай фактические размер, SHA-256, команды и результаты; не переноси старый хеш.

## 6. Проверка на подключённом телефоне

- В WSL лежит Linux `adb`; он не видит USB-телефон. Для реального устройства используй Windows adb. Официальные platform-tools можно положить в `%TEMP%\platform-tools-win\platform-tools\adb.exe` (скачиваются с `https://dl.google.com/android/repository/platform-tools-latest-windows.zip`); это временный инструмент, не часть репозитория.
- Телефон должен быть разблокирован; при статусе `unauthorized` попроси пользователя нажать «Разрешить отладку по USB» и только после подтверждения продолжай.
- В текущей Windows-среде `adb start-server` иногда не поднимает сервер; тогда запусти `adb.exe nodaemon server` в фоне (`Start-Process ... -WindowStyle Hidden`) и проверяй `adb devices -l`. Не запускай одновременно второй сервер на том же порту.
- Установка/обновление и запуск:

```powershell
$adb = Join-Path $env:TEMP 'platform-tools-win\platform-tools\adb.exe'
& $adb devices -l
& $adb install -r -d 'C:\Projects\reader\app\build\outputs\apk\debug\app-debug.apk'
& $adb shell am start -W -n io.github.psychocorn.reader/.MainActivity
& $adb shell dumpsys package io.github.psychocorn.reader | Select-String 'versionCode=|versionName=|lastUpdateTime='
```

- На этом телефоне `adb shell input tap` может быть запрещён (`SecurityException: INJECT_EVENTS`); не считай это ошибкой приложения. Скриншот можно снять через `adb exec-out screencap -p > file.png`; для систематического визуального контроля проси пользователя проверить касания/анимацию.
- Не заявляй, что поведение проверено на устройстве, если ты только установил/запустил APK и снял скриншот. В отчёте разделяй: Robolectric-тесты, установка/запуск на устройстве, ручная визуальная проверка пользователем.

## 7. Завершение работы

Чеклист:

- [ ] Изменение минимально и не нарушает границы модулей/`verifyArchitecture`.
- [ ] Добавлены/обновлены регрессионные тесты; существующие проверки не ослаблены.
- [ ] Проходят релевантные Gradle/прямые JUnit-тесты; runtime jar/classpath свежие.
- [ ] `verifyArchitecture` и `:app:assembleDebug` успешны; APK скопирован и проверен (`aapt2`, `apksigner`, SHA-256).
- [ ] `docs/` описывает только проверенное фактическое состояние; при необходимости обновлены `docs/темы-и-стиль.md`, `docs/каркас-приложения.md`, `docs/README.md`.
- [ ] В `.agents/отчёты/` записаны результат, изменения, подтверждения, ограничения и фактический SHA-256 APK; статус в `.agents/план.md` обновлён, если менялся этап.
- [ ] Нет отладочных `println`, временных тестов, логов, скачанных инструментов и прочих артефактов в `git status`.
- [ ] Итоговый ответ пользователю — на русском, с путём к APK, фактическим SHA-256 и честным указанием, что проверено тестами, а что осталось проверить на устройстве.
