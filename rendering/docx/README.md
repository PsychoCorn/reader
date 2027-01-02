# Модуль `:rendering:docx`

DOCX-адаптер контракта рендеринга поверх общего WebView-слоя
`:rendering:webflow`. Kotlin проверяет OOXML-пакет и извлекает логические
блоки, а вёрстку и показ выполняет `docx-preview` 0.4.1 + JSZip 3.10.2 в
WebView, оболочка которого (`index.html`, `webflow.css`, `webflow.js`) и
безопасный binder принадлежат `:rendering:webflow`.

## Публичный API

| Имя | Значение / сигнатура |
|---|---|
| `DocxRenderingEngine()` | публичный конструктор без аргументов (Context не нужен); внутренний конструктор принимает `CoroutineDispatcher` для тестов |
| `DocxRenderingEngine.ENGINE_ID` | `EngineId("docx-web")` |
| `DocxRenderingEngine.ENGINE_ID_VALUE` | `"docx-web"` |
| `DocxRenderingEngine.ANCHOR_SCHEME` | `"docx-dom-1"` |
| `DocxRenderingEngine.OPTIONS` | `FlowOptions(textScale=false, theme=false, fontFamily=false, lineHeight=false, margins=false, selection=true, search=false, internalLinks=true, stepChars=900)` |
| `DocxSurfaceBinder()` | публичный конструктор без аргументов; делегирует `FlowSurfaceBinder(DocxRenderingEngine.ENGINE_ID)` |

`supports(format)` истинно только для `DocumentFormat.DOCX`. `open` вне
главного потока (`Dispatchers.IO`), при отмене корутины пробрасывает
`CancellationException`, прочие сбои кодирует `OpenResult.Failed`.

Для `ReaderAssembly`: `implementation(project(":rendering:docx"))` в `:app`,
`DocxRenderingEngine()` и `DocxSurfaceBinder()` в `RendererRegistry`.

## Как открывается документ

1. `descriptor.format != DOCX` → `UnsupportedFormat` (файл не читается).
2. Файл должен существовать, быть обычным, читаемым и непустым.
3. CFB-сигнатура (`D0 CF 11 E0`): если в контейнере есть имена потоков
   `EncryptedPackage`/`EncryptionInfo` (UTF-16LE, как в каталоге CFB) —
   `PasswordRequired`; иначе `CorruptedOrUnreadable` (старый `.doc` или другой
   OLE-контейнер — не DOCX, пароль тут ни при чём).
4. `ZipFile` должен открыться и содержать `[Content_Types].xml` и
   `word/document.xml` (имена без учёта регистра и ведущего `/`), иначе
   `CorruptedOrUnreadable`.
5. `word/document.xml` разбирается потоково (SAX, JDK/Android): блоки —
   прямые дочерние `w:p` и `w:tbl` элемента `w:body` в порядке документа;
   `w:sectPr` и прочие дети тела блоками не являются. Текст абзаца —
   конкатенация `w:t` (только внутри `w:r`), `w:tab`, `w:br`, `w:cr` дают
   пробел; ячейки/абзацы таблицы собираются в один блок через пробел.
   Пробелы схлопываются так же, как `normalize()` в `webflow.js`.
6. Нет блока → один пустой блок `""` (так требует контракт `FlowSession`).
7. Собирается `FlowDocumentModel(kind = DOCX, blocks = [FlowBlock("block-N", text)], htmlBody = "", toc = emptyList(), options = OPTIONS)` и
   `FlowSession(ENGINE_ID, source, model, "docx-dom-1", initial)`.
8. Битый/нечитаемый ZIP, не well-formed XML, XML без `w:body` или с чужим
   корнем, отсутствие частей, DTD/сущности → `CorruptedOrUnreadable`;
   непредвиденная ошибка → `Internal`. Исключения наружу не выходят.

Пустой `initial`, чужой документ, чужая схема или якорь вне диапазона не
приводят к исключению: `FlowSession` начинает с первой позиции.

