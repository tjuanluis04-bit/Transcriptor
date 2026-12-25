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
  // Los métodos del puente Java deben invocarse con exactamente los argumentos que declaran.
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
  function longDur(ms) {
    var m = Math.round(ms / 60000);
    if (m < 1) return Math.max(0, Math.round(ms / 1000)) + ' s';
    if (m < 60) return m + ' min';
    return Math.floor(m / 60) + ' h' + (m % 60 ? ' ' + (m % 60) + ' min' : '');
  }
  function etaText(ms) {
    if (ms < 45000) return 'Falta menos de 1 min';
    var m = Math.round(ms / 60000);
    if (m <= 1) return 'Falta aprox. 1 min';
    if (m >= 90) return 'Faltan unas ' + longDur(ms);
    return 'Faltan unos ' + m + ' min';
  }
  function sizeText(b) {
    return b >= 1e9 ? (b / 1e9).toFixed(1).replace('.', ',') + ' GB' : Math.round(b / 1e6) + ' MB';
  }
  function plural(n, one, many) { return n === 1 ? '1 ' + one : n.toLocaleString('es') + ' ' + many; }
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
  function natural(a, b) { return String(a).localeCompare(String(b), 'es', { numeric: true, sensitivity: 'base' }); }
  function byId(list, id) { for (var i = 0; i < list.length; i++) if (list[i].id === id) return list[i]; return null; }

  var LANG_NAMES = { es: 'español', en: 'inglés', pt: 'portugués', fr: 'francés', de: 'alemán', it: 'italiano', ca: 'catalán', nl: 'neerlandés', pl: 'polaco', tr: 'turco', ru: 'ruso', uk: 'ucraniano', ar: 'árabe', hi: 'hindi', ja: 'japonés', ko: 'coreano', zh: 'chino' };
  var LANGS = [['auto', 'Automático'], ['es', 'Español'], ['en', 'English'], ['pt', 'Português'], ['fr', 'Français'], ['de', 'Deutsch'], ['it', 'Italiano'], ['ca', 'Català'], ['nl', 'Nederlands'], ['pl', 'Polski'], ['tr', 'Türkçe'], ['ru', 'Русский'], ['uk', 'Українська'], ['ar', 'العربية'], ['hi', 'हिन्दी'], ['ja', '日本語'], ['ko', '한국어'], ['zh', '中文']];
  var MODELS = [
    { id: 'tiny', name: 'Rápida', heavy: false, blurb: 'Borradores veloces; se equivoca más.' },
    { id: 'base', name: 'Equilibrada', heavy: false, blurb: 'Buen punto de partida y ligera.' },
    { id: 'small', name: 'Precisa', heavy: false, blurb: 'Claramente mejor con acentos y nombres.' },
    { id: 'medium', name: 'Muy precisa', heavy: true, blurb: 'Muy buena con ruido y varias voces.' },
    { id: 'turbo', name: 'Turbo', heavy: true, tag: 'Recomendada', blurb: 'Casi la máxima precisión y bastante más rápida que Máxima.' },
    { id: 'turbo-full', name: 'Turbo sin comprimir', heavy: true, blurb: 'Turbo con toda su resolución.' },
    { id: 'large', name: 'Máxima', heavy: true, blurb: 'El modelo más preciso (large-v3). Lento.' },
    { id: 'large-full', name: 'Máxima sin comprimir', heavy: true, blurb: 'La mayor precisión posible. Muy lento.' }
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
  function bars(seed, n) { return barHeights(seed, n || 7, 25).map(function (h) { return '<i style="--h:' + h + '"></i>'; }).join(''); }

  /* Iconos de trazo (24×24) */
  var ICONS = {
    upload: '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="17 8 12 3 7 8"/><line x1="12" y1="3" x2="12" y2="15"/>',
    folder: '<path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z"/>',
    sliders: '<line x1="4" y1="21" x2="4" y2="14"/><line x1="4" y1="10" x2="4" y2="3"/><line x1="12" y1="21" x2="12" y2="12"/><line x1="12" y1="8" x2="12" y2="3"/><line x1="20" y1="21" x2="20" y2="16"/><line x1="20" y1="12" x2="20" y2="3"/><line x1="1" y1="14" x2="7" y2="14"/><line x1="9" y1="8" x2="15" y2="8"/><line x1="17" y1="16" x2="23" y2="16"/>',
    back: '<line x1="19" y1="12" x2="5" y2="12"/><polyline points="12 19 5 12 12 5"/>',
    down: '<polyline points="6 9 12 15 18 9"/>',
    left: '<polyline points="15 18 9 12 15 6"/>',
    right: '<polyline points="9 18 15 12 9 6"/>',
    play: '<polygon points="7 4 20 12 7 20 7 4" fill="currentColor"/>',
    more: '<circle cx="12" cy="5" r="1.4"/><circle cx="12" cy="12" r="1.4"/><circle cx="12" cy="19" r="1.4"/>',
    search: '<circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>',
    copy: '<rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>',
    check: '<polyline points="20 6 9 17 4 12"/>',
    share: '<circle cx="18" cy="5" r="3"/><circle cx="6" cy="12" r="3"/><circle cx="18" cy="19" r="3"/><line x1="8.59" y1="13.51" x2="15.42" y2="17.49"/><line x1="15.41" y1="6.51" x2="8.59" y2="10.49"/>',
    save: '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="7 10 12 15 17 10"/><line x1="12" y1="15" x2="12" y2="3"/>',
    edit: '<path d="M12 20h9"/><path d="M16.5 3.5a2.121 2.121 0 0 1 3 3L7 19l-4 1 1-4L16.5 3.5z"/>',
    trash: '<polyline points="3 6 5 6 21 6"/><path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6"/><path d="M10 11v6M14 11v6"/><path d="M9 6V4a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2"/>',
    x: '<line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>',
    clock: '<circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 16 14"/>',
    alert: '<circle cx="12" cy="12" r="10"/><line x1="12" y1="8" x2="12" y2="12"/><line x1="12" y1="16" x2="12.01" y2="16"/>'
  };
  function ic(name, size) {
    var s = size || 22;
    return '<svg class="ic" width="' + s + '" height="' + s + '" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + ICONS[name] + '</svg>';
  }
  var LOGO = '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="2" y="9" width="3.2" height="6" rx="1.6"/><rect x="7.2" y="5" width="3.2" height="14" rx="1.6"/><rect x="12.4" y="2" width="3.2" height="20" rx="1.6"/><rect x="17.6" y="7" width="3.2" height="10" rx="1.6"/></svg>';

  /* ------------------------------------------------------------------ estado */

  var S = {
    settings: { model: 'base', lang: 'auto', theme: 'auto', fs: 1, beam: false },
    models: [], device: {}, list: [], queue: { paused: false, items: [] },
    engine: { running: false, doneIds: [], errors: [], tail: [] },
    q: '', searchOpen: false, open: null, seq: [], ts: false, overlay: null,
    expectRun: false, pending: null,
    folder: null, folderOpts: { recursive: true, includeDone: false, saveTxt: false }, scanLayer: null
  };
  var stack = [];

  function saveSettings() { call('setSettings', JSON.stringify(S.settings)); }
  function refreshModels() { S.models = callJson('getModels') || []; }
  function refreshDevice() { S.device = callJson('deviceInfo') || {}; }
  function refreshQueue() { S.queue = callJson('getQueue') || { paused: false, items: [] }; }
  function refreshList() { S.list = callJson('listTranscripts') || []; renderHome(); }

  function modelInfo(id) { return byId(S.models, id); }
  function modelName(id) {
    var m = byId(MODELS, id);
    if (m) return m.name;
    return String(id).replace(/^file:/, '').replace(/\.bin$/, '');
  }
  function ramWarning(m) {
    if (!m || !m.ram || !S.device.ramBytes || S.device.ramBytes >= (m.ram - 1) * 1e9) return '';
    return '<div class="warn">' + ic('alert', 15) + '<span>Pide unos ' + m.ram + ' GB de RAM y tu teléfono tiene ' + Math.round(S.device.ramBytes / 1e9) + ': podría cerrarse.</span></div>';
  }
  function countStatus(status) { return S.queue.items.filter(function (x) { return x.status === status; }).length; }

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
    setTimeout(dismiss, action ? 5500 : 3400);
  }

  /* ------------------------------------------------------------------ capas y hojas */

  function register(el, kind) {
    var layer = { el: el, kind: kind, closed: false, onClose: null, refresh: null };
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
  function makeLayer(kind, html, rise) {
    var el = document.createElement('section');
    el.className = 'layer' + (rise ? ' rise' : '');
    el.innerHTML = html;
    return register(el, kind);
  }
  function sheet(html, kind) {
    var wrap = document.createElement('div');
    wrap.className = 'sheet-wrap';
    wrap.innerHTML = '<div class="scrim"></div><div class="sheet" role="dialog" aria-modal="true"><div class="grab"></div><div class="sheet-body">' + html + '</div></div>';
    var layer = register(wrap, kind || 'sheet');
    layer.body = wrap.querySelector('.sheet-body');
    wrap.querySelector('.scrim').addEventListener('click', layer.close);
    return layer;
  }
  function closeTop() {
    var l = stack[stack.length - 1];
    if (!l) return false;
    l.close();
    return true;
  }
  function closeSheets() {
    for (var i = stack.length - 1; i >= 0; i--) if (stack[i].el.className.indexOf('sheet-wrap') >= 0) stack[i].close();
  }
  function layerOf(kind) {
    for (var i = stack.length - 1; i >= 0; i--) if (stack[i].kind === kind) return stack[i];
    return null;
  }
  function refreshLayers() { stack.slice().forEach(function (l) { if (l.refresh) l.refresh(); }); }
  function syncToastOffset() {
    var bar = stack.some(function (l) { return l.el.querySelector('.actionbar, .pg-foot'); });
    document.documentElement.style.setProperty('--toast-bottom', bar ? '96px' : '20px');
    // Con una hoja abierta los avisos van arriba para no tapar sus botones.
    toasts.classList.toggle('up', stack.some(function (l) { return l.el.className.indexOf('sheet-wrap') >= 0; }));
  }
  function topBar(backIcon, label, right) {
    return '<div class="top"><button class="icon-btn" type="button" data-act="close" aria-label="' + label + '">' + ic(backIcon, 24) + '</button><span class="grow"></span>' + (right || '') + '</div>';
  }
  function actions(a, b) { return '<div class="sheet-actions">' + a + (b || '') + '</div>'; }
  function btn(label, act, cls, extra) { return '<button class="btn ' + (cls || '') + '" type="button" data-act="' + act + '"' + (extra || '') + '>' + label + '</button>'; }

  /* ------------------------------------------------------------------ miniaturas */

  function thumbHtml(t, badge) {
    var inner = t.thumb ? '<img src="thumbs/' + esc(t.id) + '.jpg" alt="" loading="lazy" data-seed="' + esc(t.id) + '">' : bars(t.id);
    return '<span class="thumb">' + inner + '<time>' + (badge != null ? badge : clock(t.durationMs)) + '</time></span>';
  }

  /* ------------------------------------------------------------------ inicio */

  function groups(list) {
    var seen = {}, out = [];
    list.forEach(function (t) {
      if (!t.folderId) { out.push({ one: t }); return; }
      if (!seen[t.folderId]) { seen[t.folderId] = { id: t.folderId, name: t.folderName, items: [] }; out.push(seen[t.folderId]); }
      seen[t.folderId].items.push(t);
    });
    out.forEach(function (g) { if (g.items) g.items.sort(function (a, b) { return natural(a.fileName, b.fileName); }); });
    return out;
  }
  function rowHtml(t) {
    return '<div class="item"><button class="item-main" type="button" data-act="open" data-id="' + esc(t.id) + '">' + thumbHtml(t) +
      '<span><span class="t-title">' + esc(t.title) + '</span><span class="t-date">' + esc(dateLabel(t.createdAt)) + '</span><span class="t-snip">' + esc(t.preview) + '</span></span></button>' +
      '<button class="kebab" type="button" data-act="menu" data-id="' + esc(t.id) + '" aria-label="Más opciones de ' + esc(t.title) + '">' + ic('more') + '</button></div>';
  }
  function folderRowHtml(g) {
    var total = g.items.reduce(function (a, t) { return a + t.durationMs; }, 0);
    var cover = g.items.filter(function (t) { return t.thumb; })[0] || g.items[0];
    return '<div class="item"><button class="item-main" type="button" data-act="open-folder" data-v="' + esc(g.id) + '">' + thumbHtml(cover, ic('folder', 11) + ' ' + g.items.length) +
      '<span><span class="t-title">' + esc(g.name) + '</span><span class="t-date">' + plural(g.items.length, 'video transcrito', 'videos transcritos') + ', ' + longDur(total) + '</span>' +
      '<span class="t-snip">' + esc(g.items.slice(0, 3).map(function (t) { return t.title; }).join(', ')) + '</span></span></button>' +
      '<button class="kebab" type="button" data-act="folder-menu" data-v="' + esc(g.id) + '" aria-label="Más opciones de la carpeta">' + ic('more') + '</button></div>';
  }
  function emptyHtml() {
    return '<div class="empty"><svg viewBox="0 0 112 84" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' +
      '<rect x="4" y="4" width="64" height="44" rx="8"/><path d="M30 18l16 8-16 8z" fill="currentColor"/><path d="M80 14h28M80 26h20M80 38h26M4 64h104M4 76h70"/></svg>' +
      '<h3>Aquí aparecerán tus transcripciones</h3>' +
      '<p>Elige videos sueltos o una carpeta entera. También puedes compartir un video hacia Transcriptor desde otra app.</p></div>';
  }
  function matches(t, q) { return (t.title + ' ' + t.preview + ' ' + t.folderName).toLowerCase().indexOf(q) >= 0; }
  function visibleList() {
    var q = S.q.trim().toLowerCase();
    return q ? S.list.filter(function (t) { return matches(t, q); }) : S.list;
  }
  function listHtml() {
    if (!S.list.length) return emptyHtml();
    var items = visibleList();
    if (!items.length) return '<div class="empty"><h3>Sin resultados</h3><p>Ninguna transcripción coincide con «' + esc(S.q) + '».</p></div>';
    if (S.q.trim()) return items.map(rowHtml).join('');
    return groups(items).map(function (g) { return g.one ? rowHtml(g.one) : folderRowHtml(g); }).join('');
  }

  function queueCardHtml() {
    var e = S.engine;
    var pending = S.queue.items.filter(function (x) { return x.status === 'pending' || x.status === 'running'; }).length;
    var failed = countStatus('error');
    if (e.running) {
      return '<div class="mini"><button class="mini-head" type="button" data-act="progress" aria-label="Ver progreso">' +
        '<div class="mini-top"><span id="qcTitle"></span><b id="qcPct"></b></div>' +
        '<div class="mini-track" id="qcTrack"><i id="qcBar"></i></div><span class="mini-name" id="qcName"></span></button>' +
        '<div class="mini-actions">' + (e.itemId ? '<button class="mini-btn" type="button" data-act="pause">Pausar</button>' : '') +
        (S.queue.items.length > 1 ? '<button class="mini-btn" type="button" data-act="queue">Ver cola</button>' : '') +
        '<button class="mini-btn" type="button" data-act="progress">Ver avance</button></div></div>';
    }
    if (pending) {
      return '<div class="mini"><div class="mini-top"><span>' + (S.queue.paused ? 'En pausa' : 'Cola pendiente') + '</span><b>' + plural(pending, 'video', 'videos') + '</b></div>' +
        '<div class="mini-actions"><button class="mini-btn primary" type="button" data-act="resume">Reanudar</button><button class="mini-btn" type="button" data-act="queue">Ver cola</button><button class="mini-btn" type="button" data-act="cancel">Cancelar</button></div></div>';
    }
    if (failed) {
      return '<div class="mini"><div class="mini-top"><span>' + plural(failed, 'video sin transcribir', 'videos sin transcribir') + '</span></div>' +
        '<div class="mini-actions"><button class="mini-btn primary" type="button" data-act="retry">Reintentar</button><button class="mini-btn" type="button" data-act="queue">Ver motivos</button><button class="mini-btn" type="button" data-act="clear-queue">Ocultar</button></div></div>';
    }
    return '';
  }

  function renderHome() {
    var st = S.settings;
    var lang = LANGS.filter(function (l) { return l[0] === st.lang; })[0] || LANGS[0];
    var showSearch = S.list.length >= 6;
    home.innerHTML =
      '<header class="appbar"><div class="brand"><span class="logo">' + LOGO + '</span><span>Transcriptor</span></div>' +
      '<button class="icon-btn" type="button" data-act="settings" aria-label="Ajustes">' + ic('sliders', 24) + '</button></header>' +
      '<section class="intro"><h1>Pasa tus videos a&nbsp;texto.</h1>' +
      '<p>Se transcribe en tu teléfono. Sin internet, sin cuentas, sin subir nada.</p>' +
      '<button class="cta" type="button" data-act="pick">' + ic('upload', 26) + '<span>Elegir video o audio</span></button>' +
      '<button class="cta2" type="button" data-act="pick-folder">' + ic('folder', 22) + '<span>Transcribir una carpeta</span></button>' +
      '<div class="chips">' +
      '<button class="chip" type="button" data-act="lang"><span class="chip-k">Idioma</span><span class="chip-v">' + esc(lang[1]) + '</span>' + ic('down', 16) + '</button>' +
      '<button class="chip" type="button" data-act="models"><span class="chip-k">Modelo</span><span class="chip-v">' + esc(modelName(st.model)) + '</span>' + ic('down', 16) + '</button>' +
      '</div></section>' +
      queueCardHtml() +
      '<section class="recents"><div class="rowtop"><h2>Recientes</h2>' +
      (showSearch ? '<button class="icon-btn" type="button" data-act="search" aria-label="Buscar">' + ic('search', 22) + '</button>' : '') + '</div>' +
      (showSearch && S.searchOpen ? '<label class="search">' + ic('search', 20) + '<input id="q" type="search" placeholder="Buscar en tus transcripciones" value="' + esc(S.q) + '" autocomplete="off"></label>' : '') +
      '<div id="list">' + listHtml() + '</div></section>';
    updateQueueCard();
  }

  function stageTitle(e) {
    if (e.stage === 'download') return 'Descargando el modelo';
    if (e.stage === 'copy') return e.name || 'Copiando el modelo';
    if (e.stage === 'transcribing') return e.count > 1 ? 'Video ' + e.index + ' de ' + e.count : 'Transcribiendo';
    return e.count > 1 ? 'Preparando video ' + e.index + ' de ' + e.count : 'Preparando';
  }
  function updateQueueCard() {
    var e = S.engine, bar = document.getElementById('qcBar');
    if (!bar) return;
    var det = e.progress >= 0;
    document.getElementById('qcTrack').classList.toggle('indet', !det);
    bar.style.width = det ? Math.round(e.progress * 100) + '%' : '';
    document.getElementById('qcPct').textContent = det ? Math.floor(e.progress * 100) + '%' : '';
    document.getElementById('qcTitle').textContent = stageTitle(e);
    var eta = e.totalEtaMs > 0 ? e.totalEtaMs : e.etaMs;
    document.getElementById('qcName').textContent = e.stage === 'copy' ? '' : (e.name || '') + (eta > 0 ? ' · ' + etaText(eta).toLowerCase() : '');
  }

  /* ------------------------------------------------------------------ progreso ("monitor") */

  function openProgress() {
    if (S.overlay) return;
    var layer = makeLayer('progress',
      topBar('down', 'Minimizar', '<span class="pg-count" id="pgCount"></span>') +
      '<div class="pg"><div class="pg-file"><span class="pg-thumb" id="pgThumb"></span><div class="pg-info"><div class="pg-name" id="pgName"></div><div class="pg-folder" id="pgFolder"></div></div></div>' +
      '<div class="monitor"><div class="big" id="pgBig"></div>' +
      '<div class="wave" id="pgWave" role="progressbar" aria-valuemin="0" aria-valuemax="100"></div>' +
      '<div class="mon-stage" id="pgStage"></div>' +
      '<div class="mon-times"><span id="pgElapsed"></span><span id="pgRemain"></span></div><div class="mon-total" id="pgTotal"></div></div>' +
      '<div class="caps" id="pgCaps"></div>' +
      '<div class="pg-foot"><button class="btn-text ink" type="button" id="pgPause" data-act="pause">Pausar</button>' +
      '<button class="btn-text ink" type="button" id="pgQueue" data-act="queue">Ver cola</button>' +
      '<button class="btn-text" type="button" data-act="cancel">Cancelar</button></div></div>', true);
    S.overlay = layer;
    layer.onClose = function () { S.overlay = null; renderHome(); };
    updateProgress();
  }

  function updateProgress() {
    var L = S.overlay;
    if (!L) return;
    var e = S.engine;
    var $ = function (id) { return L.el.querySelector('#' + id); };
    $('pgCount').textContent = e.count > 1 ? 'Video ' + e.index + ' de ' + e.count : '';
    $('pgName').textContent = e.name || '';
    $('pgFolder').textContent = e.folderName ? 'Carpeta ' + e.folderName : '';
    var key = e.itemId + '|' + e.name;
    if (L.seed !== key) {
      L.seed = key;
      $('pgWave').innerHTML = barHeights(e.name || 'x', 40, 16).map(function (h, i) { return '<i style="--h:' + h + ';--i:' + i + '"></i>'; }).join('');
      L.capKey = null;
    }
    var thumbKey = e.thumb || '';
    if (L.thumbKey !== thumbKey) {
      L.thumbKey = thumbKey;
      $('pgThumb').innerHTML = thumbKey ? '<img src="thumbs/' + esc(thumbKey) + '.jpg" alt="">' : '';
      $('pgThumb').hidden = !thumbKey;
    }

    var det = e.progress >= 0;
    var pct = det ? Math.floor(e.progress * 100) : 0;
    var big = $('pgBig'), wave = $('pgWave');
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
      big.textContent = e.stage === 'transcribing' ? 'Transcribiendo' : (e.stage === 'copy' ? 'Copiando' : 'Preparando');
      wave.removeAttribute('aria-valuenow');
    }

    var stage = $('pgStage'), el = $('pgElapsed'), re = $('pgRemain'), total = $('pgTotal');
    el.textContent = ''; re.textContent = ''; total.textContent = '';
    if (e.stage === 'download' || e.stage === 'copy') {
      var what = e.stage === 'download' ? 'Descargando el modelo' : (e.name || 'Copiando');
      stage.textContent = what + (e.dlTotal ? ': ' + sizeText(e.dlDone) + ' de ' + sizeText(e.dlTotal) : '') + '.' + (e.note ? ' ' + e.note : (e.stage === 'download' ? ' Solo se hace una vez.' : ''));
    } else if (e.stage === 'transcribing') {
      stage.textContent = e.speed > 0 ? 'Transcribiendo a ' + e.speed.toFixed(e.speed < 1 ? 2 : 1).replace('.', ',') + '× la velocidad del video' : 'Transcribiendo…';
      el.textContent = e.elapsedMs > 0 ? clock(e.elapsedMs) + ' transcurrido' : '';
      re.textContent = e.etaMs >= 0 ? etaText(e.etaMs) : '';
      total.textContent = e.totalEtaMs > 0 ? 'Toda la cola: ' + etaText(e.totalEtaMs).toLowerCase() : '';
    } else {
      stage.textContent = 'Cargando el modelo de voz. Los modelos grandes tardan un poco.';
    }

    var caps = $('pgCaps'), tail = e.tail || [], ck = tail.join('\u0001') + e.stage;
    if (ck !== L.capKey) {
      L.capKey = ck;
      caps.innerHTML = tail.length
        ? tail.map(function (t, i) { return '<div class="cap' + (i === tail.length - 1 ? ' new' : '') + '"><span>' + esc(t) + '</span></div>'; }).join('')
        : (e.stage === 'transcribing' ? '<p class="caps-note">El texto irá apareciendo aquí a medida que se transcribe.</p>' : '');
    }
    $('pgPause').hidden = !e.itemId;
    $('pgQueue').hidden = S.queue.items.length < 2;
  }

  /* ------------------------------------------------------------------ cola */

  function queueHtml() {
    var items = S.queue.items;
    if (!items.length) return '<h3>Cola vacía</h3><p class="hint">No hay videos pendientes.</p>';
    var done = countStatus('done'), failed = countStatus('error');
    var left = items.length - done - failed;
    var labels = { done: 'Listo', error: 'No se pudo', running: 'Transcribiendo', pending: 'En espera' };
    var rows = items.map(function (x) {
      var action = x.status === 'done'
        ? '<button class="q-act" type="button" data-act="open" data-id="' + esc(x.transcriptId) + '">Abrir</button>'
        : '<button class="q-act" type="button" data-act="skip" data-id="' + esc(x.id) + '">' + (x.status === 'running' ? 'Saltar' : 'Quitar') + '</button>';
      var sub = x.status === 'error' ? esc(x.error) : labels[x.status] + (x.durationMs ? ', ' + clock(x.durationMs) : '');
      return '<div class="q-row ' + x.status + '"><span class="q-dot">' + (x.status === 'done' ? ic('check', 14) : x.status === 'error' ? ic('x', 14) : '') + '</span>' +
        '<span class="q-main"><span class="q-name">' + esc(x.name) + '</span><span class="q-sub">' + sub + '</span></span>' + action + '</div>';
    }).join('');
    return '<h3>Cola</h3><p class="hint">' + done + ' de ' + items.length + ' listos' + (failed ? ', ' + failed + ' con errores' : '') + (left ? ', ' + left + ' por hacer' : '') + '.</p>' +
      '<div class="q-list">' + rows + '</div>' +
      actions(failed ? btn('Reintentar errores', 'retry') : '', done + failed ? btn('Limpiar terminados', 'clear-queue') : '');
  }
  function openQueueSheet() {
    refreshQueue();
    if (layerOf('queue')) { layerOf('queue').refresh(); return; }
    var l = sheet(queueHtml(), 'queue');
    l.refresh = function () { l.body.innerHTML = queueHtml(); };
  }

  /* ------------------------------------------------------------------ texto */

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
  function fileBase(name) { return (name || 'transcripcion').replace(/[\\/:*?"<>|]+/g, ' ').replace(/\s+/g, ' ').trim() || 'transcripcion'; }

  /* ------------------------------------------------------------------ resultado (con imagen y anterior/siguiente) */

  function sequenceFor(t) {
    var same = S.list.filter(function (x) { return (x.folderId || '') === (t.folderId || ''); });
    if (t.folderId) same.sort(function (a, b) { return natural(a.fileName, b.fileName); });
    return same.map(function (x) { return x.id; });
  }
  function openResult(id, seq) {
    var t = callJson('getTranscript', id);
    if (!t) { toast('No pude abrir esa transcripción.'); return; }
    if (!byId(S.list, id)) S.list = callJson('listTranscripts') || S.list;
    S.seq = seq && seq.indexOf(id) >= 0 ? seq : sequenceFor(t);
    var layer = layerOf('result');
    if (!layer) {
      S.ts = false;
      layer = makeLayer('result',
        topBar('back', 'Volver', '<button class="icon-btn" type="button" data-act="rmenu" aria-label="Más opciones">' + ic('more', 24) + '</button>') +
        '<div class="scroll"><div class="page"><div class="hero" id="hero"></div>' +
        '<h1 class="res-title" id="resTitle"></h1><p class="res-meta" id="resMeta"></p>' +
        '<div class="controls"><div class="tabs" role="tablist">' +
        '<button class="tab" type="button" role="tab" data-act="tab" data-v="text">Texto</button>' +
        '<button class="tab" type="button" role="tab" data-act="tab" data-v="time">Con tiempos</button></div>' +
        '<button class="aa" type="button" data-act="fs" aria-label="Cambiar tamaño del texto"><b>Aa</b></button></div>' +
        '<div class="reader" id="reader"></div><div id="nextUp"></div></div></div>' +
        '<div class="actionbar"><button class="btn-copy" type="button" data-act="copy">' + ic('copy', 22) + '<span>Copiar todo</span></button>' +
        '<button class="btn-sq" type="button" data-act="share" aria-label="Compartir">' + ic('share', 22) + '</button>' +
        '<button class="btn-sq" type="button" data-act="save" aria-label="Guardar como archivo">' + ic('save', 22) + '</button></div>');
      attachSwipe(layer.el.querySelector('.scroll'));
    }
    showTranscript(layer, t, 0);
  }

  function showTranscript(layer, t, dir) {
    S.open = t;
    var el = layer.el, i = S.seq.indexOf(t.id), n = S.seq.length;
    var media = t.thumb
      ? '<img class="hero-bg" src="thumbs/' + esc(t.id) + '.jpg" alt=""><img class="hero-img" src="thumbs/' + esc(t.id) + '.jpg" alt="Imagen del video" data-seed="' + esc(t.id) + '">'
      : '<div class="hero-ph">' + bars(t.id, 24) + '</div>';
    el.querySelector('#hero').innerHTML = media +
      (t.sourceUri ? '<button class="hero-play" type="button" data-act="play" aria-label="Reproducir video">' + ic('play', 26) + '</button>' : '') +
      (n > 1 ? '<button class="hero-nav prev" type="button" data-act="prev" aria-label="Anterior"' + (i <= 0 ? ' disabled' : '') + '>' + ic('left', 26) + '</button>' +
        '<button class="hero-nav next" type="button" data-act="next" aria-label="Siguiente"' + (i >= n - 1 ? ' disabled' : '') + '>' + ic('right', 26) + '</button>' +
        '<span class="hero-count">' + (i + 1) + ' de ' + n + '</span>' : '') +
      '<span class="hero-time">' + clock(t.durationMs) + '</span>';
    el.querySelector('#resTitle').textContent = t.title;
    el.querySelector('#resMeta').textContent = (t.folderName ? 'Carpeta ' + t.folderName + '. ' : '') + plural(t.words || 0, 'palabra', 'palabras') +
      (t.language ? ' en ' + (LANG_NAMES[t.language] || t.language) : '') + ', modelo ' + modelName(t.model) + '.';
    var next = i >= 0 && i < n - 1 ? byId(S.list, S.seq[i + 1]) : null;
    el.querySelector('#nextUp').innerHTML = next
      ? '<button class="nextup" type="button" data-act="next">' + thumbHtml(next) + '<span><span class="nextup-k">Siguiente</span><span class="t-title">' + esc(next.title) + '</span></span>' + ic('right', 20) + '</button>' : '';
    refreshReader();
    var page = el.querySelector('.page');
    page.classList.remove('from-left', 'from-right');
    if (dir) { void page.offsetWidth; page.classList.add(dir > 0 ? 'from-right' : 'from-left'); }
    el.querySelector('.scroll').scrollTop = 0;
  }

  function navigate(delta) {
    var layer = layerOf('result');
    if (!layer || !S.open) return;
    var i = S.seq.indexOf(S.open.id) + delta;
    if (i < 0 || i >= S.seq.length) return;
    var t = callJson('getTranscript', S.seq[i]);
    if (!t) return;
    showTranscript(layer, t, delta);
    call('haptic');
  }

  function attachSwipe(node) {
    var x = 0, y = 0, at = 0, tracking = false;
    node.addEventListener('touchstart', function (ev) {
      tracking = ev.touches.length === 1;
      if (!tracking) return;
      x = ev.touches[0].clientX; y = ev.touches[0].clientY; at = Date.now();
    }, { passive: true });
    node.addEventListener('touchend', function (ev) {
      if (!tracking) return;
      tracking = false;
      var dx = ev.changedTouches[0].clientX - x, dy = ev.changedTouches[0].clientY - y;
      var selecting = window.getSelection && String(window.getSelection()).length > 0;
      if (!selecting && Date.now() - at < 600 && Math.abs(dx) > 70 && Math.abs(dx) > 2 * Math.abs(dy)) navigate(dx < 0 ? 1 : -1);
    }, { passive: true });
  }

  function refreshReader() {
    var layer = layerOf('result');
    if (!layer || !S.open) return;
    var t = S.open;
    layer.el.querySelector('#reader').innerHTML = S.ts
      ? t.segments.map(function (s) { return '<div class="seg"><time>' + clock(s.a) + '</time><p>' + esc(String(s.t).trim()) + '</p></div>'; }).join('')
      : paragraphs(t.segments).map(function (p) { return '<p>' + esc(p) + '</p>'; }).join('');
    Array.prototype.forEach.call(layer.el.querySelectorAll('.tab'), function (b) {
      b.setAttribute('aria-selected', String((b.getAttribute('data-v') === 'time') === S.ts));
    });
  }

  function flashDone(button, label, restore) {
    call('haptic');
    button.classList.add('done');
    button.innerHTML = ic('check', 22) + '<span>' + label + '</span>';
    clearTimeout(button.timer);
    button.timer = setTimeout(function () {
      button.classList.remove('done');
      button.innerHTML = restore;
    }, 1800);
  }
  function copy(text, button, restore) {
    if (call('copyText', text) === false) { toast('No pude copiar. Mantén pulsado el texto para seleccionarlo.'); return; }
    flashDone(button, 'Copiado', restore);
  }

  /* ------------------------------------------------------------------ carpeta de transcripciones */

  function folderItems(id) {
    return S.list.filter(function (t) { return t.folderId === id; }).sort(function (a, b) { return natural(a.fileName, b.fileName); });
  }
  function folderName(id) {
    var t = folderItems(id)[0];
    if (t) return t.folderName;
    var q = S.queue.items.filter(function (x) { return x.folderId === id; })[0];
    return q ? q.folderName : 'Carpeta';
  }
  function folderHtml(id) {
    var items = folderItems(id);
    var total = items.reduce(function (a, t) { return a + t.durationMs; }, 0);
    var words = items.reduce(function (a, t) { return a + (t.words || 0); }, 0);
    var pending = S.queue.items.filter(function (x) { return x.folderId === id && (x.status === 'pending' || x.status === 'running'); }).length;
    var failed = S.queue.items.filter(function (x) { return x.folderId === id && x.status === 'error'; }).length;
    var note = pending || failed ? '<button class="notice" type="button" data-act="queue">' + ic('clock', 18) + '<span>' +
      (pending ? 'Faltan ' + plural(pending, 'video', 'videos') : '') + (pending && failed ? ' y ' : '') + (failed ? plural(failed, 'video con error', 'videos con error') : '') +
      '</span>' + ic('right', 18) + '</button>' : '';
    return '<h1 class="res-title">' + esc(folderName(id)) + '</h1><p class="res-meta">' + plural(items.length, 'video', 'videos') + ', ' + longDur(total) + ' y ' + plural(words, 'palabra', 'palabras') + '.</p>' +
      (items.length ? '<div class="folder-actions"><button class="btn-copy" type="button" data-act="copy-folder" data-v="' + esc(id) + '">' + ic('copy', 20) + '<span>Copiar todo</span></button>' +
        '<button class="btn-sq" type="button" data-act="save-folder" data-v="' + esc(id) + '" aria-label="Guardar en un .txt">' + ic('save', 22) + '</button>' +
        '<button class="btn-sq" type="button" data-act="share-folder" data-v="' + esc(id) + '" aria-label="Compartir">' + ic('share', 22) + '</button></div>' : '') +
      note + '<div class="folder-list">' + items.map(rowHtml).join('') + '</div>';
  }
  function openFolder(id) {
    refreshQueue();
    var layer = makeLayer('folder', topBar('back', 'Volver', '<button class="icon-btn" type="button" data-act="folder-menu" data-v="' + esc(id) + '" aria-label="Más opciones">' + ic('more', 24) + '</button>') +
      '<div class="scroll"><div class="page"></div></div>');
    layer.folderId = id;
    layer.refresh = function () { layer.el.querySelector('.page').innerHTML = folderHtml(id); };
    layer.refresh();
  }

  /* ------------------------------------------------------------------ elegir carpeta para transcribir */

  function selection() {
    var f = (S.folder ? S.folder.files : []).filter(function (x) {
      return (S.folderOpts.recursive || !x.s) && (S.folderOpts.includeDone || !x.x);
    });
    return {
      n: f.length,
      ms: f.reduce(function (a, x) { return a + x.d; }, 0),
      bytes: f.reduce(function (a, x) { return a + x.b; }, 0)
    };
  }
  function toggleRow(act, label, on, sub) {
    return '<button class="setrow" type="button" role="switch" aria-checked="' + on + '" data-act="' + act + '"><span><span class="k">' + label + '</span>' +
      (sub ? '<span class="s">' + sub + '</span>' : '') + '</span><span class="switch"></span></button>';
  }
  function folderSheetHtml() {
    var f = S.folder;
    if (!f.files.length) return '<h3>Carpeta «' + esc(f.folderName) + '»</h3><p class="hint">No encontré videos ni audios en esta carpeta.</p>' + actions(btn('Elegir otra', 'pick-folder', 'primary'));
    var sel = selection();
    var hasSub = f.files.some(function (x) { return x.s; });
    var done = f.files.filter(function (x) { return x.x; }).length;
    var m = modelInfo(S.settings.model);
    var meta = byId(MODELS, S.settings.model);
    var lang = LANGS.filter(function (l) { return l[0] === S.settings.lang; })[0] || LANGS[0];
    return '<h3>Carpeta «' + esc(f.folderName) + '»</h3><p class="hint">' + plural(sel.n, 'video o audio', 'videos y audios') + ', ' + longDur(sel.ms) + ' en total (' + sizeText(sel.bytes) + ').</p>' +
      '<div class="opts">' +
      (hasSub ? toggleRow('opt-recursive', 'Incluir subcarpetas', S.folderOpts.recursive) : '') +
      (done ? toggleRow('opt-done', 'Repetir los ya transcritos', S.folderOpts.includeDone, plural(done, 'video ya tiene texto', 'videos ya tienen texto')) : '') +
      toggleRow('opt-txt', 'Guardar un .txt junto a cada video', S.folderOpts.saveTxt, 'Además de verlo en la app.') +
      '<button class="setrow" type="button" data-act="models"><span class="k">Modelo</span><span class="v">' + esc(modelName(S.settings.model)) + ic('right', 18) + '</span></button>' +
      '<button class="setrow" type="button" data-act="lang"><span class="k">Idioma</span><span class="v">' + esc(lang[1]) + ic('right', 18) + '</span></button></div>' +
      (m && !m.installed ? '<p class="hint">Antes se descargará el modelo (' + sizeText(m.bytes) + ')' + (S.device.metered ? '. Ahora estás con datos móviles' : '') + '.</p>' : '') +
      ramWarning(m) +
      (meta && meta.heavy ? '<p class="hint">Con este modelo puede tardar más que lo que duran los videos. Sigue en segundo plano; conviene dejar el teléfono cargando.</p>' : '') +
      actions(btn('Transcribir ' + plural(sel.n, 'video', 'videos'), 'start-folder', 'primary', sel.n ? '' : ' disabled'));
  }
  function onScan(n) {
    if (n < 0) { if (S.scanLayer) S.scanLayer.close(); return; }
    if (!S.scanLayer) {
      S.scanLayer = sheet('', 'folder-start');
      S.scanLayer.onClose = function () { S.scanLayer = null; };
    }
    S.scanLayer.refresh = null;
    S.scanLayer.body.innerHTML = '<h3>Revisando la carpeta…</h3><p class="hint">' + (n ? plural(n, 'video encontrado', 'videos encontrados') : 'Buscando videos y audios') + '.</p><div class="spinner"></div>';
  }
  function onFolder(data) {
    S.folder = data;
    S.folderOpts.includeDone = false;
    refreshModels(); refreshDevice();
    if (!S.scanLayer) onScan(0);
    var l = S.scanLayer;
    l.refresh = function () { refreshModels(); l.body.innerHTML = folderSheetHtml(); };
    l.body.innerHTML = folderSheetHtml();
  }
  function startFolderNow() {
    var n = selection().n;
    S.expectRun = true;
    call('startFolder', JSON.stringify(S.folderOpts));
    closeSheets();
    toast('Preparando ' + plural(n, 'video', 'videos') + '…');
  }

  /* ------------------------------------------------------------------ modelos */

  function modelRow(m, meta) {
    var cur = S.settings.model === m.id;
    var status = m.installed ? '<span class="pill ok">' + (m.where === 'folder' ? 'En carpeta' : 'Descargado') + '</span>' : '<span class="pill">' + sizeText(m.bytes) + '</span>';
    return '<div class="opt" role="radio" tabindex="0" aria-checked="' + cur + '" data-act="set-model" data-v="' + esc(m.id) + '"><span class="radio"></span>' +
      '<span class="main"><div class="name">' + esc(meta ? meta.name : modelName(m.id)) + (meta && meta.tag ? ' <span class="tag">' + meta.tag + '</span>' : '') + '</div>' +
      '<div class="sub">' + (meta ? meta.blurb : 'Modelo importado por ti.') + (m.installed ? ' ' + sizeText(m.bytes) + '.' : '') + '</div>' + ramWarning(m) + '</span>' +
      status + '<button class="kebab" type="button" data-act="model-menu" data-v="' + esc(m.id) + '" aria-label="Opciones del modelo">' + ic('more', 20) + '</button></div>';
  }
  function modelsHtml() {
    var group = function (title, test) {
      var rows = MODELS.filter(test).map(function (meta) { var m = modelInfo(meta.id); return m ? modelRow(m, meta) : ''; }).join('');
      return rows ? '<h4>' + title + '</h4>' + rows : '';
    };
    var custom = S.models.filter(function (m) { return m.custom; }).map(function (m) { return modelRow(m, null); }).join('');
    var folder = S.device.modelFolder;
    return '<h3>Modelo de voz</h3><p class="hint">Más precisión significa más tiempo y batería. Cada modelo se descarga una sola vez.</p>' +
      '<div class="opts" role="radiogroup">' + group('Alta precisión', function (m) { return m.heavy; }) + group('Ligeros', function (m) { return !m.heavy; }) +
      (custom ? '<h4>Importados</h4>' + custom : '') + '</div>' +
      '<div class="folderbox">' + ic('folder', 22) + '<div class="fb-main"><div class="name">' + (folder ? 'Modelos en «' + esc(folder) + '»' : 'Guardar modelos en tu teléfono') + '</div>' +
      '<div class="sub">' + (folder ? 'Se conservan aunque desinstales la app.' : 'Elige una carpeta: si reinstalas, no hará falta descargarlos otra vez.') + '</div></div></div>' +
      actions(btn(folder ? 'Cambiar carpeta' : 'Elegir carpeta', 'model-folder', 'primary'), btn('Importar .bin', 'import-model')) +
      (folder ? '<button class="link center" type="button" data-act="forget-folder">Dejar de usar la carpeta</button>' : '');
  }
  function openModels() {
    refreshModels(); refreshDevice();
    var l = sheet(modelsHtml(), 'models');
    l.refresh = function () { refreshModels(); refreshDevice(); l.body.innerHTML = modelsHtml(); };
  }
  function modelMenu(id) {
    var m = modelInfo(id);
    if (!m) return;
    var row = function (act, label, icon, danger) {
      return '<button class="opt" type="button" data-act="' + act + '" data-v="' + esc(id) + '"><span class="main"><span class="name"' + (danger ? ' style="color:var(--danger)"' : '') + '>' + label + '</span></span>' + ic(icon, 20) + '</button>';
    };
    sheet('<h3>' + esc(modelName(id)) + '</h3><p class="hint">' + esc(m.file) + ', ' + sizeText(m.bytes) + '</p><div class="opts">' +
      (m.installed ? row('export-model', 'Guardar una copia en el teléfono', 'save') + row('delete-model', 'Eliminar modelo', 'trash', true)
        : (m.custom ? '' : row('download-model', 'Descargar ahora', 'save'))) + '</div>');
  }

  /* ------------------------------------------------------------------ ajustes */

  function settingsHtml() {
    var st = S.settings;
    var lang = LANGS.filter(function (l) { return l[0] === st.lang; })[0] || LANGS[0];
    var themes = [['auto', 'Automático'], ['light', 'Claro'], ['dark', 'Oscuro']];
    var folder = S.device.modelFolder;
    return '<h1 class="res-title">Ajustes</h1>' +
      '<div class="sec"><h2>Transcripción</h2>' +
      '<button class="setrow" type="button" data-act="models"><span class="k">Modelo de voz</span><span class="v">' + esc(modelName(st.model)) + ic('right', 18) + '</span></button>' +
      '<button class="setrow" type="button" data-act="lang"><span class="k">Idioma de los videos</span><span class="v">' + esc(lang[1]) + ic('right', 18) + '</span></button>' +
      toggleRow('toggle-beam', 'Precisión máxima', !!st.beam, 'Prueba varias opciones por frase. Bastante más lento.') + '</div>' +
      '<div class="sec"><h2>Modelos en tu teléfono</h2>' +
      '<button class="setrow" type="button" data-act="model-folder"><span><span class="k">Carpeta de modelos</span><span class="s">' + (folder ? esc(folder) : 'Sin elegir') + '</span></span><span class="v">' + ic('right', 18) + '</span></button>' +
      '<button class="setrow" type="button" data-act="import-model"><span class="k">Importar un modelo (.bin)</span><span class="v">' + ic('right', 18) + '</span></button></div>' +
      '<div class="sec"><h2>Segundo plano</h2>' +
      (S.device.batteryExempt
        ? '<div class="setrow"><span><span class="k">Sin restricciones de batería</span><span class="s">Las colas largas no se detendrán.</span></span><span class="v ok">' + ic('check', 20) + '</span></div>'
        : '<button class="setrow" type="button" data-act="battery"><span><span class="k">Permitir sin restricciones de batería</span><span class="s">Para que Android no detenga colas largas.</span></span><span class="v">' + ic('right', 18) + '</span></button>') + '</div>' +
      '<div class="sec"><h2>Apariencia</h2><div class="setrow"><span class="k">Tema</span><div class="seg3" role="tablist">' +
      themes.map(function (t) { return '<button class="tab" type="button" role="tab" aria-selected="' + (st.theme === t[0]) + '" data-act="set-theme" data-v="' + t[0] + '">' + t[1] + '</button>'; }).join('') +
      '</div></div></div>' +
      '<div class="sec"><h2>Privacidad</h2><div class="about"><p>Tus videos y tus textos nunca salen del teléfono: la transcripción se hace aquí, con el modelo Whisper.</p>' +
      '<p>La app solo usa internet para descargar un modelo, una sola vez.</p></div></div>' +
      '<div class="sec"><h2>Acerca de</h2><div class="about"><p>Transcriptor ' + esc(call('appVersion') || '') + '. Motor: whisper.cpp (licencia MIT). Modelos: Whisper de OpenAI (licencia MIT). Tipografías: Bricolage Grotesque y Literata (licencia OFL).</p></div></div>';
  }
  function openSettings() {
    refreshDevice();
    var layer = makeLayer('settings', topBar('back', 'Volver') + '<div class="scroll"><div class="page"></div></div>');
    layer.refresh = function () { refreshDevice(); layer.el.querySelector('.page').innerHTML = settingsHtml(); };
    layer.refresh();
  }

  /* ------------------------------------------------------------------ otras hojas */

  function pickLang() {
    var cur = S.settings.lang;
    sheet('<h3>Idioma de los videos</h3><p class="hint">«Automático» lo detecta en los primeros segundos con voz, video por video.</p>' +
      '<div class="opts" role="radiogroup">' + LANGS.map(function (l) {
        return '<div class="opt" role="radio" tabindex="0" aria-checked="' + (cur === l[0]) + '" data-act="set-lang" data-v="' + l[0] + '"><span class="radio"></span><span class="main"><span class="name">' + esc(l[1]) + '</span></span></div>';
      }).join('') + '</div>');
  }
  function menuRow(act, id, label, icon, danger) {
    return '<button class="opt" type="button" data-act="' + act + '" data-id="' + esc(id) + '"><span class="main"><span class="name"' + (danger ? ' style="color:var(--danger)"' : '') + '>' + label + '</span></span>' + ic(icon, 20) + '</button>';
  }
  function titleOf(id) { var t = byId(S.list, id) || (S.open && S.open.id === id ? S.open : null); return t ? t.title : ''; }
  function itemMenu(id) {
    var t = byId(S.list, id) || S.open;
    sheet('<h3>' + esc(titleOf(id)) + '</h3><div class="opts">' +
      (t && (t.hasSource || t.sourceUri) ? menuRow('play', id, 'Reproducir el video', 'play') : '') +
      menuRow('rename', id, 'Cambiar nombre', 'edit') + menuRow('ask-delete', id, 'Eliminar', 'trash', true) + '</div>');
  }
  function folderMenu(id) {
    sheet('<h3>' + esc(folderName(id)) + '</h3><div class="opts">' + menuRow('ask-delete-folder', id, 'Eliminar estas transcripciones', 'trash', true) + '</div>');
  }
  function renameSheet(id) {
    var s = sheet('<h3>Cambiar nombre</h3><input class="field" id="renameInput" type="text" maxlength="120" value="' + esc(titleOf(id)) + '" autocomplete="off">' +
      actions(btn('Cancelar', 'sheet-close'), btn('Guardar', 'do-rename', 'primary', ' data-id="' + esc(id) + '"')));
    var input = s.el.querySelector('#renameInput');
    setTimeout(function () { input.focus(); input.select(); }, 320);
  }
  function confirmSheet(title, text, act, label, extra) {
    sheet('<h3>' + title + '</h3><p class="hint">' + text + '</p>' + actions(btn('No', 'sheet-close'), btn(label, act, 'danger', extra || '')));
  }
  function saveSheet() {
    if (!S.open) return;
    sheet('<h3>Guardar como archivo</h3><div class="opts">' +
      '<button class="opt" type="button" data-act="save-txt"><span class="main"><span class="name">Texto (.txt)</span><span class="sub">Lo que ves en pantalla, listo para editar.</span></span>' + ic('save', 20) + '</button>' +
      '<button class="opt" type="button" data-act="save-srt"><span class="main"><span class="name">Subtítulos (.srt)</span><span class="sub">Con tiempos, para un reproductor o editor de video.</span></span>' + ic('save', 20) + '</button></div>');
  }
  function withModel(fn) {
    refreshModels(); refreshDevice();
    var m = modelInfo(S.settings.model);
    if (!m) { S.settings.model = 'base'; saveSettings(); renderHome(); m = modelInfo('base'); }
    if (!m || m.installed) { fn(); return; }
    S.pending = fn;
    sheet('<h3>Primero, el modelo de voz</h3><p class="hint">Para transcribir sin internet descargo el modelo «' + esc(modelName(m.id)) + '» (' + sizeText(m.bytes) + '). Se hace una sola vez.' +
      (S.device.metered && m.bytes > 2e8 ? ' Estás usando datos móviles.' : '') + '</p>' + ramWarning(m) + actions(btn('Ahora no', 'sheet-close'), btn('Continuar', 'go', 'primary')));
  }

  /* ------------------------------------------------------------------ acciones */

  function settingsChanged() {
    saveSettings();
    renderHome();
    refreshLayers();
  }

  var ACT = {
    pick: function () { withModel(function () { S.expectRun = true; call('pickFiles'); }); },
    'pick-folder': function () { closeSheets(); call('pickFolder'); },
    go: function () { closeTop(); var f = S.pending; S.pending = null; if (f) f(); },
    'sheet-close': function () { closeTop(); },
    close: function () { closeTop(); },
    settings: openSettings,
    lang: pickLang,
    models: openModels,
    'set-lang': function (el) { S.settings.lang = el.getAttribute('data-v'); setTimeout(function () { closeTop(); settingsChanged(); }, 140); },
    'set-model': function (el) { S.settings.model = el.getAttribute('data-v'); setTimeout(function () { closeTop(); settingsChanged(); }, 140); el.setAttribute('aria-checked', 'true'); },
    'toggle-beam': function () { S.settings.beam = !S.settings.beam; settingsChanged(); },
    'model-menu': function (el) { modelMenu(el.getAttribute('data-v')); },
    'download-model': function (el) {
      closeTop();
      var m = modelInfo(el.getAttribute('data-v'));
      if (m && S.device.metered && m.bytes > 2e8) toast('Descargando con datos móviles (' + sizeText(m.bytes) + ').');
      S.expectRun = true;
      call('downloadModel', el.getAttribute('data-v'));
    },
    'export-model': function (el) { closeTop(); S.expectRun = true; call('exportModel', el.getAttribute('data-v')); },
    'delete-model': function (el) {
      var id = el.getAttribute('data-v');
      closeTop();
      confirmSheet('¿Eliminar el modelo?', 'Se borra «' + esc(modelName(id)) + '» del teléfono. Podrás volver a descargarlo.', 'do-delete-model', 'Eliminar', ' data-v="' + esc(id) + '"');
    },
    'do-delete-model': function (el) {
      closeTop();
      if (call('deleteModel', el.getAttribute('data-v')) === false) toast('No se puede eliminar mientras se está transcribiendo.');
      else toast('Modelo eliminado.');
      refreshModels(); refreshLayers(); renderHome();
    },
    'model-folder': function () { call('pickModelFolder'); },
    'forget-folder': function () { call('forgetModelFolder'); toast('Los próximos modelos se guardarán dentro de la app.'); },
    'import-model': function () { S.expectRun = true; call('importModel'); },
    battery: function () { call('requestBatteryExemption'); setTimeout(refreshLayers, 1500); },
    'set-theme': function (el) { S.settings.theme = el.getAttribute('data-v'); saveSettings(); applyTheme(); refreshLayers(); },

    'opt-recursive': function () { S.folderOpts.recursive = !S.folderOpts.recursive; if (S.scanLayer) S.scanLayer.refresh(); },
    'opt-done': function () { S.folderOpts.includeDone = !S.folderOpts.includeDone; if (S.scanLayer) S.scanLayer.refresh(); },
    'opt-txt': function () { S.folderOpts.saveTxt = !S.folderOpts.saveTxt; if (S.scanLayer) S.scanLayer.refresh(); },
    'start-folder': function () {
      refreshDevice();
      if (S.device.batteryExempt) { startFolderNow(); return; }
      sheet('<h3>Que no se detenga</h3><p class="hint">Para que Android no corte la cola con la pantalla apagada, permite que Transcriptor trabaje sin restricciones de batería.</p>' +
        actions(btn('Seguir sin eso', 'battery-no'), btn('Permitir', 'battery-yes', 'primary')));
    },
    'battery-yes': function () { call('requestBatteryExemption'); startFolderNow(); },
    'battery-no': function () { startFolderNow(); },

    open: function (el) {
      var id = el.getAttribute('data-id'), seq = null;
      var folder = layerOf('folder');
      if (folder) seq = folderItems(folder.folderId).map(function (t) { return t.id; });
      else if (S.q.trim()) seq = visibleList().map(function (t) { return t.id; });
      closeSheets();
      openResult(id, seq);
    },
    'open-folder': function (el) { openFolder(el.getAttribute('data-v')); },
    'folder-menu': function (el) { folderMenu(el.getAttribute('data-v')); },
    menu: function (el) { itemMenu(el.getAttribute('data-id')); },
    rmenu: function () { if (S.open) itemMenu(S.open.id); },
    play: function (el) { var id = el.getAttribute('data-id') || (S.open && S.open.id); closeSheets(); if (id) call('openVideo', id); },
    prev: function () { navigate(-1); },
    next: function () { navigate(1); },
    tab: function (el) { S.ts = el.getAttribute('data-v') === 'time'; refreshReader(); },
    fs: function () {
      S.settings.fs = ((S.settings.fs == null ? 1 : S.settings.fs) + 1) % 3; saveSettings();
      document.documentElement.setAttribute('data-fs', String(S.settings.fs));
    },
    copy: function (el) { if (S.open) copy(plainText(S.open, S.ts), el, ic('copy', 22) + '<span>Copiar todo</span>'); },
    share: function () { if (S.open) call('shareText', S.open.title, plainText(S.open, S.ts)); },
    save: saveSheet,
    'save-txt': function () { closeTop(); call('saveFile', fileBase(S.open.title) + '.txt', 'text/plain', plainText(S.open, S.ts)); },
    'save-srt': function () { closeTop(); call('saveFile', fileBase(S.open.title) + '.srt', 'application/x-subrip', srt(S.open)); },
    'copy-folder': function (el) { copy(call('folderText', el.getAttribute('data-v')) || '', el, ic('copy', 20) + '<span>Copiar todo</span>'); },
    'save-folder': function (el) { var id = el.getAttribute('data-v'); call('saveFile', fileBase(folderName(id)) + '.txt', 'text/plain', call('folderText', id) || ''); },
    'share-folder': function (el) { var id = el.getAttribute('data-v'); call('shareText', folderName(id), call('folderText', id) || ''); },

    rename: function (el) { var id = el.getAttribute('data-id'); closeTop(); renameSheet(id); },
    'do-rename': function (el) {
      var id = el.getAttribute('data-id'), input = document.getElementById('renameInput');
      var title = (input.value || '').trim();
      if (!title) { input.focus(); return; }
      call('renameTranscript', id, title);
      closeTop();
      if (S.open && S.open.id === id) {
        S.open.title = title;
        var r = layerOf('result'); if (r) r.el.querySelector('#resTitle').textContent = title;
      }
      refreshList(); refreshLayers();
    },
    'ask-delete': function (el) {
      var id = el.getAttribute('data-id'); closeTop();
      confirmSheet('¿Eliminar esta transcripción?', 'Se borra solo de la app. El video original no se toca.', 'do-delete', 'Eliminar', ' data-id="' + esc(id) + '"');
    },
    'do-delete': function (el) {
      var id = el.getAttribute('data-id');
      call('deleteTranscript', id);
      closeTop();
      var r = layerOf('result');
      if (r && S.open && S.open.id === id) {
        var i = S.seq.indexOf(id);
        S.seq.splice(i, 1);
        refreshList();
        if (S.seq.length) showTranscript(r, callJson('getTranscript', S.seq[Math.min(i, S.seq.length - 1)]), 1);
        else r.close();
      } else {
        refreshList();
      }
      refreshLayers();
      toast('Transcripción eliminada.');
    },
    'ask-delete-folder': function (el) {
      var id = el.getAttribute('data-id'); closeTop();
      confirmSheet('¿Eliminar la carpeta de la app?', 'Se borran sus ' + plural(folderItems(id).length, 'transcripción', 'transcripciones') + '. Los videos no se tocan.', 'do-delete-folder', 'Eliminar', ' data-id="' + esc(id) + '"');
    },
    'do-delete-folder': function (el) {
      var id = el.getAttribute('data-id');
      call('deleteFolder', id);
      closeTop();
      var f = layerOf('folder'); if (f) f.close();
      refreshList();
      toast('Carpeta eliminada de la app.');
    },

    search: function () {
      S.searchOpen = !S.searchOpen;
      if (!S.searchOpen) S.q = '';
      renderHome();
      if (S.searchOpen) { var i = document.getElementById('q'); if (i) i.focus(); }
    },
    progress: openProgress,
    queue: openQueueSheet,
    pause: function () { call('pause'); toast('Pausando… el avance queda guardado.'); },
    resume: function () { S.expectRun = true; call('resume'); refreshQueue(); renderHome(); },
    cancel: function () {
      refreshQueue();
      var left = S.queue.items.filter(function (x) { return x.status === 'pending' || x.status === 'running'; }).length;
      if (left > 1) confirmSheet('¿Cancelar la cola?', 'Quedan ' + plural(left, 'video', 'videos') + '. Lo que ya está transcrito se conserva.', 'do-cancel', 'Cancelar cola');
      else ACT['do-cancel']();
    },
    'do-cancel': function () { closeSheets(); call('cancel'); refreshQueue(); renderHome(); },
    skip: function (el) { call('skip', el.getAttribute('data-id')); setTimeout(function () { refreshQueue(); refreshLayers(); renderHome(); }, 250); },
    retry: function () { S.expectRun = true; call('retryFailed'); refreshQueue(); refreshLayers(); renderHome(); },
    'clear-queue': function () { call('clearFinished'); refreshQueue(); refreshLayers(); renderHome(); }
  };

  document.addEventListener('click', function (ev) {
    var el = ev.target.closest ? ev.target.closest('[data-act]') : null;
    if (!el || el.disabled) return;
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
  // Si una miniatura no existe, se muestra la onda en su lugar.
  document.addEventListener('error', function (ev) {
    var img = ev.target;
    if (!img || img.tagName !== 'IMG') return;
    var seed = img.getAttribute('data-seed');
    if (img.className === 'hero-img') img.parentNode.querySelector('.hero-bg').remove();
    if (seed) img.outerHTML = img.className === 'hero-img' ? '<div class="hero-ph">' + bars(seed, 24) + '</div>' : bars(seed);
    else img.remove();
  }, true);

  /* ------------------------------------------------------------------ estado del motor */

  function finishRun(s, watched) {
    var n = s.doneIds.length, errs = s.errors;
    refreshQueue();
    refreshList();
    refreshLayers();
    if (errs.length) toast(errs[0] + (errs.length > 1 ? ' (y ' + (errs.length - 1) + ' más)' : ''), { label: 'Ver', fn: openQueueSheet });
    if (s.paused) { toast('En pausa. El avance quedó guardado.'); return; }
    if (s.cancelled) { toast(n ? 'Cancelado. Se conserva lo que ya estaba listo.' : 'Transcripción cancelada.'); return; }
    if (!n) return;
    var last = byId(S.list, s.doneIds[n - 1]);
    var open = function () {
      if (n > 1 && last && last.folderId) openFolder(last.folderId); else openResult(s.doneIds[n - 1]);
    };
    if (watched && !stack.length) open();
    else toast(n === 1 ? 'Transcripción lista.' : n + ' transcripciones listas.', { label: 'Abrir', fn: open });
  }

  function onState(s) {
    s.doneIds = s.doneIds || []; s.errors = s.errors || []; s.tail = s.tail || [];
    var prev = S.engine;
    S.engine = s;
    var changed = s.running !== prev.running || s.itemId !== prev.itemId || s.count !== prev.count ||
      s.queueDone !== prev.queueDone || s.failed !== prev.failed || s.paused !== prev.paused || s.stage !== prev.stage;
    var newDone = s.doneIds.length !== (prev.doneIds || []).length;
    if (s.running && S.expectRun) { S.expectRun = false; openProgress(); }
    if (changed) refreshQueue();
    if (!s.running && prev.running) {
      var watched = !!S.overlay;
      if (S.overlay) S.overlay.close();
      finishRun(s, watched);
      return;
    }
    if (newDone) refreshList(); else if (changed) renderHome();
    if (changed || newDone) stack.forEach(function (l) { if (l.kind === 'queue' || l.kind === 'folder') l.refresh(); });
    if (s.running) { updateProgress(); updateQueueCard(); }
  }

  window.__native = {
    emit: function (type, payload) {
      var data = payload;
      try { data = JSON.parse(payload); } catch (e) { /* texto plano */ }
      if (type === 'state') onState(data);
      else if (type === 'toast') toast(String(data));
      else if (type === 'open') { closeSheets(); openResult(String(data)); }
      else if (type === 'theme') applyTheme();
      else if (type === 'scan') onScan(Number(data));
      else if (type === 'folder') onFolder(data);
      else if (type === 'models') { refreshModels(); refreshDevice(); refreshLayers(); renderHome(); }
    }
  };
  window.__onBack = closeTop;

  /* ------------------------------------------------------------------ arranque */

  (function init() {
    var saved = callJson('getSettings') || {};
    for (var k in saved) if (Object.prototype.hasOwnProperty.call(saved, k)) S.settings[k] = saved[k];
    applyTheme();
    refreshModels();
    refreshDevice();
    S.list = callJson('listTranscripts') || [];
    refreshQueue();
    renderHome();
    var st = callJson('getState');
    if (st) onState(st);
  })();
})();
