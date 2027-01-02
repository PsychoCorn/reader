(function () {
  'use strict';

  var rootEl = document.getElementById('reader-root');
  var state = {
    config: null,
    blocks: [],
    lastAnchor: { blockIndex: 0, charOffset: 0 },
    started: false,
    suppress: false,
    suppressTimer: null,
    reportTimer: null,
    lastReported: '',
    lastSelection: ''
  };

  function post(message) {
    try {
      if (window.ReaderBridge && typeof window.ReaderBridge.postMessage === 'function') {
        window.ReaderBridge.postMessage(JSON.stringify(message));
      }
    } catch (error) {
      // Мост мог быть снят при закрытии поверхности.
    }
  }

  function normalize(text) {
    return (text || '').replace(/\s+/g, ' ').trim();
  }

  function clamp(value, min, max) {
    if (!isFinite(value)) return min;
    return Math.max(min, Math.min(max, value));
  }

  function maxScroll() {
    var doc = document.documentElement;
    var body = document.body;
    var height = Math.max(doc ? doc.scrollHeight : 0, body ? body.scrollHeight : 0);
    return Math.max(0, height - window.innerHeight);
  }

  function readingLine() {
    return Math.min(window.innerHeight * 0.3, 260);
  }

  function blockLength(index) {
    var el = state.blocks[index];
    return el ? normalize(el.textContent).length : 0;
  }

  function loadScript(src) {
    return new Promise(function (resolve, reject) {
      var existing = document.querySelector('script[data-reader-src="' + src + '"]');
      if (existing && existing.dataset.loaded === 'true') {
        resolve();
        return;
      }
      if (existing) {
        existing.addEventListener('load', function () { resolve(); });
        existing.addEventListener('error', function () { reject(new Error('Не загружен ' + src)); });
        return;
      }
      var script = document.createElement('script');
      script.src = src;
      script.async = false;
      script.dataset.readerSrc = src;
      script.addEventListener('load', function () {
        script.dataset.loaded = 'true';
        resolve();
      });
      script.addEventListener('error', function () {
        reject(new Error('Не загружен ' + src));
      });
      document.head.appendChild(script);
    });
  }

  function loadStylesheet(href) {
    return new Promise(function (resolve) {
      var existing = document.querySelector('link[data-reader-href="' + href + '"]');
      if (existing) {
        resolve();
        return;
      }
      var link = document.createElement('link');
      link.rel = 'stylesheet';
      link.href = href;
      link.dataset.readerHref = href;
      link.addEventListener('load', function () { resolve(); });
      link.addEventListener('error', function () { resolve(); });
      document.head.appendChild(link);
    });
  }

  function effectiveTheme(themeValue) {
    var theme = String(themeValue || 'SYSTEM').toUpperCase();
    if (theme === 'SYSTEM') {
      theme = (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) ? 'DARK' : 'LIGHT';
    }
    return theme.toLowerCase();
  }

  async function enhanceMath() {
    await loadStylesheet('/reader/vendor/katex/katex.min.css');
    await loadScript('/reader/vendor/katex/katex.min.js');
    if (!window.katex || typeof window.katex.render !== 'function') {
      throw new Error('KaTeX недоступен');
    }
    var nodes = rootEl.querySelectorAll('.md-math-inline, .md-math-block');
    for (var i = 0; i < nodes.length; i++) {
      var element = nodes[i];
      var tex = element.getAttribute('data-tex') || element.textContent || '';
      try {
        window.katex.render(tex, element, {
          displayMode: element.classList.contains('md-math-block'),
          throwOnError: false,
          strict: 'ignore'
        });
      } catch (error) {
        element.textContent = tex;
        element.classList.add('md-enhance-error');
      }
    }
  }

  var mermaidCounter = 0;

  async function renderMermaidElements(preferences, resetSource) {
    var elements = rootEl.querySelectorAll('.md-mermaid');
    if (elements.length === 0) return;
    await loadScript('/reader/vendor/mermaid.min.js');
    if (!window.mermaid || typeof window.mermaid.render !== 'function') {
      throw new Error('Mermaid недоступен');
    }
    var theme = effectiveTheme((preferences || {}).theme);
    window.mermaid.initialize({
      startOnLoad: false,
      securityLevel: 'strict',
      theme: theme === 'dark' ? 'dark' : (theme === 'sepia' ? 'neutral' : 'default')
    });
    for (var i = 0; i < elements.length; i++) {
      var element = elements[i];
      if (!element.dataset.mermaidSource) {
        element.dataset.mermaidSource = element.textContent || '';
      }
      if (resetSource) {
        element.innerHTML = '';
        element.textContent = element.dataset.mermaidSource;
      }
      try {
        mermaidCounter += 1;
        var result = await window.mermaid.render('md-mermaid-' + mermaidCounter, element.dataset.mermaidSource);
        var svg = result && result.svg ? result.svg : result;
        element.innerHTML = svg;
        element.classList.remove('md-enhance-error');
        element.classList.add('md-mermaid-rendered');
      } catch (error) {
        element.textContent = element.dataset.mermaidSource;
        element.classList.add('md-enhance-error');
      }
    }
  }

  async function enhanceContent(config) {
    var list = config.enhancements || [];
    if (list.indexOf('math') >= 0) {
      try {
        await enhanceMath();
      } catch (error) {
        // Формулы остаются исходным текстом TeX и не ломают чтение.
      }
    }
    if (list.indexOf('mermaid') >= 0) {
      try {
        await renderMermaidElements(config.preferences || {}, false);
      } catch (error) {
        // Блоки остаются исходным текстом диаграммы.
      }
    }
  }

  function collectDocxBlocks() {
    var result = [];
    var articles = rootEl.querySelectorAll('section.docx > article');
    for (var a = 0; a < articles.length; a++) {
      var children = articles[a].children;
      for (var c = 0; c < children.length; c++) {
        var child = children[c];
        var tag = (child.tagName || '').toUpperCase();
        if (tag === 'STYLE' || tag === 'SCRIPT' || tag === 'LINK' || tag === 'META' || tag === 'TEMPLATE') {
          continue;
        }
        result.push(child);
      }
    }
    return result;
  }

  function decorateBlocks() {
    for (var i = 0; i < state.blocks.length; i++) {
      state.blocks[i].setAttribute('data-flow-block', String(i));
    }
  }

  function setOrRemove(name, value) {
    var style = document.documentElement.style;
    if (value === null || value === undefined || value === '') {
      style.removeProperty(name);
    } else {
      style.setProperty(name, String(value));
    }
  }

  function applyPreferences(preferences) {
    var p = preferences || {};
    var scale = (typeof p.textScale === 'number' && isFinite(p.textScale) && p.textScale > 0) ? p.textScale : 1;
    setOrRemove('--reader-text-scale', scale);
    setOrRemove('--reader-font-family', (typeof p.fontFamily === 'string' && p.fontFamily.length > 0) ? p.fontFamily : null);
    setOrRemove('--reader-line-height', (typeof p.lineHeight === 'number' && isFinite(p.lineHeight) && p.lineHeight > 0) ? p.lineHeight : null);
    setOrRemove('--reader-margin', (typeof p.margins === 'number' && isFinite(p.margins) && p.margins > 0) ? (p.margins + 'px') : null);

    var theme = effectiveTheme(p.theme);
    var cls = document.documentElement.classList;
    cls.remove('theme-light', 'theme-sepia', 'theme-dark');
    cls.add('theme-' + theme);
  }

  function currentPosition() {
    var blocks = state.blocks;
    if (!blocks || blocks.length === 0) {
      return { blockIndex: 0, charOffset: 0, progression: 0 };
    }
    var y = window.scrollY || window.pageYOffset || 0;
    var maximum = maxScroll();
    if (maximum > 0 && y >= maximum - 2) {
      var lastIndex = blocks.length - 1;
      return { blockIndex: lastIndex, charOffset: blockLength(lastIndex), progression: 1 };
    }
    var line = readingLine();
    var chosen = 0;
    var offset = 0;
    var found = false;
    for (var i = 0; i < blocks.length; i++) {
      var rect = blocks[i].getBoundingClientRect();
      if (rect.top <= line) {
        chosen = i;
        found = true;
        var length = blockLength(i);
        if (rect.height > 0) {
          offset = Math.round(clamp((line - rect.top) / rect.height, 0, 1) * length);
        } else {
          offset = 0;
        }
      } else {
        break;
      }
    }
    if (!found) {
      chosen = 0;
      offset = 0;
    }
    var progression = maximum > 0 ? clamp(y / maximum, 0, 1) : 0;
    return { blockIndex: chosen, charOffset: offset, progression: progression };
  }

  function postUserPosition() {
    if (state.suppress || !state.started) return;
    var position = currentPosition();
    state.lastAnchor = { blockIndex: position.blockIndex, charOffset: position.charOffset };
    var key = position.blockIndex + ':' + position.charOffset;
    if (key === state.lastReported) return;
    state.lastReported = key;
    post({
      type: 'position',
      source: 'user',
      blockIndex: position.blockIndex,
      charOffset: position.charOffset,
      progression: position.progression
    });
  }

  function scheduleUserReport() {
    if (state.suppress) return;
    if (state.reportTimer) clearTimeout(state.reportTimer);
    state.reportTimer = setTimeout(function () {
      state.reportTimer = null;
      postUserPosition();
    }, 90);
  }

  function applyAnchor(anchor, report) {
    var blocks = state.blocks;
    if (!blocks || blocks.length === 0) return;
    var blockIndex = clamp(anchor && anchor.blockIndex ? anchor.blockIndex : 0, 0, blocks.length - 1);
    var length = blockLength(blockIndex);
    var charOffset = clamp(anchor && anchor.charOffset ? anchor.charOffset : 0, 0, length);
    state.lastAnchor = { blockIndex: blockIndex, charOffset: charOffset };

    var element = blocks[blockIndex];
    var rect = element.getBoundingClientRect();
    var y = window.scrollY || window.pageYOffset || 0;
    var maximum = maxScroll();
    var target;
    if (blockIndex === blocks.length - 1 && charOffset >= length) {
      target = maximum;
    } else if (blockIndex === blocks.length - 1 && length === 0) {
      target = maximum;
    } else {
      var blockTop = rect.top + y;
      var inside = length > 0 ? (charOffset / length) * rect.height : 0;
      target = blockTop + inside - readingLine();
    }
    target = Math.round(clamp(target, 0, maximum));

    state.suppress = true;
    if (state.reportTimer) {
      clearTimeout(state.reportTimer);
      state.reportTimer = null;
    }
    window.scrollTo(0, target);
    if (state.suppressTimer) clearTimeout(state.suppressTimer);
    var finish = function () {
      state.suppress = false;
      state.suppressTimer = null;
      state.lastReported = '';
      if (report) {
        post({
          type: 'position',
          source: 'command',
          blockIndex: blockIndex,
          charOffset: charOffset,
          progression: maximum > 0 ? clamp(target / maximum, 0, 1) : 0
        });
      }
    };
    requestAnimationFrame(function () {
      requestAnimationFrame(function () {
        state.suppressTimer = setTimeout(finish, 160);
      });
    });
  }

  async function renderHtml(config) {
    var response = await fetch(config.contentUrl, { cache: 'no-store' });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    var html = await response.text();
    rootEl.innerHTML = html;
    state.blocks = Array.prototype.slice.call(rootEl.querySelectorAll('[data-flow-block]'));
  }

  async function renderDocx(config) {
    await loadScript('/reader/vendor/jszip.min.js');
    await loadScript('/reader/vendor/docx-preview.min.js');
    if (!window.docx || typeof window.docx.renderAsync !== 'function') {
      throw new Error('docx-preview недоступен');
    }
    var response = await fetch(config.contentUrl, { cache: 'no-store' });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    var buffer = await response.arrayBuffer();
    // Третий аргумент docx-preview — styleContainer, содержимое которого
    // библиотека очищает. Передавать document.head нельзя: это удалит CSP,
    // viewport и стили оболочки из <head>. Без него стили лягут в rootEl.
    await window.docx.renderAsync(buffer, rootEl, undefined, {
      className: 'docx',
      inWrapper: true,
      ignoreWidth: true,
      ignoreHeight: true,
      ignoreFonts: false,
      breakPages: true,
      ignoreLastRenderedPageBreak: true,
      renderHeaders: true,
      renderFooters: true,
      renderFootnotes: true,
      renderEndnotes: true,
      renderComments: false,
      renderChanges: false,
      renderAltChunks: false,
      useBase64URL: true,
      experimental: false,
      debug: false
    });
    state.blocks = collectDocxBlocks();
  }

  async function handleStart(config) {
    if (state.started || !config) return;
    state.started = true;
    state.config = config;
    state.lastAnchor = {
      blockIndex: (config.anchor && config.anchor.blockIndex) || 0,
      charOffset: (config.anchor && config.anchor.charOffset) || 0
    };
    try {
      applyPreferences(config.preferences || {});
      if (config.mode === 'docx') {
        await renderDocx(config);
      } else {
        await renderHtml(config);
      }
      await enhanceContent(config);
      decorateBlocks();
      if (config.mode === 'docx') {
        var texts = [];
        for (var i = 0; i < state.blocks.length; i++) {
          texts.push(normalize(state.blocks[i].textContent));
        }
        post({ type: 'blocks', blocks: texts });
      }
      requestAnimationFrame(function () {
        requestAnimationFrame(function () {
          applyAnchor(state.lastAnchor, false);
          state.suppress = false;
        });
      });
    } catch (error) {
      post({ type: 'error', message: String(error && error.message ? error.message : error) });
    }
  }

  window.__readerReceive = function (message) {
    if (!message) return;
    if (message.type === 'start') {
      handleStart(message);
    } else if (message.type === 'goTo') {
      if (state.started) applyAnchor(message, true);
    } else if (message.type === 'preferences') {
      if (state.started) {
        applyPreferences(message.preferences || {});
        var afterPreferences = function () {
          requestAnimationFrame(function () {
            requestAnimationFrame(function () {
              applyAnchor(state.lastAnchor, false);
            });
          });
        };
        var enhancements = (state.config && state.config.enhancements) || [];
        if (enhancements.indexOf('mermaid') >= 0) {
          renderMermaidElements(message.preferences || {}, true).then(afterPreferences, afterPreferences);
        } else {
          afterPreferences();
        }
      }
    }
  };

  window.addEventListener('scroll', scheduleUserReport, { passive: true });
  window.addEventListener('resize', function () {
    if (state.started && !state.suppress) scheduleUserReport();
  });

  // Управляющие, пробельные и невидимые format-символы не должны попадать
  // внутрь URL: браузер может проигнорировать часть из них в схеме.
  var UNSAFE_URL_CHARACTERS =
    /[\u0000-\u0020\u007F-\u00A0\u00AD\u061C\u1680\u180E\u2000-\u200F\u2028-\u202F\u205F-\u206F\u3000\uFEFF\uFFF9-\uFFFB]/;

  function linkScheme(value) {
    var colon = value.indexOf(':');
    if (colon <= 0) return null;
    var prefix = value.slice(0, colon);
    if (!/^[A-Za-z][A-Za-z0-9+.-]*$/.test(prefix)) return null;
    return prefix.toLowerCase();
  }

  function isSafeExternalLink(href) {
    if (!href || href.charAt(0) === '#' || UNSAFE_URL_CHARACTERS.test(href)) return false;
    if (href.indexOf('//') === 0 || href.indexOf('\\') >= 0) return false;
    var scheme = linkScheme(href);
    if (!scheme) return true;
    var rest = href.slice(scheme.length + 1);
    if (scheme === 'http' || scheme === 'https') {
      if (rest.slice(0, 2) !== '//') return false;
      var afterSlashes = rest.slice(2);
      var end = afterSlashes.search(/[\/?#]/);
      var authority = end < 0 ? afterSlashes : afterSlashes.slice(0, end);
      return authority.length > 0;
    }
    if (scheme === 'mailto') return rest.length > 0;
    if (scheme === 'file' || scheme === 'content') return /[^/]/.test(rest);
    return false;
  }

  function decodeFragmentId(encodedId) {
    try {
      return decodeURIComponent(encodedId);
    } catch (error) {
      return encodedId;
    }
  }

  function findFragmentTarget(encodedId) {
    if (!encodedId) return null;
    var candidates = [];
    var decoded = decodeFragmentId(encodedId);
    if (decoded) candidates.push(decoded);
    if (encodedId !== decoded) candidates.push(encodedId);
    for (var c = 0; c < candidates.length; c++) {
      var candidate = candidates[c];
      var byId = document.getElementById(candidate);
      if (byId) return byId;
      if (typeof document.getElementsByName === 'function') {
        var named = document.getElementsByName(candidate);
        for (var n = 0; n < named.length; n++) {
          var element = named[n];
          if (element && element.tagName && String(element.tagName).toUpperCase() === 'A') {
            return element;
          }
        }
      }
    }
    return null;
  }

  function afterFragmentScroll(destination) {
    // Переход по якорю — действие пользователя: снимаем подавление
    // программной прокрутки и гарантированно отправляем новую позицию.
    state.suppress = false;
    if (state.suppressTimer) {
      clearTimeout(state.suppressTimer);
      state.suppressTimer = null;
    }
    state.lastReported = '';
    // Заголовок/блок к якорю ставим на линию чтения, а не вплотную к верхнему
    // краю: WebView занимает весь экран и верх текста иначе перекрывается
    // системной строкой состояния. Для первого блока прокрутка всё равно 0.
    var block = closestFlowBlock(destination);
    if (block && state.blocks && state.blocks.indexOf(block) >= 0) {
      var rect = block.getBoundingClientRect();
      var y = window.scrollY || window.pageYOffset || 0;
      var target = Math.round(clamp(rect.top + y - readingLine(), 0, maxScroll()));
      window.scrollTo(0, target);
    } else {
      destination.scrollIntoView({ block: 'start' });
    }
    scheduleUserReport();
    setTimeout(scheduleUserReport, 80);
  }

  document.addEventListener('click', function (event) {
    var target = event.target;
    if (!target || typeof target.closest !== 'function') return;
    var anchor = target.closest('a[href]');
    if (!anchor) return;
    var href = (anchor.getAttribute('href') || '').trim();
    // Любой клик по ссылке не должен навигировать WebView: внутренний якорь
    // прокручиваем сами, безопасную внешнюю/локальную ссылку отдаём мосту,
    // а небезопасную схему просто гасим.
    event.preventDefault();
    if (href.charAt(0) === '#') {
      var destination = findFragmentTarget(href.slice(1));
      if (destination && typeof destination.scrollIntoView === 'function') {
        afterFragmentScroll(destination);
      }
      return;
    }
    if (isSafeExternalLink(href)) {
      post({ type: 'link', url: href });
    }
  }, true);

  function closestFlowBlock(node) {
    var element = node && node.nodeType === 1 ? node : null;
    if (!element && node && node.parentNode && node.parentNode.nodeType === 1) {
      element = node.parentNode;
    }
    while (element) {
      if (element.nodeType === 1 && element.hasAttribute && element.hasAttribute('data-flow-block')) {
        return element;
      }
      element = element.parentElement;
    }
    return null;
  }

  /**
   * Смещение границы DOM Range внутри блока в нормализованном тексте
   * normalize(block.textContent) — в единицах UTF-16, как String.length.
   * Это то же пространство координат, в котором webflow считает blockLength()
   * и восстанавливает позицию applyAnchor().
   */
  function normalizedOffsetAt(raw, rawOffset) {
    var prefix = raw.slice(0, rawOffset);
    var collapsed = prefix.replace(/\s+/g, ' ').replace(/^\s+/, '');
    if (!/\S/.test(raw.slice(rawOffset))) {
      collapsed = collapsed.replace(/\s+$/, '');
    }
    return collapsed.length;
  }

  function rawOffsetInBlock(block, node, offset) {
    try {
      var range = document.createRange();
      range.selectNodeContents(block);
      range.setEnd(node, offset);
      return range.toString().length;
    } catch (error) {
      return -1;
    }
  }

  function anchorInsideBlock(block, index, node, offset) {
    var raw = block.textContent || '';
    var rawOffset = rawOffsetInBlock(block, node, offset);
    if (rawOffset < 0 || rawOffset > raw.length) return null;
    return {
      blockIndex: index,
      charOffset: normalizedOffsetAt(raw, rawOffset)
    };
  }

  function comparePointWithBlock(block, node, offset) {
    try {
      var range = document.createRange();
      range.selectNodeContents(block);
      return range.comparePoint(node, offset);
    } catch (error) {
      return null;
    }
  }

  /**
   * Якорь для конца DOM Range. Граница внутри блока даёт смещение по тексту
   * этого блока. Граница-контейнер между блоками (например, «выделить всё»)
   * привязывается началом к следующему блоку, а концом — к предыдущему.
   */
  function anchorAtBoundary(node, offset, preferFollowing) {
    if (!state.blocks || state.blocks.length === 0) return null;
    var block = closestFlowBlock(node);
    if (block) {
      var index = state.blocks.indexOf(block);
      if (index < 0) return null;
      return anchorInsideBlock(block, index, node, offset);
    }
    var before = -1;
    var after = -1;
    for (var i = 0; i < state.blocks.length; i++) {
      var relation = comparePointWithBlock(state.blocks[i], node, offset);
      if (relation === null) return null;
      if (relation === 1) {
        before = i;
      } else if (relation === -1) {
        after = i;
        break;
      } else {
        return null;
      }
    }
    if (preferFollowing && after >= 0) {
      return { blockIndex: after, charOffset: 0 };
    }
    if (before >= 0) {
      return { blockIndex: before, charOffset: normalize(state.blocks[before].textContent || '').length };
    }
    if (after >= 0) {
      return { blockIndex: after, charOffset: 0 };
    }
    return null;
  }

  function selectionRange(selection) {
    if (!selection || selection.rangeCount < 1 || selection.isCollapsed) return null;
    var range = selection.getRangeAt(0);
    var start = anchorAtBoundary(range.startContainer, range.startOffset, true);
    var end = anchorAtBoundary(range.endContainer, range.endOffset, false);
    if (!start || !end) return null;
    if (start.blockIndex > end.blockIndex) return null;
    // Несхлопнутый Range с непустым текстом не может дать нулевой диапазон в
    // нормализованном тексте; такой результат означал бы границу вне блоков.
    if (start.blockIndex === end.blockIndex && start.charOffset >= end.charOffset) return null;
    return {
      startBlockIndex: start.blockIndex,
      startCharOffset: start.charOffset,
      endBlockIndex: end.blockIndex,
      endCharOffset: end.charOffset
    };
  }

  var selectionTimer = null;
  document.addEventListener('selectionchange', function () {
    if (selectionTimer) clearTimeout(selectionTimer);
    selectionTimer = setTimeout(function () {
      selectionTimer = null;
      var selection = window.getSelection ? window.getSelection() : null;
      var text = selection ? selection.toString().trim() : '';
      if (text.length > 5000) text = text.slice(0, 5000);
      var range = text ? selectionRange(selection) : null;
      // Сравниваем текст вместе с диапазоном: тот же текст в другом месте
      // документа должен дать новое событие с новыми якорями.
      var key = text;
      if (range) {
        key = text + '\n' + range.startBlockIndex + ':' + range.startCharOffset +
          ':' + range.endBlockIndex + ':' + range.endCharOffset;
      }
      if (key !== state.lastSelection) {
        state.lastSelection = key;
        var message = { type: 'selection', text: text };
        if (range) message.range = range;
        post(message);
      }
    }, 220);
  });

  post({ type: 'ready' });
})();