## Якорь и навигация

`PositionAnchor.Flow(scheme = "docx-dom-1", sectionId = "block-N", value = "N:offset")`:
номер блока DOM (с нуля) и смещение в его нормализованном тексте.
`stepChars = 900`; `ReadingProgress.Fraction` считается по суммарной длине
текстов блоков. Портции и границы детерминированы `FlowNavigation` и работают
до привязки WebView; после загрузки `webflow.js` шлёт `blocks`, и
`FlowSession.onRuntimeBlocks` заменяет снимок Kotlin на фактический DOM-список
(прогресс при этом сохраняется по доле текста). Схема меняется при изменении
алгоритма разметки блоков или версии docx-preview.

## Возможности

| Возможность | Значение | Почему |
|---|---|---|
| `layout` | `FLOW` | непрерывная прокрутка WebView |
| `navigation` | `SCROLL`, `INTERNAL_LINKS` | прокрутка и переходы по `#якорям` |
| `toc` | `false` | оглавление в базовом DOCX не строится |
| `selection` | `true` | штатное выделение WebView, события `SelectionChanged` |
| `search` | `false` | поиск в базовый вариант не входит |
| `zoom` | пусто | масштаб текста читалки не применяется |
| `appearance` | пусто | тема/шрифт/межстрочный интервал/поля читалки не применяются; стили документа остаются из DOCX |
| `pageJump` | `false` | физических страниц как единицы позиции нет |
| `stepNavigation` | `true` | порции по тексту |

## Ошибки и классификация

| Ситуация | Результат |
|---|---|
| не DOCX по дескриптору | `UnsupportedFormat` |
| нет файла / не файл / нет прав / пустой | `CorruptedOrUnreadable` |
| не ZIP, битый ZIP, нет `[Content_Types].xml` или `word/document.xml` | `CorruptedOrUnreadable` |
| не well-formed XML, нет `w:body`, чужой корень/пространство имён | `CorruptedOrUnreadable` |
| DOCTYPE / ENTITY в `word/document.xml` | `CorruptedOrUnreadable` (не разворачиваются) |
| CFB с потоками `EncryptedPackage`/`EncryptionInfo` | `PasswordRequired` |
| CFB без признаков шифрованного OOXML | `CorruptedOrUnreadable` |
| непредвиденное исключение | `Internal` |
| отмена корутины | `CancellationException` |

## Безопасность (модель угроз)

Документ — недоверенные данные. `docx-preview` не исполняет JS из документа:
DOM строится программно (`createElement`/`textContent`), содержимое не
подставляется как HTML (единственный `innerHTML` в библиотеке — константа
`"&nbsp;"` для табов). Тем не менее рендерер и парсер ZIP/XML — это код на
недоверенном вводе, поэтому поверх него действуют ограничения:

- **Изоляция исполнения.** Только локальная оболочка и вендорные скрипты с
  внутреннего https-origin `appassets.androidplatform.net` через
  `WebViewAssetLoader`; содержимое DOCX отдаётся тем же загрузчиком по
  одноразовому 128-битному токену (`/doc/<token>/content`).
  `addJavascriptInterface` не используется; обмен — только
  `WebMessageListener`, привязанный к origin, с проверкой main frame.
  Доступ к `file://`/`content://` выключен.
- **CSP** (`index.html`): `default-src 'none'; script-src 'self'; style-src
  'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:;
  connect-src 'self'; media-src 'self' data: blob:; object-src 'none';
  frame-src 'none'; base-uri 'none'; form-action 'none'`. Инлайн-скрипты и сеть
  запрещены; `shouldInterceptRequest` дополнительно режет http/https/file/
  content-запросы (кроме локального origin) и не даёт выйти в сеть;
  `blockNetworkImage = true`, `domStorageEnabled = false`,
  `allowFileAccess = false`, `allowContentAccess = false`.
