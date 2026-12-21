/* Transcriptor — interfaz. Sin dependencias: HTML + CSS + JS puro.
   Habla con Android a través del objeto `Native` (ver MainActivity.kt). */
(function () {
  'use strict';

  var N = window.Native;
  var home = document.getElementById('home');
  var layersRoot = document.getElementById('layers');
  var toasts = document.getElementById('toasts');

  if (!N) {
    home.textContent = 'Esta interfaz necesita la app Android de Transcriptor.';
    return;
  }

  /* ------------------------------------------------------------------ utilidades */

  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  // Los métodos del puente Java deben invocarse con exactamente los argumentos que declaran
  // y como métodos de `Native` (por eso no se usa apply ni argumentos extra).
  function call(name) {
    var a = arguments;
    try {
      switch (a.length) {
        case 1: return N[name]();
        case 2: return N[name](a[1]);
        case 3: return N[name](a[1], a[2]);
        default: return N[name](a[1], a[2], a[3]);
      }
    } catch (e) { console.error('Native.' + name, e); return null; }
  }
  function callJson(name) {
    var r = call.apply(null, arguments);
    if (!r) return null;
    try { return JSON.parse(r); } catch (e) { return null; }
  }
  function pad(n) { return (n < 10 ? '0' : '') + n; }
  function clock(ms) {
    var s = Math.max(0, Math.round(ms / 1000));
    var h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), x = s % 60;
    return h ? h + ':' + pad(m) + ':' + pad(x) : m + ':' + pad(x);
  }
  function etaText(ms) {
    if (ms < 45000) return 'Falta menos de 1 min';
    var m = Math.round(ms / 60000);
    if (m <= 1) return 'Falta aprox. 1 min';
    if (m >= 90) { var h = Math.floor(m / 60), r = m % 60; return 'Faltan unas ' + h + ' h' + (r ? ' ' + r + ' min' : ''); }
    return 'Faltan unos ' + m + ' min';
  }
  function dateLabel(ts) {
    var d = new Date(ts), now = new Date();
    var day = function (x) { return new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime(); };
    var diff = Math.round((day(now) - day(d)) / 86400000);
    var hm = d.toLocaleTimeString('es', { hour: '2-digit', minute: '2-digit' });
    if (diff === 0) return 'Hoy, ' + hm;
    if (diff === 1) return 'Ayer, ' + hm;
    var opts = d.getFullYear() === now.getFullYear() ? { day: 'numeric', month: 'short' } : { day: 'numeric', month: 'short', year: 'numeric' };
    return d.toLocaleDateString('es', opts);
  }
  function wordsText(n) { return n === 1 ? '1 palabra' : n.toLocaleString('es') + ' palabras'; }

  var LANG_NAMES = { es: 'español', en: 'inglés', pt: 'portugués', fr: 'francés', de: 'alemán', it: 'italiano', ca: 'catalán', nl: 'neerlandés', pl: 'polaco', tr: 'turco', ru: 'ruso', uk: 'ucraniano', ar: 'árabe', hi: 'hindi', ja: 'japonés', ko: 'coreano', zh: 'chino' };
  function langName(c) { return LANG_NAMES[c] || c || ''; }

  var LANGS = [['auto', 'Automático'], ['es', 'Español'], ['en', 'English'], ['pt', 'Português'], ['fr', 'Français'], ['de', 'Deutsch'], ['it', 'Italiano'], ['ca', 'Català'], ['nl', 'Nederlands'], ['pl', 'Polski'], ['tr', 'Türkçe'], ['ru', 'Русский'], ['uk', 'Українська'], ['ar', 'العربية'], ['hi', 'हिन्दी'], ['ja', '日本語'], ['ko', '한국어'], ['zh', '中文']];
  var QUALITY = [
    { id: 'tiny', name: 'Rápida', mb: 32, blurb: 'La más veloz. Sirve para borradores, pero se equivoca más.' },
    { id: 'base', name: 'Equilibrada', mb: 60, blurb: 'Buena precisión y buena velocidad. La recomendada.' },
    { id: 'small', name: 'Precisa', mb: 190, blurb: 'Acierta más con acentos y ruido. Tarda más y gasta más batería.' }
  ];

  /* Ondas deterministas (cada archivo tiene la suya) */
  function hash(str) {
    var h = 2166136261;
    for (var i = 0; i < str.length; i++) { h ^= str.charCodeAt(i); h = Math.imul(h, 16777619); }
    return h >>> 0;
  }
  function rng(seed) {
    return function () {
      seed |= 0; seed = (seed + 0x6D2B79F5) | 0;
      var t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
      t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
  }
  function barHeights(seedStr, n, lo) {
    var r = rng(hash(seedStr || 'x')), a = r() * 6, b = r() * 6, out = [];
    for (var i = 0; i < n; i++) {
      var v = Math.abs(Math.sin(i * 0.5 + a) * 0.55 + Math.sin(i * 1.31 + b) * 0.3 + (r() - 0.5) * 0.5);
      out.push(Math.round(lo + (100 - lo) * Math.min(1, 0.22 + 0.78 * v)));
    }
    return out;
  }

  /* Iconos de trazo (24×24) */
  var ICONS = {
    upload: '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="17 8 12 3 7 8"/><line x1="12" y1="3" x2="12" y2="15"/>',
    sliders: '<line x1="4" y1="21" x2="4" y2="14"/><line x1="4" y1="10" x2="4" y2="3"/><line x1="12" y1="21" x2="12" y2="12"/><line x1="12" y1="8" x2="12" y2="3"/><line x1="20" y1="21" x2="20" y2="16"/><line x1="20" y1="12" x2="20" y2="3"/><line x1="1" y1="14" x2="7" y2="14"/><line x1="9" y1="8" x2="15" y2="8"/><line x1="17" y1="16" x2="23" y2="16"/>',
    back: '<line x1="19" y1="12" x2="5" y2="12"/><polyline points="12 19 5 12 12 5"/>',
    down: '<polyline points="6 9 12 15 18 9"/>',
    more: '<circle cx="12" cy="5" r="1.4"/><circle cx="12" cy="12" r="1.4"/><circle cx="12" cy="19" r="1.4"/>',
    search: '<circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>',
    copy: '<rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>',
    check: '<polyline points="20 6 9 17 4 12"/>',
    share: '<circle cx="18" cy="5" r="3"/><circle cx="6" cy="12" r="3"/><circle cx="18" cy="19" r="3"/><line x1="8.59" y1="13.51" x2="15.42" y2="17.49"/><line x1="15.41" y1="6.51" x2="8.59" y2="10.49"/>',
    save: '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="7 10 12 15 17 10"/><line x1="12" y1="15" x2="12" y2="3"/>',
    edit: '<path d="M12 20h9"/><path d="M16.5 3.5a2.121 2.121 0 0 1 3 3L7 19l-4 1 1-4L16.5 3.5z"/>',
    trash: '<polyline points="3 6 5 6 21 6"/><path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6"/><path d="M10 11v6M14 11v6"/><path d="M9 6V4a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2"/>',
    right: '<polyline points="9 18 15 12 9 6"/>',
    x: '<line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>'
  };
  function ic(name, size) {
    var s = size || 22;
    return '<svg class="ic" width="' + s + '" height="' + s + '" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + ICONS[name] + '</svg>';
  }
  var LOGO = '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="2" y="9" width="3.2" height="6" rx="1.6"/><rect x="7.2" y="5" width="3.2" height="14" rx="1.6"/><rect x="12.4" y="2" width="3.2" height="20" rx="1.6"/><rect x="17.6" y="7" width="3.2" height="10" rx="1.6"/></svg>';

  /* ------------------------------------------------------------------ estado */

  var S = {
    settings: { model: 'base', lang: 'auto', theme: 'auto', fs: 1 },
    models: [],
    list: [],
    engine: { running: false, doneIds: [], errors: [], tail: [] },
    q: '',
    searchOpen: false,
    open: null,
    ts: false,
    overlay: null
  };
  var stack = [];

  function saveSettings() { call('setSettings', JSON.stringify(S.settings)); }
  function refreshModels() { S.models = callJson('getModels') || []; }
  function refreshList() { S.list = callJson('listTranscripts') || []; renderHome(); }

  function applyTheme() {
    var pref = S.settings.theme || 'auto';
    var dark = pref === 'dark' || (pref === 'auto' && call('systemDark') === true);
    var root = document.documentElement;
    root.setAttribute('data-theme', dark ? 'dark' : 'light');
    root.setAttribute('data-fs', String(S.settings.fs == null ? 1 : S.settings.fs));
    var bg = (getComputedStyle(root).getPropertyValue('--paper') || '').trim() || '#eef1f6';
    call('setBars', bg, dark);
  }

  /* ------------------------------------------------------------------ avisos */

  function toast(msg, action) {
    var el = document.createElement('div');
    el.className = 'toast';
    el.innerHTML = '<span>' + esc(msg) + '</span>' + (action ? '<button type="button">' + esc(action.label) + '</button>' : '');
    var gone = false;
    function dismiss() {
      if (gone) return;
      gone = true;
      el.classList.add('out');
      setTimeout(function () { el.remove(); }, 220);
    }
    if (action) el.querySelector('button').addEventListener('click', function () { action.fn(); dismiss(); });
    toasts.appendChild(el);
    while (toasts.children.length > 2) toasts.firstChild.remove();
    setTimeout(dismiss, action ? 5200 : 3300);
  }

  /* ------------------------------------------------------------------ capas y hojas */

  function register(el, extra) {
    var layer = { el: el, kind: extra && extra.kind, closed: false, onClose: null };
    layer.close = function () {
      if (layer.closed) return;
      layer.closed = true;
      var i = stack.indexOf(layer);
      if (i >= 0) stack.splice(i, 1);
      el.classList.remove('in');
      setTimeout(function () { el.remove(); }, 340);
      syncToastOffset();
      if (layer.onClose) layer.onClose();
    };
    stack.push(layer);
    layersRoot.appendChild(el);
    void el.offsetWidth;
    el.classList.add('in');
    syncToastOffset();
    return layer;
  }
  function makeLayer(kind, html) {
    var el = document.createElement('section');
    el.className = 'layer' + (kind === 'rise' ? ' rise' : '');
    el.innerHTML = html;
    return register(el, { kind: kind === 'rise' ? 'progress' : 'page' });
  }
  function sheet(html) {
    var wrap = document.createElement('div');
    wrap.className = 'sheet-wrap';
    wrap.innerHTML = '<div class="scrim"></div><div class="sheet" role="dialog" aria-modal="true"><div class="grab"></div>' + html + '</div>';
    var layer = register(wrap, { kind: 'sheet' });
    wrap.querySelector('.scrim').addEventListener('click', layer.close);
    return layer;
  }
  function closeTop() {
    var l = stack[stack.length - 1];
    if (!l) return false;
    l.close();
    return true;
  }
  function syncToastOffset() {
    var hasBar = stack.some(function (l) { return l.kind === 'page' && l.el.querySelector('.actionbar'); });
    document.documentElement.style.setProperty('--toast-bottom', hasBar ? '96px' : '20px');
  }

  /* ------------------------------------------------------------------ inicio */

  function miniHtml() {
    return '<button class="mini" type="button" data-act="progress" aria-label="Ver progreso">' +
      '<div class="mini-top"><span id="miniTitle">Transcribiendo</span><b id="miniPct"></b></div>' +
      '<div class="mini-track" id="miniTrack"><i id="miniBar"></i></div>' +
      '<span class="mini-name" id="miniName"></span></button>';
  }
  function itemHtml(t) {
    var bars = barHeights(t.id, 7, 25).map(function (h) { return '<i style="--h:' + h + '"></i>'; }).join('');
    return '<div class="item">' +
      '<button class="item-main" type="button" data-act="open" data-id="' + esc(t.id) + '">' +
      '<span class="thumb">' + bars + '<time>' + clock(t.durationMs) + '</time></span>' +
      '<span><span class="t-title">' + esc(t.title) + '</span><span class="t-date">' + esc(dateLabel(t.createdAt)) + '</span><span class="t-snip">' + esc(t.preview) + '</span></span>' +
      '</button>' +
      '<button class="kebab" type="button" data-act="menu" data-id="' + esc(t.id) + '" aria-label="Más opciones de ' + esc(t.title) + '">' + ic('more') + '</button></div>';
  }
  function emptyHtml() {
    return '<div class="empty"><svg viewBox="0 0 112 84" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' +
      '<rect x="4" y="4" width="64" height="44" rx="8"/><path d="M30 18l16 8-16 8z" fill="currentColor"/><path d="M80 14h28M80 26h20M80 38h26M4 64h104M4 76h70"/></svg>' +
      '<h3>Aquí aparecerán tus transcripciones</h3>' +
      '<p>Elige un video de tu galería o de Descargas. También puedes compartirlo hacia Transcriptor desde otra app.</p></div>';
  }
  function listHtml() {
    if (!S.list.length) return emptyHtml();
    var q = S.q.trim().toLowerCase();
    var items = q ? S.list.filter(function (t) { return (t.title + ' ' + t.preview).toLowerCase().indexOf(q) >= 0; }) : S.list;
    if (!items.length) return '<div class="empty"><h3>Sin resultados</h3><p>Ninguna transcripción coincide con «' + esc(S.q) + '».</p></div>';
    return items.map(itemHtml).join('');
  }

  function renderHome() {
    var st = S.settings, e = S.engine;
    var q = QUALITY.filter(function (x) { return x.id === st.model; })[0] || QUALITY[1];
    var lang = LANGS.filter(function (l) { return l[0] === st.lang; })[0] || LANGS[0];
    var showSearch = S.list.length >= 6;
    home.innerHTML =
      '<header class="appbar"><div class="brand"><span class="logo">' + LOGO + '</span><span>Transcriptor</span></div>' +
      '<button class="icon-btn" type="button" data-act="settings" aria-label="Ajustes">' + ic('sliders', 24) + '</button></header>' +
      '<section class="intro"><h1>Pasa tus videos a&nbsp;texto.</h1>' +
      '<p>Se transcribe en tu teléfono. Sin internet, sin cuentas, sin subir nada.</p>' +
      '<button class="cta" type="button" data-act="pick">' + ic('upload', 26) + '<span>Elegir video o audio</span></button>' +
      '<div class="chips">' +
      '<button class="chip" type="button" data-act="lang"><span class="chip-k">Idioma</span><span class="chip-v">' + esc(lang[1]) + '</span>' + ic('down', 16) + '</button>' +
      '<button class="chip" type="button" data-act="quality"><span class="chip-k">Calidad</span><span class="chip-v">' + esc(q.name) + '</span>' + ic('down', 16) + '</button>' +
      '</div></section>' +
      (e.running && !S.overlay ? miniHtml() : '') +
      '<section class="recents"><div class="rowtop"><h2>Recientes</h2>' +
      (showSearch ? '<button class="icon-btn" type="button" data-act="search" aria-label="Buscar">' + ic('search', 22) + '</button>' : '') + '</div>' +
      (showSearch && S.searchOpen ? '<label class="search">' + ic('search', 20) + '<input id="q" type="search" placeholder="Buscar en tus transcripciones" value="' + esc(S.q) + '" autocomplete="off"></label>' : '') +
      '<div id="list">' + listHtml() + '</div></section>';
    if (e.running && !S.overlay) updateMini();
  }

  function updateMini() {
    var e = S.engine, bar = document.getElementById('miniBar');
    if (!bar) return;
    var det = e.progress >= 0;
    document.getElementById('miniTrack').classList.toggle('indet', !det);
    bar.style.width = det ? Math.round(e.progress * 100) + '%' : '';
    document.getElementById('miniPct').textContent = det ? Math.floor(e.progress * 100) + '%' : '';
    document.getElementById('miniTitle').textContent = e.stage === 'download' ? 'Descargando el modelo' : (e.stage === 'transcribing' ? 'Transcribiendo' : 'Preparando');
    document.getElementById('miniName').textContent = e.count > 1 ? 'Archivo ' + e.index + ' de ' + e.count + ': ' + e.name : e.name;
  }

  /* ------------------------------------------------------------------ progreso ("monitor") */

  function openProgress() {
    if (S.overlay) return;
    var e = S.engine;
    var bars = barHeights(e.name || 'x', 40, 16).map(function (h, i) { return '<i style="--h:' + h + ';--i:' + i + '"></i>'; }).join('');
    var layer = makeLayer('rise',
      '<div class="top"><button class="icon-btn" type="button" data-act="close" aria-label="Minimizar">' + ic('down', 26) + '</button><span class="grow"></span><span class="pg-count" id="pgCount"></span></div>' +
      '<div class="pg"><div class="pg-name" id="pgName"></div>' +
      '<div class="monitor"><div class="big" id="pgBig"></div>' +
      '<div class="wave" id="pgWave" role="progressbar" aria-valuemin="0" aria-valuemax="100">' + bars + '</div>' +
      '<div class="mon-stage" id="pgStage"></div>' +
      '<div class="mon-times"><span id="pgElapsed"></span><span id="pgRemain"></span></div></div>' +
      '<div class="caps" id="pgCaps"></div>' +
      '<div class="pg-foot"><button class="btn-text" type="button" id="pgCancel" data-act="cancel">Cancelar</button></div></div>');
    S.overlay = layer;
    layer.onClose = function () { S.overlay = null; renderHome(); };
    updateProgress();
  }

  function updateProgress() {
    var L = S.overlay;
    if (!L) return;
    var e = S.engine;
    var $ = function (id) { return L.el.querySelector('#' + id); };
    $('pgCount').textContent = e.count > 1 ? 'Archivo ' + Math.min(e.index, e.count) + ' de ' + e.count : '';
    $('pgName').textContent = e.name || '';

    var det = e.progress >= 0;
    var pct = det ? Math.floor(e.progress * 100) : 0;
    var big = $('pgBig');
    var wave = $('pgWave');
    wave.classList.toggle('indet', !det);
    if (det) {
      big.className = 'big';
      big.innerHTML = pct + '<small>%</small>';
      var kids = wave.children, n = kids.length, on = Math.round(e.progress * n);
      for (var i = 0; i < n; i++) {
        kids[i].classList.toggle('on', i < on - 1);
        kids[i].classList.toggle('now', on > 0 && i === on - 1);
      }
      wave.setAttribute('aria-valuenow', String(pct));
    } else {
      big.className = 'big word';
      big.textContent = e.stage === 'transcribing' ? 'Transcribiendo' : 'Preparando';
      wave.removeAttribute('aria-valuenow');
    }

    var stage = $('pgStage'), el = $('pgElapsed'), re = $('pgRemain');
    if (e.stage === 'download') {
      var mb = function (b) { return Math.round(b / 1e6); };
      stage.textContent = 'Descargando el modelo de voz: ' + mb(e.dlDone) + ' de ' + mb(e.dlTotal) + ' MB. Solo se hace una vez.';
      el.textContent = ''; re.textContent = '';
    } else if (e.stage === 'transcribing') {
      stage.textContent = e.speed > 0 ? 'Transcribiendo a ' + e.speed.toFixed(1).replace('.', ',') + '× la velocidad del video' : 'Transcribiendo…';
      el.textContent = e.elapsedMs > 0 ? clock(e.elapsedMs) + ' transcurrido' : '';
      re.textContent = e.etaMs >= 0 ? etaText(e.etaMs) : '';
    } else {
      stage.textContent = 'Cargando el modelo de voz…';
      el.textContent = ''; re.textContent = '';
    }

    var caps = $('pgCaps'), key = (e.tail || []).join('\u0001');
    if (key !== L.capKey) {
      L.capKey = key;
      var tail = e.tail || [];
      caps.innerHTML = tail.length
        ? tail.map(function (t, i) { return '<div class="cap' + (i === tail.length - 1 ? ' new' : '') + '"><span>' + esc(t) + '</span></div>'; }).join('')
        : (e.stage === 'transcribing' ? '<p class="caps-note">El texto irá apareciendo aquí a medida que se transcribe.</p>' : '');
    }
    var cancel = $('pgCancel');
    cancel.disabled = !!e.cancelled;
    cancel.textContent = e.cancelled ? 'Cancelando…' : 'Cancelar';
  }

  /* ------------------------------------------------------------------ resultado */

  function paragraphs(segs) {
    var out = [], cur = '', prevEnd = 0;
    for (var i = 0; i < segs.length; i++) {
      var s = segs[i], t = String(s.t || '').trim();
      if (!t) continue;
      var gap = s.a - prevEnd;
      if (cur && ((gap > 1500 && cur.length > 180) || (cur.length > 700 && /[.!?…]$/.test(cur)))) { out.push(cur); cur = ''; }
      cur = cur ? cur + ' ' + t : t;
      prevEnd = s.b;
    }
    if (cur) out.push(cur);
    return out;
  }
  function plainText(t, withTime) {
    if (withTime) return t.segments.map(function (s) { return '[' + clock(s.a) + '] ' + String(s.t).trim(); }).join('\n');
    return paragraphs(t.segments).join('\n\n');
  }
  function srtTime(ms) {
    var h = Math.floor(ms / 3600000), m = Math.floor((ms % 3600000) / 60000), s = Math.floor((ms % 60000) / 1000), x = ms % 1000;
    return pad(h) + ':' + pad(m) + ':' + pad(s) + ',' + ('00' + x).slice(-3);
  }
  function srt(t) {
    return t.segments.map(function (s, i) {
      return (i + 1) + '\n' + srtTime(s.a) + ' --> ' + srtTime(Math.max(s.b, s.a + 600)) + '\n' + String(s.t).trim() + '\n';
    }).join('\n');
  }
  function fileBase(t) { return (t.title || 'transcripcion').replace(/[\\/:*?"<>|]+/g, ' ').replace(/\s+/g, ' ').trim() || 'transcripcion'; }

  function readerHtml(t) {
    if (S.ts) {
      return t.segments.map(function (s) {
        return '<div class="seg"><time>' + clock(s.a) + '</time><p>' + esc(String(s.t).trim()) + '</p></div>';
      }).join('');
    }
    return paragraphs(t.segments).map(function (p) { return '<p>' + esc(p) + '</p>'; }).join('');
  }
  function metaText(t) {
    return 'Dura ' + clock(t.durationMs) + '. ' + wordsText(t.words || 0) + (t.language ? ' en ' + langName(t.language) : '') + '.';
  }

  function openResult(id) {
    var t = callJson('getTranscript', id);
    if (!t) { toast('No pude abrir esa transcripción.'); return; }
    S.open = t;
    S.ts = false;
    var layer = makeLayer('side',
      '<div class="top"><button class="icon-btn" type="button" data-act="close" aria-label="Volver">' + ic('back', 24) + '</button><span class="grow"></span>' +
      '<button class="icon-btn" type="button" data-act="rmenu" aria-label="Más opciones">' + ic('more', 24) + '</button></div>' +
      '<div class="scroll"><div class="page"><h1 class="res-title" id="resTitle"></h1><p class="res-meta" id="resMeta"></p>' +
      '<div class="controls"><div class="tabs" role="tablist">' +
      '<button class="tab" type="button" role="tab" aria-selected="true" data-act="tab" data-v="text">Texto</button>' +
      '<button class="tab" type="button" role="tab" aria-selected="false" data-act="tab" data-v="time">Con tiempos</button></div>' +
      '<button class="aa" type="button" data-act="fs" aria-label="Cambiar tamaño del texto"><b>Aa</b></button></div>' +
      '<div class="reader" id="reader"></div></div></div>' +
      '<div class="actionbar"><button class="btn-copy" type="button" data-act="copy">' + ic('copy', 22) + '<span>Copiar todo</span></button>' +
      '<button class="btn-sq" type="button" data-act="share" aria-label="Compartir">' + ic('share', 22) + '</button>' +
      '<button class="btn-sq" type="button" data-act="save" aria-label="Guardar como archivo">' + ic('save', 22) + '</button></div>');
    layer.kind = 'page';
    layer.el.setAttribute('data-id', t.id);
    layer.el.querySelector('#resTitle').textContent = t.title;
    layer.el.querySelector('#resMeta').textContent = metaText(t);
    layer.el.querySelector('#reader').innerHTML = readerHtml(t);
    syncToastOffset();
  }
  function resultEl() {
    for (var i = stack.length - 1; i >= 0; i--) if (stack[i].el.querySelector && stack[i].el.querySelector('#reader')) return stack[i].el;
    return null;
  }
  function refreshReader() {
    var el = resultEl();
    if (!el || !S.open) return;
    el.querySelector('#reader').innerHTML = readerHtml(S.open);
    Array.prototype.forEach.call(el.querySelectorAll('.tab'), function (b) {
      b.setAttribute('aria-selected', String((b.getAttribute('data-v') === 'time') === S.ts));
    });
  }

  function doCopy(btn) {
    if (!S.open) return;
    var ok = call('copyText', plainText(S.open, S.ts));
    if (ok === false) { toast('No pude copiar. Mantén pulsado el texto para seleccionarlo.'); return; }
    call('haptic');
    var span = btn.querySelector('span');
    btn.classList.add('done');
    btn.innerHTML = ic('check', 22) + '<span>Copiado</span>';
    clearTimeout(doCopy.t);
    doCopy.t = setTimeout(function () {
      btn.classList.remove('done');
      btn.innerHTML = ic('copy', 22) + '<span>Copiar todo</span>';
    }, 1800);
    void span;
  }

  /* ------------------------------------------------------------------ hojas y ajustes */

  function pickLang() {
    var cur = S.settings.lang;
    var s = sheet('<h3>Idioma de los videos</h3><p class="hint">«Automático» lo detecta en los primeros segundos con voz. Si ves mezclas raras, elige el idioma a mano.</p>' +
      '<div class="opts" role="radiogroup">' + LANGS.map(function (l) {
        return '<div class="opt" role="radio" tabindex="0" aria-checked="' + (cur === l[0]) + '" data-act="set-lang" data-v="' + l[0] + '"><span class="radio"></span><span class="main"><span class="name">' + esc(l[1]) + '</span></span></div>';
      }).join('') + '</div>');
    return s;
  }
  function pickQuality() {
    refreshModels();
    var cur = S.settings.model;
    return sheet('<h3>Calidad de transcripción</h3><p class="hint">Más calidad significa más precisión, pero también más tiempo y batería.</p>' +
      '<div class="opts" role="radiogroup">' + QUALITY.map(function (q) {
        var m = S.models.filter(function (x) { return x.id === q.id; })[0] || {};
        return '<div class="opt" role="radio" tabindex="0" aria-checked="' + (cur === q.id) + '" data-act="set-model" data-v="' + q.id + '">' +
          '<span class="radio"></span><span class="main"><div class="name">' + q.name + '</div><div class="sub">' + q.blurb + '</div>' +
          (m.installed ? '<button class="link" type="button" data-act="del-model" data-v="' + q.id + '">Quitar del teléfono</button>' : '') + '</span>' +
          '<span class="pill' + (m.installed ? ' ok' : '') + '">' + (m.installed ? 'Descargado' : q.mb + ' MB') + '</span>' +
          '</div>';
      }).join('') + '</div>');
  }
  function openSettings() {
    var st = S.settings;
    var q = QUALITY.filter(function (x) { return x.id === st.model; })[0] || QUALITY[1];
    var lang = LANGS.filter(function (l) { return l[0] === st.lang; })[0] || LANGS[0];
    var themes = [['auto', 'Automático'], ['light', 'Claro'], ['dark', 'Oscuro']];
    var layer = makeLayer('side',
      '<div class="top"><button class="icon-btn" type="button" data-act="close" aria-label="Volver">' + ic('back', 24) + '</button><span class="grow"></span></div>' +
      '<div class="scroll"><div class="page"><h1 class="res-title">Ajustes</h1>' +
      '<div class="sec"><h2>Transcripción</h2>' +
      '<button class="setrow" type="button" data-act="quality"><span class="k">Calidad</span><span class="v" id="setQ">' + esc(q.name) + ic('right', 18) + '</span></button>' +
      '<button class="setrow" type="button" data-act="lang"><span class="k">Idioma de los videos</span><span class="v" id="setL">' + esc(lang[1]) + ic('right', 18) + '</span></button></div>' +
      '<div class="sec"><h2>Apariencia</h2><div class="setrow"><span class="k">Tema</span><div class="seg3" role="tablist">' +
      themes.map(function (t) { return '<button class="tab" type="button" role="tab" aria-selected="' + (st.theme === t[0]) + '" data-act="set-theme" data-v="' + t[0] + '">' + t[1] + '</button>'; }).join('') +
      '</div></div></div>' +
      '<div class="sec"><h2>Privacidad</h2><div class="about"><p>Tus videos y tus textos nunca salen del teléfono: la transcripción se hace aquí, con el modelo Whisper.</p>' +
      '<p>La app solo usa internet una vez por modelo, para descargarlo.</p></div></div>' +
      '<div class="sec"><h2>Acerca de</h2><div class="about"><p>Transcriptor ' + esc(call('appVersion') || '') + '. Motor: whisper.cpp (licencia MIT). Modelos: Whisper de OpenAI (licencia MIT). Tipografías: Bricolage Grotesque y Literata (licencia OFL).</p></div></div>' +
      '</div></div>');
    layer.kind = 'page';
    layer.refresh = function () {
      var q2 = QUALITY.filter(function (x) { return x.id === S.settings.model; })[0] || QUALITY[1];
      var l2 = LANGS.filter(function (l) { return l[0] === S.settings.lang; })[0] || LANGS[0];
      layer.el.querySelector('#setQ').innerHTML = esc(q2.name) + ic('right', 18);
      layer.el.querySelector('#setL').innerHTML = esc(l2[1]) + ic('right', 18);
    };
    return layer;
  }
  function settingsLayer() {
    for (var i = 0; i < stack.length; i++) if (stack[i].refresh) return stack[i];
    return null;
  }

  function itemMenu(id) {
    var t = S.list.filter(function (x) { return x.id === id; })[0] || (S.open && S.open.id === id ? S.open : null);
    if (!t) return;
    sheet('<h3>' + esc(t.title) + '</h3><div class="opts">' +
      '<button class="opt" type="button" data-act="rename" data-id="' + esc(id) + '"><span class="main"><span class="name">Cambiar nombre</span></span>' + ic('edit', 20) + '</button>' +
      '<button class="opt" type="button" data-act="ask-delete" data-id="' + esc(id) + '"><span class="main"><span class="name" style="color:var(--danger)">Eliminar</span></span>' + ic('trash', 20) + '</button></div>');
  }
  function renameSheet(id) {
    var t = S.list.filter(function (x) { return x.id === id; })[0] || (S.open && S.open.id === id ? S.open : null);
    if (!t) return;
    var s = sheet('<h3>Cambiar nombre</h3><input class="field" id="renameInput" type="text" maxlength="120" value="' + esc(t.title) + '" autocomplete="off">' +
      '<div class="sheet-actions"><button class="btn" type="button" data-act="sheet-close">Cancelar</button><button class="btn primary" type="button" data-act="do-rename" data-id="' + esc(id) + '">Guardar</button></div>');
    var input = s.el.querySelector('#renameInput');
    setTimeout(function () { input.focus(); input.select(); }, 320);
  }
  function askDelete(id) {
    sheet('<h3>¿Eliminar esta transcripción?</h3><p class="hint">Se borra solo de la app. El video original no se toca.</p>' +
      '<div class="sheet-actions"><button class="btn" type="button" data-act="sheet-close">Cancelar</button><button class="btn danger" type="button" data-act="do-delete" data-id="' + esc(id) + '">Eliminar</button></div>');
  }
  function saveSheet() {
    if (!S.open) return;
    sheet('<h3>Guardar como archivo</h3><div class="opts">' +
      '<button class="opt" type="button" data-act="save-txt"><span class="main"><span class="name">Texto (.txt)</span><span class="sub">Lo que ves en pantalla, listo para editar.</span></span>' + ic('save', 20) + '</button>' +
      '<button class="opt" type="button" data-act="save-srt"><span class="main"><span class="name">Subtítulos (.srt)</span><span class="sub">Con tiempos, para usarlos en un reproductor o editor de video.</span></span>' + ic('save', 20) + '</button></div>');
  }

  /* ------------------------------------------------------------------ acciones */

  var ACT = {
    pick: function () {
      refreshModels();
      var q = QUALITY.filter(function (x) { return x.id === S.settings.model; })[0] || QUALITY[1];
      var m = S.models.filter(function (x) { return x.id === q.id; })[0];
      if (m && !m.installed) {
        sheet('<h3>Primero, el modelo de voz</h3><p class="hint">Para transcribir sin internet descargo el modelo «' + esc(q.name) + '» (' + q.mb + ' MB). Se hace una sola vez; después funciona sin conexión.</p>' +
          '<div class="sheet-actions"><button class="btn" type="button" data-act="sheet-close">Ahora no</button><button class="btn primary" type="button" data-act="go-pick">Descargar y elegir</button></div>');
        return;
      }
      call('pickFiles');
    },
    'go-pick': function () { closeTop(); call('pickFiles'); },
    'sheet-close': function () { closeTop(); },
    settings: function () { openSettings(); },
    lang: function () { pickLang(); },
    quality: function () { pickQuality(); },
    'set-lang': function (el) {
      S.settings.lang = el.getAttribute('data-v'); saveSettings();
      var l = settingsLayer(); if (l) l.refresh();
      renderHome(); setTimeout(closeTop, 150);
    },
    'set-model': function (el) {
      S.settings.model = el.getAttribute('data-v'); saveSettings();
      var l = settingsLayer(); if (l) l.refresh();
      renderHome(); setTimeout(closeTop, 150);
    },
    'del-model': function (el) {
      var id = el.getAttribute('data-v');
      var ok = call('deleteModel', id);
      if (ok === false) { toast('No se puede quitar mientras se está transcribiendo.'); return; }
      closeTop(); toast('Modelo eliminado. Se volverá a descargar si lo necesitas.');
    },
    'set-theme': function (el) {
      S.settings.theme = el.getAttribute('data-v'); saveSettings(); applyTheme();
      Array.prototype.forEach.call(el.parentNode.children, function (b) { b.setAttribute('aria-selected', String(b === el)); });
    },
    open: function (el) { openResult(el.getAttribute('data-id')); },
    menu: function (el) { itemMenu(el.getAttribute('data-id')); },
    rmenu: function () { if (S.open) itemMenu(S.open.id); },
    close: function () { closeTop(); },
    tab: function (el) { S.ts = el.getAttribute('data-v') === 'time'; refreshReader(); },
    fs: function () {
      S.settings.fs = ((S.settings.fs == null ? 1 : S.settings.fs) + 1) % 3; saveSettings();
      document.documentElement.setAttribute('data-fs', String(S.settings.fs));
    },
    copy: function (el) { doCopy(el); },
    share: function () {
      if (!S.open) return;
      call('shareText', S.open.title, plainText(S.open, S.ts));
    },
    save: function () { saveSheet(); },
    'save-txt': function () { closeTop(); call('saveFile', fileBase(S.open) + '.txt', 'text/plain', plainText(S.open, S.ts)); },
    'save-srt': function () { closeTop(); call('saveFile', fileBase(S.open) + '.srt', 'application/x-subrip', srt(S.open)); },
    rename: function (el) { var id = el.getAttribute('data-id'); closeTop(); renameSheet(id); },
    'do-rename': function (el) {
      var id = el.getAttribute('data-id'), input = document.getElementById('renameInput');
      var title = (input.value || '').trim();
      if (!title) { input.focus(); return; }
      call('renameTranscript', id, title);
      closeTop();
      if (S.open && S.open.id === id) {
        S.open.title = title;
        var r = resultEl(); if (r) r.querySelector('#resTitle').textContent = title;
      }
      refreshList();
    },
    'ask-delete': function (el) { var id = el.getAttribute('data-id'); closeTop(); askDelete(id); },
    'do-delete': function (el) {
      var id = el.getAttribute('data-id');
      call('deleteTranscript', id);
      closeTop();
      if (S.open && S.open.id === id) { S.open = null; closeTop(); }
      refreshList();
      toast('Transcripción eliminada.');
    },
    search: function () {
      S.searchOpen = !S.searchOpen;
      if (!S.searchOpen) S.q = '';
      renderHome();
      if (S.searchOpen) { var i = document.getElementById('q'); if (i) i.focus(); }
    },
    progress: function () { openProgress(); },
    cancel: function () { call('cancel'); }
  };

  document.addEventListener('click', function (ev) {
    var el = ev.target.closest ? ev.target.closest('[data-act]') : null;
    if (!el) return;
    var fn = ACT[el.getAttribute('data-act')];
    if (fn) { ev.preventDefault(); fn(el, ev); }
  });
  document.addEventListener('keydown', function (ev) {
    if ((ev.key === 'Enter' || ev.key === ' ') && ev.target.getAttribute && ev.target.getAttribute('role') === 'radio') {
      ev.preventDefault(); ev.target.click();
    }
  });
  document.addEventListener('input', function (ev) {
    if (ev.target && ev.target.id === 'q') {
      S.q = ev.target.value;
      document.getElementById('list').innerHTML = listHtml();
    }
  });

  /* ------------------------------------------------------------------ estado del motor */

  function finishRun(s, watched) {
    var n = (s.doneIds || []).length, errs = s.errors || [];
    refreshList();
    if (errs.length) toast(errs[0] + (errs.length > 1 ? ' (y ' + (errs.length - 1) + ' más)' : ''));
    if (s.cancelled) {
      toast(n ? 'Cancelado. Se guardó lo que ya estaba listo.' : 'Transcripción cancelada.');
    } else if (n === 1 && watched) {
      openResult(s.doneIds[0]);
    } else if (n >= 1) {
      toast(n === 1 ? 'Transcripción lista.' : n + ' transcripciones listas.', { label: 'Abrir', fn: function () { openResult(s.doneIds[n - 1]); } });
    }
  }

  function onState(s) {
    s.doneIds = s.doneIds || []; s.errors = s.errors || []; s.tail = s.tail || [];
    var prev = S.engine || { running: false, doneIds: [] };
    S.engine = s;
    if (s.running && !prev.running) { openProgress(); renderHome(); }
    if (s.running) { updateProgress(); updateMini(); }
    if (!s.running && prev.running) {
      var watched = !!S.overlay;
      if (S.overlay) S.overlay.close();
      finishRun(s, watched);
    } else if (s.doneIds.length !== (prev.doneIds || []).length) {
      refreshList();
    }
  }

  window.__native = {
    emit: function (type, payload) {
      var data = payload;
      try { data = JSON.parse(payload); } catch (e) { /* texto plano */ }
      if (type === 'state') onState(data);
      else if (type === 'toast') toast(String(data));
      else if (type === 'open') openResult(String(data));
      else if (type === 'theme') applyTheme();
    }
  };
  window.__onBack = closeTop;

  /* ------------------------------------------------------------------ arranque */

  (function init() {
    var saved = callJson('getSettings') || {};
    for (var k in saved) if (Object.prototype.hasOwnProperty.call(saved, k)) S.settings[k] = saved[k];
    applyTheme();
    refreshModels();
    S.list = callJson('listTranscripts') || [];
    renderHome();
    var st = callJson('getState');
    if (st) onState(st);
  })();
})();
