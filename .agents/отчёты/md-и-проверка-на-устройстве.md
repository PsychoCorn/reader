# Отчёт: Markdown + LaTeX + Mermaid и проверка на устройстве (01.01.2027)

Дополняет отчёт [реализации-рендереров.md](реализации-рендереров.md). Фактическое состояние — в [`docs/рендеринг-форматов.md`](../../docs/рендеринг-форматов.md); план обновлён.

## 1. Исправления после проверки на устройстве

1. **DOCX не открывался: `net::ERR_INVALID_RESPONSE` на `https://appassets.androidplatform.net/reader/index.html`.**
   Причина: `WebViewAssetLoader` с `PathHandler`, зарегистрированным на `/reader/`, передаёт в `AssetsPathHandler` суффикс после префикса (`index.html`), а файл лежит в `assets/reader/index.html`. Исправлено в `FlowSurfaceBinder.buildServer`: обработчик `/doc/` регистрируется первым, а `AssetsPathHandler` — на `/` (тогда URL `/reader/...` соответствует asset `reader/...`). После исправления DOCX, HTML, TXT, FB2, Markdown и EPUB-перевёрстка загружаются.
2. **При повороте экрана EPUB падал:** `NoSuchMethodException: org.readium.r2.navigator.epub.EpubNavigatorFragment.<init> []`. Причина: `ReaderFragment` закрывал поверхность только в `onDestroyView`, а `FragmentManager` сохранял состояние `childFragmentManager` раньше (в `onSaveInstanceState`); при пересоздании он пытался восстановить `EpubNavigatorFragment` через reflection, хотя тот создаётся только `EpubNavigatorFactory`. Исправлено: `ReaderFragment.onSaveInstanceState` вызывает `closeBoundSurface()` до `super.onSaveInstanceState`; новая поверхность создаётся из сохранённого сеанса при следующем `STARTED`. Проверено на устройстве: EPUB, как и DOCX/MD/PDF/FB2, сохраняется после поворота.
3. **DOCX и «закрытие» при повороте в диагностической сборке:** временный debug-hook открывал файл по extra `reader_debug_open` в `MainActivity.onCreate` на каждом пересоздании Activity, из-за чего поворот заново запускал `prepare/open` и закрывал текущий документ. Хук перенесён в ветку `savedInstanceState == null`, а затем полностью удалён из финальной сборки вместе с диагностическими логами в `FlowSurfaceBinder`/`DocumentOpener`/`MainActivity`. Финальный код не содержит debug-входа.
4. `favicon.ico` больше не запрашивается (в `index.html` добавлен `<link rel="icon" href="data:,">`).

## 2. Markdown + LaTeX + Mermaid

