# Вендорные ассеты `:rendering:docx`

Файлы лежат в `src/main/assets/reader/vendor/` и попадают в APK как ассеты
Android-библиотеки: AGP сливает `assets` библиотек с `assets` приложения, а
`FlowSurfaceBinder` отдаёт каталог `/reader/` из ассетов через
`WebViewAssetLoader` с внутреннего origin `https://appassets.androidplatform.net`.

| Файл | Версия | Источник | SHA-256 | Лицензия |
|---|---|---|---|---|
| `docx-preview.min.js` | 0.4.1 | npm `docx-preview@0.4.1`, `dist/docx-preview.min.js` | `c4a133c65a112799e35b143c572dfff9e923a3bf39b5fd3b07a06aa0f8f530c2` | Apache-2.0 (`docx-preview.LICENSE.txt`) |
| `jszip.min.js` | 3.10.2 | npm `jszip@3.10.2`, `dist/jszip.min.js` | `7f839b2d4688b845c105ebf5d2f9803075f91ea0fe72bdaac176c3a04dd3d2c1` | MIT или GPLv3 (`jszip.LICENSE.md`) |

`webflow.js` загружает их динамически по путям `/reader/vendor/jszip.min.js` и
`/reader/vendor/docx-preview.min.js` из локального origin; в Gradle это не
зависимости и на стороне Kotlin JavaScript не исполняется.

## Проверка

```bash
sha256sum rendering/docx/src/main/assets/reader/vendor/docx-preview.min.js \
          rendering/docx/src/main/assets/reader/vendor/jszip.min.js
# После :rendering:docx:assembleDebug — в AAR:
unzip -l rendering/docx/build/outputs/aar/rendering-docx-debug.aar | grep reader/vendor
# После :app:assembleDebug — в APK:
unzip -l app/build/outputs/apk/debug/app-debug.apk | grep reader/vendor
```

## Обновление

1. Взять `dist/*.min.js` и файлы лицензий из новых npm-пакетов, обновить
   таблицу, версии и контрольные суммы.
2. Свериться с опциями `renderAsync`, которые передаёт `webflow.js`
   (`inWrapper`, `breakPages`, `ignoreWidth`, `ignoreHeight`, `useBase64URL`,
   `renderAltChunks`, `renderComments`, ...): переименованная или удалённая
   опция молча меняет поведение и безопасность.
3. Прогнать Gradle-тесты модуля и Node+jsdom-проверку DOM-блоков на
   `sample.docx` (см. отчёт о выполнении этапа).
4. Если изменился DOM-состав блоков (`section.docx > article > *`) или правила
   их отбора, поднять схему якоря `DocxRenderingEngine.ANCHOR_SCHEME`
   (`docx-dom-1` → следующая), чтобы старые якоря не читались по-новому.
