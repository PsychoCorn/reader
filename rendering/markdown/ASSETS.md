# Закреплённые ассеты Markdown-адаптера

Все файлы лежат в `src/main/assets/reader/vendor/` и попадают в APK без сети/CDN.

| Компонент | Версия | Лицензия | Файлы и SHA-256 |
|---|---|---|---|
| KaTeX | 0.19.6 | MIT (`katex/LICENSE`) | `katex/katex.min.js` — `44911655bc66ff7c0e5c0b9b60b6cc9a8f53aafee64c7e3398da672d306c5cf8`; `katex/katex.min.css` — `f9ea30ee38c955057cbcddcf71e210cf1e257230751dbe4a106eb7944528594c`; 20 шрифтов `.woff2` в `katex/fonts/` |
| Mermaid | 13.0.0 | MIT (`mermaid.LICENSE`, `mermaid.THIRD_PARTY_NOTICES`) | `mermaid.min.js` — `bf855332d909c8a5ec994c173e012110dea009ff1fc5d562cd736a76d4971bc5` |

KaTeX подключается shell'ом webflow только при наличии в модели `FlowEnhancement.MATH`; Mermaid — при `FlowEnhancement.MERMAID`. CSS и шрифты запрашиваются с того же локального origin `https://appassets.androidplatform.net/reader/vendor/...`, разрешённого CSP (`style-src 'self'`, `font-src 'self' data:`); Mermaid-скрипт — `script-src 'self'`.

Проверка на устройстве (Android 15, WebView 159): формулы `$...$`, `\(...\)`, `$$...$$` и Mermaid-диаграмма в `sample.md` отрисованы; шрифты KaTeX загружены из APK, сеть не использовалась.

Обновление версий требует повторной проверки формулы/Mermaid на устройстве и обновления SHA-256 в этом файле.
