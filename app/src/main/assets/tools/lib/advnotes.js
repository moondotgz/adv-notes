/*
 * Adv Notes web-tool API. Injected automatically into every web tool; including it yourself with
 * <script src="https://appassets.androidplatform.net/assets/tools/lib/advnotes.js"></script>
 * is harmless. Full reference: docs/TOOLS.md
 */
(function () {
  if (window.AdvNotes || !window.AdvNotesNative) return;
  var N = window.AdvNotesNative;
  var pending = {};
  // Translations of this tool for the app language: { "English text": "translation", "_meta": {...} }
  var STR = {};
  try { STR = N.strings ? JSON.parse(N.strings()) || {} : {}; } catch (e) { STR = {}; }
  function t(key) {
    var s = (typeof STR[key] === 'string' && STR[key]) ? STR[key] : String(key);
    for (var i = 1; i < arguments.length; i++) s = s.split('{' + (i - 1) + '}').join(String(arguments[i]));
    return s;
  }
  // Translates text nodes and placeholder/title/aria-label attributes whose whole text is a key.
  // Mixed text (numbers, names…) is translated by the tool itself with AdvNotes.t().
  var ATTRS = ['placeholder', 'title', 'aria-label'];
  function norm(x) { return String(x).replace(/\s+/g, ' ').trim(); }
  function translateNode(root) {
    if (!root || root.nodeType === 8) return;
    if (root.nodeType === 3) {
      var raw = root.nodeValue, k = norm(raw);
      if (k && typeof STR[k] === 'string' && STR[k] && k !== STR[k]) {
        var lead = raw.match(/^\s*/)[0], trail = raw.match(/\s*$/)[0];
        root.nodeValue = lead + STR[k] + trail;
      }
      return;
    }
    if (root.nodeType !== 1 || /^(SCRIPT|STYLE|TEXTAREA)$/.test(root.tagName) || root.getAttribute('translate') === 'no') return;
    for (var a = 0; a < ATTRS.length; a++) {
      var v = root.getAttribute(ATTRS[a]), vk = v && norm(v);
      if (vk && typeof STR[vk] === 'string' && STR[vk] && STR[vk] !== vk) root.setAttribute(ATTRS[a], STR[vk]);
    }
    for (var c = root.firstChild; c; c = c.nextSibling) translateNode(c);
  }
  function hasStrings() { for (var k in STR) if (k !== '_meta') return true; return false; }
  var seq = 0;

  function call(method, args, onProgress) {
    return new Promise(function (resolve, reject) {
      var id = ++seq;
      pending[id] = { resolve: resolve, reject: reject, onProgress: onProgress };
      N.request(id, method, JSON.stringify(args || {}));
    });
  }

  window.AdvNotes = {
    /** "light" or "dark", following the app theme. */
    theme: N.theme(),
    /** App language tag, e.g. "en" or "pt-BR", and its name ("Português (Brasil)"). */
    lang: N.language ? N.language() : 'en',
    /** False when the user switched AI features off; elements with a data-ai attribute are hidden then. */
    aiEnabled: N.aiEnabled ? N.aiEnabled() : true,
    languageName: N.languageName ? N.languageName() : 'English',
    /**
     * Translates English UI text with this tool's i18n/<lang>.json; falls back to English.
     * t("Delete {0}?", name). Static HTML text is translated automatically.
     */
    t: t,
    /** The app's colours, e.g. colors.primary = "#3557D6" (also set as CSS variables --an-primary, --an-surface, …). */
    colors: (function () { try { return N.colors ? JSON.parse(N.colors()) : {}; } catch (e) { return {}; } })(),
    /** Name of the notebook the tool is open next to. */
    notebookTitle: N.notebookTitle(),

    /** Write text onto the current notebook page. */
    insertText: function (text) { N.insertText(String(text)); },
    /** Place an image (PNG/JPEG data URL, e.g. canvas.toDataURL()) on the page as a movable picture. */
    insertImage: N.insertImage ? function (dataUrl) { return N.insertImage(String(dataUrl)); } : undefined,
    /** Show a short Android toast. */
    toast: function (msg) { N.toast(String(msg)); },
    /** PNG data URL of the current lasso selection, or null. */
    selectionImage: function () { return N.selectionImage() || null; },
    /** PNG data URL of the visible part of the current page. */
    pageImage: function () { return N.pageImage() || null; },

    /** Persistent per-tool storage (strings), plus JSON helpers. */
    storage: {
      get: function (k) { var v = N.storageGet(String(k)); return v === null || v === undefined ? null : v; },
      set: function (k, v) { N.storageSet(String(k), v === null || v === undefined ? null : String(v)); },
      getJSON: function (k, dflt) { try { var v = this.get(k); return v === null ? dflt : JSON.parse(v); } catch (e) { return dflt; } },
      setJSON: function (k, v) { this.set(k, JSON.stringify(v)); }
    },

    /**
     * Ask the AI provider configured in Settings.
     * opts: { system, history: [{role:"user"|"assistant", text}], image: "selection"|"page"|dataURL, onText(partial) }
     * Resolves with the full answer text.
     */
    ask: function (prompt, opts) {
      opts = opts || {};
      if (!window.AdvNotes.aiEnabled) return Promise.reject(new Error(t('AI features are turned off in Settings.')));
      return call('ai', { prompt: prompt, system: opts.system, history: opts.history, image: opts.image }, opts.onText);
    },
    /** Let the user pick a file; it is copied into the tool's storage. Resolves {name, url} or null. */
    pickFile: function (accept) { return call('pickFile', { accept: accept || ['*/*'] }); },
    /** Files in the tool's storage: [{name, url, size}]. */
    files: function () { return call('listFiles', {}); },
    deleteFile: function (name) { return call('deleteFile', { name: name }); },

    _resolve: function (id, ok, payload) {
      var p = pending[id];
      if (!p) return;
      delete pending[id];
      if (ok) p.resolve(payload); else p.reject(new Error(payload));
    },
    _progress: function (id, text) {
      var p = pending[id];
      if (p && p.onProgress) p.onProgress(text);
    }
  };
  // Android WebView opens <select> as a full-screen system dialog that doesn't fit the tool panel.
  // Tools get a small in-page menu instead. The <select> stays the source of truth (its value and
  // input/change events), so tool code works unchanged.
  function selectMenus() {
    var menu = null;
    function close() { if (menu) { menu.parentNode && menu.parentNode.removeChild(menu); menu = null; } }
    function open(sel) {
      close();
      var r = sel.getBoundingClientRect();
      menu = document.createElement('div');
      menu.setAttribute('role', 'listbox');
      menu.className = 'an-select-menu';
      menu.style.cssText = 'position:fixed;z-index:2147483647;overflow-y:auto;padding:6px 0;border-radius:14px;box-sizing:border-box;' +
        'background:var(--an-surfaceContainer,#F3EDF7);color:var(--an-onSurface,#1C1B1F);box-shadow:0 6px 20px rgba(0,0,0,.28);' +
        'font:15px/1.3 Roboto,system-ui,sans-serif;max-width:calc(100vw - 16px);min-width:' + Math.max(r.width, 140) + 'px';
      var picked = null;
      for (var i = 0; i < sel.options.length; i++) (function (o, i) {
        if (o.hidden) return;
        var it = document.createElement('div');
        it.setAttribute('role', 'option');
        it.textContent = o.label || o.text;
        var on = i === sel.selectedIndex;
        it.style.cssText = 'padding:12px 18px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;cursor:pointer;' +
          (o.disabled ? 'opacity:.4;' : '') +
          (on ? 'background:var(--an-secondaryContainer,#E8DEF8);color:var(--an-onSecondaryContainer,#1D192B);font-weight:600;' : '');
        if (on) picked = it;
        if (!o.disabled) it.addEventListener('click', function (e) {
          e.stopPropagation();
          var changed = sel.selectedIndex !== i;
          sel.selectedIndex = i;
          close();
          if (changed) {
            sel.dispatchEvent(new Event('input', { bubbles: true }));
            sel.dispatchEvent(new Event('change', { bubbles: true }));
          }
        });
        menu.appendChild(it);
      })(sel.options[i], i);
      document.body.appendChild(menu);
      var vh = window.innerHeight, vw = window.innerWidth;
      var below = vh - r.bottom - 12, above = r.top - 12, h = menu.scrollHeight;
      var down = below >= Math.min(h, 260) || below >= above;
      var maxH = Math.max(120, down ? below : above);
      menu.style.maxHeight = maxH + 'px';
      menu.style.top = (down ? r.bottom + 4 : Math.max(8, r.top - 4 - Math.min(h, maxH))) + 'px';
      menu.style.left = Math.max(8, Math.min(r.left, vw - menu.offsetWidth - 8)) + 'px';
      if (picked) menu.scrollTop = Math.max(0, picked.offsetTop - menu.clientHeight / 2 + picked.offsetHeight / 2);
    }
    // A tap on a select fires pointerdown, then mousedown, whose default action opens the system popup.
    document.addEventListener('pointerdown', function (e) { if (menu && !menu.contains(e.target)) close(); }, true);
    document.addEventListener('mousedown', function (e) {
      var sel = e.target && e.target.closest ? e.target.closest('select') : null;
      if (!sel || sel.multiple || sel.size > 1 || sel.disabled || sel.hasAttribute('data-native')) return;
      e.preventDefault();
      open(sel);
    }, true);
    document.addEventListener('keydown', function (e) { if (e.key === 'Escape') close(); }, true);
    window.addEventListener('resize', close);
    document.addEventListener('scroll', function (e) { if (menu && !menu.contains(e.target)) close(); }, true);
  }
  // May run at document start, before <html> exists.
  function ready() {
    var root = document.documentElement;
    if (!window.AdvNotes.aiEnabled) {
      var st = document.createElement('style');
      st.textContent = '[data-ai]{display:none !important}';
      (document.head || root).appendChild(st);
    }
    root.setAttribute('data-theme', window.AdvNotes.theme);
    var c = window.AdvNotes.colors;
    for (var k in c) root.style.setProperty('--an-' + k, c[k]);
    if (hasStrings()) {
      document.documentElement.setAttribute('lang', window.AdvNotes.lang);
      var go = function () {
        translateNode(document.body);
        new MutationObserver(function (muts) {
          for (var i = 0; i < muts.length; i++) {
            var m = muts[i];
            if (m.type === 'characterData') translateNode(m.target);
            else if (m.type === 'attributes') translateNode(m.target);
            else for (var j = 0; j < m.addedNodes.length; j++) translateNode(m.addedNodes[j]);
          }
        }).observe(document.body, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ATTRS });
      };
      if (document.body) go(); else document.addEventListener('DOMContentLoaded', go);
    }
    selectMenus();
    window.dispatchEvent(new Event('advnotesready'));
  }
  if (document.documentElement) ready();
  else document.addEventListener('readystatechange', function once() {
    if (!document.documentElement) return;
    document.removeEventListener('readystatechange', once);
    ready();
  });
})();