- **Ссылки.** Клик по `<a href>` перехватывается в JS: `#якорь` прокручивает
  внутри документа, а безопасные `http/https/mailto/file/content` и
  относительные ссылки уходят событием `ExternalLink` в Kotlin. Наружу ничего
  не открывается автоматически: оболочка показывает модальное подтверждение и
  только затем передаёт ссылку в системный `ACTION_VIEW`; активные схемы и
  обходы отклоняются `FlowLinkPolicy`. Сеть, доступ к `file://`/`content://`
  из WebView и автоматическая загрузка ресурсов при этом остаются запрещены.
- **Опции docx-preview** (`webflow.js`): `renderAltChunks: false` — HTML/
  iframe-вставки altChunk не рендерятся (иначе был бы `iframe srcdoc` с чужим
  HTML); `renderComments: false`, `renderChanges: false`, `experimental: false`,
  `debug: false`. `useBase64URL: true` — картинки и шрифты берутся только из
  частей DOCX и встраиваются data-URL; внешние связи (TargetMode=External) не
  загружаются. `renderHeaders/Footers/Footnotes/Endnotes: true` — они
  рендерятся docx-preview вне `article` основного потока.
- **Разбор на стороне Kotlin.** Из ZIP читаются только два элемента:
  `[Content_Types].xml` (проверка наличия) и `word/document.xml` (SAX).
  `DOCTYPE`/`ENTITY` отвергаются до разбора (проверка префикса и
  `startDTD`), внешние сущности отключены, `EntityResolver` возвращает пустой
  поток, XInclude выключен. Внешние связи и медиа не читаются. Лимит размера
  файла не введён: подтверждённой необходимости в нём нет, а произвольный
  лимит ломал бы большие документы; стоимость разбора линейна по размеру
  `word/document.xml` (потоково) и по числу блоков.
- **Остаточный риск.** Неизвестные уязвимости парсера ZIP/XML (Java/Android)
  и рендерера `docx-preview`/WebView на недоверенном вводе не устраняются
  архитектурой; встроенные шрифты и изображения из DOCX обрабатываются
  системным стеком (data-URL, без сети). `renderAltChunks=false` и
  `renderComments=false` должны оставаться выключенными.

## Ограничения снимка Kotlin

- Учитываются только прямые дети `w:body`: содержимое блочных `w:sdt`,
  `w:altChunk`, `w:customXml` в снимок не попадает; после вёрстки его добавит
  DOM-список из JS.
- Математика (`m:t`), `w:instrText`, `w:delText` в снимок не входят;
  учитываются `w:t`, `w:tab`, `w:br`, `w:cr` внутри `w:r`.
- Таблица в снимке склеивается пробелами, а DOM `textContent` — без
  разделителя; после `onRuntimeBlocks` тексты и длины блоков уточняются,
  позиция сохраняется по прогрессу.
- docx-preview разрывает абзацы на границах страниц (`breakPages: true`) —
  число и индексы DOM-блоков могут отличаться от снимка; якоря,
  выданные до загрузки WebView, после обновления пересчитываются по прогрессу.
- Колонтитулы и сноски рендерятся docx-preview вне `article` (`section.docx`),
  поэтому в блоки основного потока не входят: `webflow.js` собирает блоки
  только из `section.docx > article > *`.
- Оглавление не строится, поиск отсутствует, тема/шрифт/масштаб/поля
  читалки не применяются — только оформление самого DOCX.
- Файл читается WebView при загрузке: удалять временный файл источника до
  закрытия поверхности нельзя.
- Временный файл и его каталог принадлежат оболочке (`DocumentLease`), движок
  их не создаёт и не удаляет.

## Проверка

Gradle-тесты модуля (`:rendering:docx:testDebugUnitTest`): извлечение блоков и
классификация ошибок (JUnit + `TemporaryFolder`, без Android), открытие
движка и общий `RenderingContractChecks` (Robolectric SDK 35). WebView/
JavaScript под Robolectric не исполняются — реальный рендер, прокрутка,
выделение, ссылки и поворот проверяются на устройстве.
