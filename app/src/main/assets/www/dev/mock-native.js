/* Solo para desarrollo: si abres index.html en un navegador de escritorio (sin la app Android),
   este archivo simula el objeto `Native` con datos de ejemplo. Dentro de la app no hace nada. */
(function () {
  'use strict';
  if (window.Native) return;

  var settings = {};
  var now = Date.now();
  var SIZES = { tiny: 32.2e6, base: 59.7e6, small: 190.1e6, medium: 539.2e6, turbo: 574e6, 'turbo-full': 1624.6e6, large: 1081.1e6, 'large-full': 3095e6 };
  var RAM = { tiny: 2, base: 3, small: 4, medium: 6, turbo: 6, 'turbo-full': 8, large: 8, 'large-full': 12 };
  var installed = { base: 'app' };
  var custom = [];
  var modelFolder = '';
  var batteryExempt = false;

  function seg(a, t) { return { a: a * 1000, b: (a + 6) * 1000, t: t }; }
  var DEMO = [
    seg(0, 'Bueno, hoy vamos a ver el tema de las derivadas, que es una de las ideas más importantes del cálculo.'),
    seg(7, 'La derivada de una función en un punto mide qué tan rápido está cambiando esa función justo ahí.'),
    seg(15, 'Piensen en la velocidad de un coche: no es la velocidad promedio del viaje, sino lo que marca el velocímetro en este instante.'),
    seg(29, 'Para calcularla tomamos dos puntos muy cercanos, trazamos la recta que los une y vamos acercándolos cada vez más.'),
    seg(41, 'Esa recta se convierte en la tangente, y su pendiente es, precisamente, la derivada.'),
    seg(52, 'Veamos un ejemplo con una parábola, la función x al cuadrado.')
  ];
  var db = {};
  var order = [];
  function add(id, o) {
    db[id] = Object.assign({ id: id, createdAt: now, durationMs: 754000, language: 'es', model: 'turbo', words: 1842, segments: DEMO, fileName: o.title + '.mp4', sourceUri: 'content://demo/' + id, mime: 'video/mp4', folderId: '', folderName: '', thumb: false }, o);
    order.unshift(id);
  }
  add('ex4', { title: 'Tutorial de cocina', createdAt: now - 86400e3 * 9, durationMs: 305000, language: 'en', words: 640, thumb: true });
  add('ex3', { title: 'Entrevista con Marta', createdAt: now - 86400e3 * 1.2, durationMs: 2310000, words: 5120, model: 'small', thumb: true });
  add('c2', { title: 'Clase 2', createdAt: now - 3600e3 * 2, folderId: 'f1', folderName: 'Cálculo', thumb: true });
  add('c10', { title: 'Clase 10', createdAt: now - 3600e3, folderId: 'f1', folderName: 'Cálculo', thumb: true, durationMs: 1204000 });
  add('c1', { title: 'Clase 1', createdAt: now - 3600e3 * 3, folderId: 'f1', folderName: 'Cálculo', thumb: true });

  var queue = [];
  var paused = false;
  var timer = null;
  var current = null;

  function idle() {
    return { running: false, paused: paused, stage: 'idle', name: '', itemId: '', thumb: '', folderName: '', index: 0, count: 0, queueDone: 0, failed: 0, progress: 0, elapsedMs: 0, etaMs: -1, totalEtaMs: -1, speed: 0, durationMs: 0, doneMs: 0, dlDone: 0, dlTotal: 0, note: '', tail: [], doneIds: [], errors: [], cancelled: false };
  }
  var state = idle();

  function emit(type, data) { if (window.__native) window.__native.emit(type, JSON.stringify(data)); }
  function send() { emit('state', Object.assign({}, state, { paused: paused })); }
  function counts() {
    state.count = queue.length;
    state.queueDone = queue.filter(function (q) { return q.status === 'done'; }).length;
    state.failed = queue.filter(function (q) { return q.status === 'error'; }).length;
    state.index = Math.min(state.count, state.queueDone + state.failed + 1);
  }
  function summary(t) {
    var text = t.segments.map(function (s) { return s.t; }).join(' ');
    var o = Object.assign({}, t, { preview: text.slice(0, 200), hasSource: !!t.sourceUri });
    delete o.segments;
    return o;
  }

  function run() {
    if (timer) return;
    state.running = true; state.cancelled = false; state.doneIds = []; state.errors = [];
    var tick = 0;
    var fast = window.__mockFast ? 4 : 1;
    timer = setInterval(function () {
      if (paused || state.cancelled) { stop(); return; }
      if (!current) {
        current = queue.filter(function (q) { return q.status === 'pending'; })[0];
        if (!current) { stop(); return; }
        tick = 0;
        Object.assign(state, { stage: 'loading', itemId: current.id, name: current.name, folderName: current.folderName, thumb: '', progress: -1, tail: [], durationMs: current.durationMs });
        counts(); send();
        return;
      }
      tick++;
      if (tick < 3) return;
      var p = Math.min(1, (tick - 2) / (24 / fast));
      Object.assign(state, {
        stage: 'transcribing', progress: p, elapsedMs: (tick - 2) * 250, speed: 1.3,
        etaMs: p > 0.05 ? Math.round((1 - p) * current.durationMs / 1.3) : -1,
        totalEtaMs: queue.length > 1 ? Math.round(((1 - p) * current.durationMs + 600000 * (queue.filter(function (q) { return q.status === 'pending'; }).length - 1)) / 1.3) : -1,
        tail: DEMO.slice(0, Math.min(DEMO.length, Math.floor(p * DEMO.length) + 1)).slice(-3).map(function (s) { return s.t; })
      });
      if (p >= 1) {
        if (/dañado/.test(current.name)) {
          current.status = 'error'; current.error = '«' + current.name + '»: no tiene audio';
          state.errors = state.errors.concat(current.error);
        } else {
          var id = 'n' + current.id;
          add(id, { title: current.name.replace(/^.*\//, '').replace(/\.[^.]+$/, ''), createdAt: Date.now(), folderId: current.folderId, folderName: current.folderName, fileName: current.name, durationMs: current.durationMs });
          current.status = 'done'; current.transcriptId = id;
          state.doneIds = state.doneIds.concat(id);
        }
        current = null;
        counts(); send();
        return;
      }
      counts(); send();
    }, 250);
  }
  function stop() {
    clearInterval(timer); timer = null; current = null;
    state.running = false; state.stage = 'idle'; state.itemId = '';
    counts(); send();
  }
  function enqueue(items) {
    if (!queue.some(function (q) { return q.status === 'pending'; })) queue = [];
    items.forEach(function (it, i) {
      queue.push({ id: 'q' + Date.now().toString(36) + i + Math.random().toString(36).slice(2, 5), name: it.name, folderId: it.folderId || '', folderName: it.folderName || '', durationMs: it.durationMs, status: 'pending', error: '', transcriptId: '' });
    });
    paused = false;
    state.running = true; counts(); send();
    run();
  }

  var folderFiles = [
    { d: 754000, b: 210e6, s: false, x: false, n: 'Clase 11.mp4' },
    { d: 604000, b: 180e6, s: false, x: false, n: 'Clase 12.mp4' },
    { d: 90000, b: 20e6, s: true, x: false, n: 'Extras/video dañado.mp4' },
    { d: 754000, b: 200e6, s: false, x: true, n: 'Clase 1.mp4' }
  ];
  function fakeModels() {
    return Object.keys(SIZES).map(function (k) {
      return { id: k, file: 'ggml-' + k + '.bin', bytes: SIZES[k], ram: RAM[k], custom: false, installed: !!installed[k], where: installed[k] || '' };
    }).concat(custom);
  }

  window.Native = {
    getState: function () { return JSON.stringify(Object.assign({}, state, { paused: paused })); },
    getSettings: function () { return JSON.stringify(settings); },
    setSettings: function (j) { settings = JSON.parse(j); },
    getModels: function () { return JSON.stringify(fakeModels()); },
    deviceInfo: function () { return JSON.stringify({ ramBytes: 7.6e9, metered: false, batteryExempt: batteryExempt, modelFolder: modelFolder }); },
    listTranscripts: function () { return JSON.stringify(order.map(function (id) { return summary(db[id]); })); },
    getTranscript: function (id) { return db[id] ? JSON.stringify(db[id]) : ''; },
    deleteTranscript: function (id) { delete db[id]; order = order.filter(function (x) { return x !== id; }); },
    renameTranscript: function (id, t) { if (db[id]) db[id].title = t; },
    folderText: function (fid) { return order.filter(function (id) { return db[id].folderId === fid; }).map(function (id) { return db[id].title + '\n\n' + db[id].segments.map(function (s) { return s.t; }).join(' '); }).join('\n\n\n'); },
    deleteFolder: function (fid) { order.slice().forEach(function (id) { if (db[id].folderId === fid) window.Native.deleteTranscript(id); }); },
    openVideo: function (id) { window.__lastOpened = id; },
    pickFiles: function () { enqueue([{ name: 'video_de_ejemplo.mp4', durationMs: 754000 }]); },
    pickFolder: function () {
      emit('scan', 0);
      setTimeout(function () { emit('folder', { folderName: 'Curso de álgebra', files: folderFiles }); }, 150);
    },
    startFolder: function (json) {
      var o = JSON.parse(json);
      window.__lastFolderOptions = o;
      enqueue(folderFiles.filter(function (f) { return (o.recursive || !f.s) && (o.includeDone || !f.x); })
        .map(function (f) { return { name: f.n, durationMs: f.d, folderId: 'f2', folderName: 'Curso de álgebra' }; }));
    },
    getQueue: function () { return JSON.stringify({ paused: paused, items: queue.map(function (q) { return Object.assign({}, q, { status: current && q.id === current.id ? 'running' : q.status }); }) }); },
    pause: function () { paused = true; send(); },
    resume: function () { paused = false; state.running = true; send(); run(); },
    cancel: function () { queue = queue.filter(function (q) { return q.status !== 'pending'; }); paused = false; state.cancelled = true; if (!timer) send(); },
    skip: function (id) { if (current && current.id === id) current = null; queue = queue.filter(function (q) { return q.id !== id; }); counts(); send(); },
    retryFailed: function () { queue.forEach(function (q) { if (q.status === 'error') { q.status = 'pending'; q.name = q.name.replace('dañado', 'reparado'); } }); paused = false; state.running = true; send(); run(); },
    clearFinished: function () { queue = queue.filter(function (q) { return q.status === 'pending'; }); counts(); send(); },
    requestBatteryExemption: function () { batteryExempt = true; },
    downloadModel: function (id) { installed[id] = modelFolder ? 'folder' : 'app'; setTimeout(function () { emit('models', true); emit('toast', 'Modelo descargado'); }, 100); },
    deleteModel: function (id) { if (state.running) return false; delete installed[id]; custom = custom.filter(function (m) { return m.id !== id; }); return true; },
    pickModelFolder: function () { modelFolder = 'Modelos Whisper'; Object.keys(installed).forEach(function (k) { installed[k] = 'folder'; }); emit('models', true); },
    forgetModelFolder: function () { modelFolder = ''; Object.keys(installed).forEach(function (k) { if (installed[k] === 'folder') delete installed[k]; }); emit('models', true); },
    importModel: function () { custom.push({ id: 'file:ggml-mi-modelo.bin', file: 'ggml-mi-modelo.bin', bytes: 466e6, ram: 0, custom: true, installed: true, where: modelFolder ? 'folder' : 'app' }); emit('models', true); emit('toast', 'Modelo importado: ggml-mi-modelo.bin'); },
    exportModel: function (id) { window.__lastExport = id; emit('toast', 'Copia del modelo guardada'); },
    copyText: function (t) { try { navigator.clipboard.writeText(t); } catch (e) { /* sin portapapeles */ } window.__lastCopied = t; return true; },
    shareText: function (title, t) { window.__lastShared = [title, t]; },
    saveFile: function (name, mime, t) { window.__lastSaved = [name, mime, t]; },
    systemDark: function () { return !!(window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches); },
    setBars: function () {},
    haptic: function () {},
    appVersion: function () { return '2.0 (vista previa)'; }
  };
})();
