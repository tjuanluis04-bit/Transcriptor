/* Solo para desarrollo: si abres index.html en un navegador de escritorio (sin la app Android),
   este archivo simula el objeto `Native` con datos de ejemplo. Dentro de la app no hace nada. */
(function () {
  'use strict';
  if (window.Native) return;

  var settings = {};
  var models = { tiny: false, base: true, small: false };
  var now = Date.now();

  function seg(a, t) { return { a: a * 1000, b: (a + 6) * 1000, t: t }; }
  var DEMO = [
    seg(0, 'Bueno, hoy vamos a ver el tema de las derivadas, que es una de las ideas más importantes del cálculo.'),
    seg(7, 'La derivada de una función en un punto mide qué tan rápido está cambiando esa función justo ahí.'),
    seg(15, 'Piensen en la velocidad de un coche: no es la velocidad promedio del viaje, sino lo que marca el velocímetro en este instante.'),
    seg(29, 'Para calcularla tomamos dos puntos muy cercanos, trazamos la recta que los une y vamos acercándolos cada vez más.'),
    seg(41, 'Esa recta se convierte en la tangente, y su pendiente es, precisamente, la derivada.'),
    seg(52, 'Veamos un ejemplo con una parábola, la función x al cuadrado.')
  ];
  var db = {
    ex1: { id: 'ex1', title: 'Clase de cálculo 3', createdAt: now - 3600e3, durationMs: 754000, language: 'es', model: 'base', words: 1842, segments: DEMO },
    ex2: { id: 'ex2', title: 'Entrevista con Marta', createdAt: now - 86400e3 * 1.2, durationMs: 2310000, language: 'es', model: 'small', words: 5120, segments: DEMO.slice(2) },
    ex3: { id: 'ex3', title: 'Tutorial de cocina', createdAt: now - 86400e3 * 9, durationMs: 305000, language: 'en', model: 'base', words: 640, segments: DEMO.slice(0, 3) }
  };
  var order = ['ex1', 'ex2', 'ex3'];

  function idle() {
    return { running: false, stage: 'idle', index: 0, count: 0, name: '', progress: 0, elapsedMs: 0, etaMs: -1, speed: 0, durationMs: 0, dlDone: 0, dlTotal: 0, tail: [], doneIds: [], errors: [], cancelled: false, modelId: '' };
  }
  var state = idle();
  var timer = null;

  function emit(type, data) { if (window.__native) window.__native.emit(type, JSON.stringify(data)); }
  function summary(t) {
    var text = t.segments.map(function (s) { return s.t; }).join(' ');
    return { id: t.id, title: t.title, createdAt: t.createdAt, durationMs: t.durationMs, language: t.language, model: t.model, words: t.words, preview: text.slice(0, 200) };
  }

  function simulate(name) {
    var tick = 0;
    var fast = window.__mockFast ? 4 : 1;
    state = idle();
    state.running = true; state.stage = 'loading'; state.index = 1; state.count = 1; state.name = name; state.progress = -1; state.modelId = 'base'; state.durationMs = 754000;
    emit('state', state);
    clearInterval(timer);
    timer = setInterval(function () {
      tick++;
      if (state.cancelled) { finish(false); return; }
      if (tick < 4) return;
      var p = Math.min(1, (tick - 3) / (36 / fast));
      state.stage = 'transcribing';
      state.progress = p;
      state.elapsedMs = (tick - 3) * 250;
      state.speed = 2.4;
      state.etaMs = p > 0.05 ? Math.round(state.elapsedMs * (1 - p) / p) * 20 : -1;
      state.tail = DEMO.slice(0, Math.min(DEMO.length, Math.floor(p * DEMO.length) + 1)).slice(-3).map(function (s) { return s.t; });
      emit('state', state);
      if (p >= 1) finish(true);
    }, 250);
  }
  function finish(ok) {
    clearInterval(timer);
    if (ok) {
      var id = 'n' + Date.now().toString(36);
      db[id] = { id: id, title: 'video_de_ejemplo', createdAt: Date.now(), durationMs: 754000, language: 'es', model: 'base', words: 1842, segments: DEMO };
      order.unshift(id);
      state.doneIds = [id];
    }
    state.running = false; state.stage = 'idle';
    emit('state', state);
  }

  window.Native = {
    getState: function () { return JSON.stringify(state); },
    getSettings: function () { return JSON.stringify(settings); },
    setSettings: function (j) { settings = JSON.parse(j); },
    getModels: function () { return JSON.stringify(Object.keys(models).map(function (k) { return { id: k, installed: models[k], bytes: 0 }; })); },
    listTranscripts: function () { return JSON.stringify(order.map(function (id) { return summary(db[id]); })); },
    getTranscript: function (id) { return db[id] ? JSON.stringify(db[id]) : ''; },
    deleteTranscript: function (id) { delete db[id]; order = order.filter(function (x) { return x !== id; }); },
    renameTranscript: function (id, t) { if (db[id]) db[id].title = t; },
    pickFiles: function () { simulate('video_de_ejemplo.mp4'); },
    downloadModel: function (id) { models[id] = true; },
    deleteModel: function (id) { if (state.running) return false; models[id] = false; return true; },
    cancel: function () { state.cancelled = true; emit('state', state); },
    copyText: function (t) { try { navigator.clipboard.writeText(t); } catch (e) { /* sin portapapeles */ } window.__lastCopied = t; return true; },
    shareText: function (title, t) { window.__lastShared = [title, t]; },
    saveFile: function (name, mime, t) { window.__lastSaved = [name, mime, t]; },
    systemDark: function () { return !!(window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches); },
    setBars: function () {},
    haptic: function () {},
    appVersion: function () { return '1.0 (vista previa)'; }
  };
})();