- Добавлен формат `DocumentFormat.MD`; `:platform:documents` определяет его по расширениям `md`/`markdown`/`mdown`/`mkd` или MIME `text/markdown` / `text/x-markdown` (Markdown и обычный текст без расширения неразличимы, поэтому `.md` не снифается содержимым; сигнатуры PDF/ZIP/FB2 по-прежнему приоритетнее).
- Новый модуль **`:rendering:markdown`**: `MarkdownRenderingEngine()` (`EngineId("markdown-web")`), `MarkdownSurfaceBinder()`, схема якоря `md-flow-1`. Зарегистрирован в `ReaderAssembly` и `verifyArchitecture` (разрешены только `:rendering:api`, `:rendering:webflow`, jsoup/commonmark; запрещены Compose, testing, feature, чужие движки).
- Разбор: commonmark-java `0.33.0` + `commonmark-ext-gfm-tables`, `-gfm-strikethrough`, `-task-list-items`, `-autolink`. Сырой HTML экранируется (`escapeHtml(true)`), URL проверяются вручную при пересборке атрибутов: ссылки только `#`, `http(s):`, `mailto:`; изображения только `data:image/(png|jpeg|gif|webp);base64,...` до 2 МиБ (внешние/относительные/SVG заменяются alt-текстом); task-list чекбоксы → ☐/☑; `class`/`style`/`on*` удаляются. Строятся блоки (`data-flow-block`) и вложенное оглавление (`md-heading-N` → `FlowTocEntry`). Первый `h1` становится заголовком документа.
- Математика: защита плейсхолдерами до Markdown (код-фенсы/инлайн-код и цены `$5` не трогаются), поддержаны `$...$`, `\(...\)`, `\[...\]`, `$$...$$` (включая многострочные). Плейсхолдеры заменяются на `span.md-math-inline`/`md-math-block` с `data-tex` и TeX как fallback-текстом.
- Mermaid: ```` ```mermaid ````-фенсы превращаются в `div.md-mermaid` (исходник — текст внутри); shell рендерит их в SVG. Ошибки формул/диаграмм не роняют документ.
- В webflow добавлены `FlowEnhancement.MATH`/`MERMAID`, поле `FlowDocumentModel.enhancements` и передача `enhancements` в `start`; `webflow.js` подключает только нужные библиотеки, применяет KaTeX, Mermaid и перерисовывает Mermaid при смене темы.
- Офлайн-ассеты в `rendering/markdown/src/main/assets/reader/vendor/`: KaTeX `0.19.6` (`katex.min.js` SHA-256 `44911655…c5cf8`, `katex.min.css` `f9ea30ee…594c`, 20 `.woff2` шрифтов) и Mermaid `13.0.0` (`mermaid.min.js` `bf855332…1bc5`) с лицензиями; подробности — в `rendering/markdown/ASSETS.md`.
- Тесты: 13 новых (`MarkdownConverterTest` — 8, `MarkdownRenderingEngineTest` — 5); добавлен тест `FormatDetector` на MD (итого `:platform:documents` 10). Общий набор `RenderingContractChecks` на Markdown-сеансе не прогонялся отдельно (он уже проверен на `FlowSession` в webflow и других webflow-адаптерах); тесты движка покрывают сеанс, capabilities/TOC, навигацию, `initial`, ошибки и кодировки.

## 3. Проверка на устройстве

Устройство: `24117RN76G` (Xiaomi/Redmi, Android 15 / API 35, WebView `159.0.8154.107`). Установлен debug APK. `adb shell input` на телефоне запрещён (`INJECT_EVENTS`), поэтому:
- DOCX был открыт пользователем вручную через SAF; после исправления `WebViewAssetLoader` он отрисовался (заголовок, абзацы, стили docx-preview);
- для остальных форматов использовался временный диагностический запуск Activity с путём к файлу в `cache/debug` (тот же `DocumentOpener`, `ReaderViewModel`, `ReaderFragment` и продакшн-движки/поверхности; файлы скопированы в app cache через `run-as`/base64). Временный hook и логи в финальную сборку не входят;
- поворот выполнялся `adb shell wm user-rotation lock 1` и обратно.

Результаты (скриншоты сохранялись в `%TEMP%\reader-samples`):
- **PDF**: `sample.pdf` — sandbox-сервис открыл 3-страничный документ, `PdfView` отрисовал страницы 1–2; поворот сохранилPDF.
- **EPUB**: `sample.epub` — `EpubNavigatorFragment` отрисовал главу 1; после фикса поворот сохранил EPUB (ранее падал).
- **DOCX**: `sample.docx` — docx-preview отрисовал заголовок/абзацы; поворот сохранил документ.
- **FB2**: `sample.fb2` — заголовок и абзацы отрисованы; поворот сохранил FB2.
- **HTML**: `sample.html` — заголовок/абзац/ссылка/data-картинка/список отрисованы; script/iframe/внешняя картинка удалены санитайзером.
- **TXT**: `sample.txt` — кириллица, абзацы и длинный текст отрисованы.
- **Markdown**: `sample.md` — заголовки/форматирование, инлайн `$E=mc^2$`, `\(a^2+b^2=c^2\)`, блочные интеграл и `e^{i\pi}+1=0`, Mermaid-диаграмма (`Начало → Проверка → …`) отрисованы; KaTeX CSS/JS/шрифты и Mermaid загружены из APK (локальный origin); поворот сохранил документ.

**Не проверялось на устройстве** (нет инъекции касаний): кнопки «Назад/Вперёд», оглавление, настройки темы/шрифта/размера, выделение, клики по ссылкам, pinch-zoom, переключение темы Mermaid, ошибки повреждённых файлов через SAF. Финальная сборка без debug-хука устанавливается и запускается; открытие файлов в ней доступно через кнопку «Открыть файл».

## 4. Итоговые проверки и APK

- `./gradlew --no-daemon --max-workers=1 testDebugUnitTest verifyArchitecture :app:assembleDebug` — **BUILD SUCCESSFUL**.
- Тесты: **324, 0 failures/0 errors/0 skipped**: api 17, pdf 51, epub 23, webflow 10, docx 30, fb2 25, html 31, txt 44, **markdown 13**, platform/documents 10, feature/reader 33, app 5, core/design 12, testing/rendering 20.
- APK: `app/build/outputs/apk/debug/app-debug.apk`, **57 849 516 байт**, SHA-256 **`36bf4f369f5e8f7e75631875b15ffa10944c357528fd126716ca02f24d857e3c`**, `minSdk 28`, `targetSdk 37`, подпись v2 проверена. В APK входят `assets/reader/index.html|webflow.css|webflow.js`, `assets/reader/vendor/{docx-preview.min.js,jszip.min.js, katex/katex.min.js, katex/katex.min.css, katex/fonts/*.woff2 (20), mermaid.min.js}`.
- Временные диагностические логи/хук удалены, `git diff --check` чист; `docs/` и `.agents/` обновлены.
