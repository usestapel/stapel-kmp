/*
 * Stapel browser check: decides, before any WebAssembly is fetched, whether this browser can run a
 * Kotlin/Wasm + Compose app, then either loads the app or shows the static "not supported" page.
 *
 * Usage, in <head>:
 *   <script src="browser-check.js" data-app="app.js" data-exceptions="legacy"></script>
 * and a hidden <div id="stapel-unsupported"> in <body> holding elements marked data-stapel-text="title|body|missing".
 *
 *   data-app         the bundle to load when the browser qualifies.
 *   data-exceptions  the exception-handling encoding the app's module uses: "legacy" (try/catch, the
 *                    Kotlin/Wasm default) or "new" (try_table, -Xwasm-use-new-exception-proposal).
 *
 * Each requirement is probed by validating a minimal module that uses exactly that feature, so the
 * decision follows what the engine accepts, not the user agent string:
 *   wasm-gc          a struct type and struct.new (final GC encoding: Chrome 119, Firefox 120, Safari 18.2)
 *   wasm-exceptions  a tag and try/catch (legacy) or try_table (new)
 *   webgl2           a WebGL 2 context (Skiko draws through it)
 *
 * The result is globalThis.stapelBrowserCheck = { supported, missing: [...] }. Texts come from
 * STAPEL_BROWSER_TEXTS by the first matching navigator language; an app adds languages or overrides
 * texts by defining globalThis.stapelBrowserTexts = { <lang>: { title, body, missing } } before this script.
 */
(function () {
  'use strict';
  var HEADER = [0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00];
  var PROBES = {
    // (type (struct)) (func (result (ref 0)) struct.new 0)
    gc: [0x01, 0x08, 0x02, 0x5f, 0x00, 0x60, 0x00, 0x01, 0x64, 0x00, 0x03, 0x02, 0x01, 0x01,
      0x0a, 0x07, 0x01, 0x05, 0x00, 0xfb, 0x00, 0x00, 0x0b],
    // (tag) (func try catch 0 end)
    legacy: [0x01, 0x04, 0x01, 0x60, 0x00, 0x00, 0x03, 0x02, 0x01, 0x00, 0x0d, 0x03, 0x01, 0x00, 0x00,
      0x0a, 0x09, 0x01, 0x07, 0x00, 0x06, 0x40, 0x07, 0x00, 0x0b, 0x0b],
    // (func try_table end)
    'new': [0x01, 0x04, 0x01, 0x60, 0x00, 0x00, 0x03, 0x02, 0x01, 0x00,
      0x0a, 0x08, 0x01, 0x06, 0x00, 0x1f, 0x40, 0x00, 0x0b, 0x0b]
  };
  var STAPEL_BROWSER_TEXTS = {
    en: {
      title: 'This browser cannot open the app',
      body: 'It needs a recent browser: Chrome or Edge 119, Firefox 120 or Safari 18.2, or newer. Update the browser or open the page in another one.',
      missing: 'Missing: '
    },
    ru: {
      title: 'Этот браузер не может открыть приложение',
      body: 'Нужен современный браузер: Chrome или Edge 119, Firefox 120, Safari 18.2 или новее. Обновите браузер или откройте страницу в другом.',
      missing: 'Не хватает: '
    }
  };

  function accepts(bytes) {
    try {
      return typeof WebAssembly === 'object' && typeof WebAssembly.validate === 'function' &&
        WebAssembly.validate(new Uint8Array(HEADER.concat(bytes)));
    } catch (e) {
      return false;
    }
  }

  function hasWebGl2() {
    try {
      var canvas = document.createElement('canvas');
      return !!(canvas.getContext && canvas.getContext('webgl2'));
    } catch (e) {
      return false;
    }
  }

  function texts() {
    var table = {};
    var custom = globalThis.stapelBrowserTexts || {};
    var langs = (navigator.languages && navigator.languages.length ? navigator.languages : [navigator.language || 'en']);
    for (var i = 0; i < langs.length; i++) {
      var lang = String(langs[i]).toLowerCase().split('-')[0];
      if (custom[lang] || STAPEL_BROWSER_TEXTS[lang]) {
        table = Object.assign({}, STAPEL_BROWSER_TEXTS[lang] || STAPEL_BROWSER_TEXTS.en, custom[lang] || {});
        table.lang = lang;
        return table;
      }
    }
    table = Object.assign({}, STAPEL_BROWSER_TEXTS.en, custom.en || {});
    table.lang = 'en';
    return table;
  }

  function showUnsupported(missing) {
    var page = document.getElementById('stapel-unsupported');
    if (!page) return;
    var t = texts();
    page.setAttribute('lang', t.lang);
    var nodes = page.querySelectorAll('[data-stapel-text]');
    for (var i = 0; i < nodes.length; i++) {
      var key = nodes[i].getAttribute('data-stapel-text');
      nodes[i].textContent = key === 'missing' ? t.missing + missing.join(', ') : (t[key] || '');
    }
    page.hidden = false;
  }

  var script = document.currentScript;
  var exceptions = (script && script.getAttribute('data-exceptions')) || 'legacy';
  var missing = [];
  if (!accepts(PROBES.gc)) missing.push('wasm-gc');
  if (!accepts(PROBES[exceptions === 'new' ? 'new' : 'legacy'])) missing.push('wasm-exceptions');
  if (!hasWebGl2()) missing.push('webgl2');
  globalThis.stapelBrowserCheck = { supported: missing.length === 0, missing: missing, exceptions: exceptions };

  if (missing.length === 0) {
    var app = script && script.getAttribute('data-app');
    if (app) {
      var tag = document.createElement('script');
      tag.src = app;
      document.head.appendChild(tag);
    }
  } else if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', function () { showUnsupported(missing); });
  } else {
    showUnsupported(missing);
  }
})();
