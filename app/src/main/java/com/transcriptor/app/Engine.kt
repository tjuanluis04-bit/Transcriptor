package com.transcriptor.app

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileDescriptor
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.sqrt

private const val SAMPLE_RATE = 16_000
private const val CHUNK = SAMPLE_RATE * 30      // Whisper trabaja en ventanas de 30 s
private const val SILENCE_RMS = 0.0025          // por debajo de esto el bloque se considera silencio

/** Operación con modelos (download | import | export | move) que corre en el mismo hilo de trabajo. */
class ModelTask(val kind: String, val modelId: String = "", val uri: Uri? = null)

data class EngineState(
    val running: Boolean = false,
    val paused: Boolean = false,
    val stage: String = "idle",          // idle | loading | download | copy | transcribing
    val name: String = "",
    val itemId: String = "",
    val thumb: String = "",              // id de la miniatura del video actual
    val folderName: String = "",
    val index: Int = 0,
    val count: Int = 0,
    val queueDone: Int = 0,
    val failed: Int = 0,
    val progress: Float = 0f,            // 0..1, o -1 si no se puede calcular
    val elapsedMs: Long = 0L,
    val etaMs: Long = -1L,
    val totalEtaMs: Long = -1L,          // todo lo que queda en la cola
    val speed: Float = 0f,
    val durationMs: Long = 0L,
    val doneMs: Long = 0L,
    val dlDone: Long = 0L,
    val dlTotal: Long = 0L,
    val note: String = "",
    val tail: List<String> = emptyList(),
    val doneIds: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
    val cancelled: Boolean = false
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("running", running).put("paused", paused).put("stage", stage).put("name", name)
        o.put("itemId", itemId).put("thumb", thumb).put("folderName", folderName)
        o.put("index", index).put("count", count).put("queueDone", queueDone).put("failed", failed)
        o.put("progress", progress.toDouble()).put("elapsedMs", elapsedMs).put("etaMs", etaMs)
        o.put("totalEtaMs", totalEtaMs).put("speed", speed.toDouble()).put("durationMs", durationMs)
        o.put("doneMs", doneMs).put("dlDone", dlDone).put("dlTotal", dlTotal).put("note", note)
        o.put("tail", JSONArray(tail)).put("doneIds", JSONArray(doneIds)).put("errors", JSONArray(errors))
        o.put("cancelled", cancelled)
        return o.toString()
    }
}

/**
 * Motor de transcripción. Un único hilo (lanzado desde el servicio en primer plano) procesa la cola
 * persistente video por video, guardando puntos de control para poder continuar tras una interrupción.
 */
object Engine {
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(EngineState) -> Unit>()
    private val eventListeners = CopyOnWriteArrayList<(String, String) -> Unit>()
    private val modelTasks = ArrayList<ModelTask>()
    private val sharedFds = HashMap<String, ParcelFileDescriptor>() // archivos compartidos sin permiso permanente

    @Volatile
    var state: EngineState = EngineState()
        private set

    @Volatile
    private var signal = ""             // "" | pause | skip | cancel

    @Volatile
    var currentId = ""
        private set

    private var loopRunning = false
    private var lastPublish = 0L
    private var lastReport = 0L
    private val doneIds = ArrayList<String>()
    private val errors = ArrayList<String>()
    private var model: WhisperModel? = null

    fun addListener(l: (EngineState) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (EngineState) -> Unit) {
        listeners.remove(l)
    }

    fun addEventListener(l: (String, String) -> Unit) {
        eventListeners.add(l)
    }

    fun removeEventListener(l: (String, String) -> Unit) {
        eventListeners.remove(l)
    }

    fun isBusy(): Boolean = synchronized(lock) { loopRunning }

    fun hasWork(ctx: Context): Boolean =
        synchronized(lock) { modelTasks.isNotEmpty() } || (!QueueStore.isPaused(ctx) && QueueStore.hasPending(ctx))

    // ---------------------------------------------------------------- API para la interfaz

    fun enqueue(ctx: Context, items: List<Item>, shared: Map<String, ParcelFileDescriptor> = emptyMap()) {
        if (items.isEmpty()) return
        synchronized(lock) { sharedFds.putAll(shared) }
        QueueStore.add(ctx, items)
        update(true) {
            it.copy(
                running = true, paused = false, cancelled = false,
                stage = if (it.running) it.stage else "loading",
                name = if (it.running) it.name else items[0].name
            )
        }
        refreshCounts(ctx)
    }

    fun addModelTask(task: ModelTask) {
        synchronized(lock) { modelTasks.add(task) }
        update(true) {
            it.copy(running = true, cancelled = false, stage = if (it.running) it.stage else "loading")
        }
    }

    fun pause(ctx: Context) {
        QueueStore.setPaused(ctx, true)
        if (isBusy()) abort("pause")
        update(true) { it.copy(paused = true) }
    }

    fun resume(ctx: Context) {
        QueueStore.setPaused(ctx, false)
        update(true) { it.copy(paused = false) }
    }

    fun cancelAll(ctx: Context) {
        synchronized(lock) { modelTasks.clear() }
        val removed = QueueStore.removePending(ctx)
        if (isBusy()) abort("cancel")
        for (item in removed) if (item.id != currentId) discard(ctx, item)
        update(true) { it.copy(cancelled = true, paused = false) }
        refreshCounts(ctx)
    }

    fun skip(ctx: Context, id: String) {
        if (id == currentId) {
            abort("skip")
            return
        }
        val item = QueueStore.get(ctx, id) ?: return
        QueueStore.remove(ctx, id)
        discard(ctx, item)
        refreshCounts(ctx)
    }

    fun retryFailed(ctx: Context) {
        QueueStore.retryErrors(ctx)
        refreshCounts(ctx)
    }

    fun clearFinished(ctx: Context) {
        QueueStore.clearFinished(ctx)
        refreshCounts(ctx)
    }

    /** Borra un modelo. Devuelve false si el motor está ocupado. */
    fun deleteModel(ctx: Context, id: String): Boolean {
        synchronized(lock) {
            if (loopRunning) return false
            model?.close()
            model = null
        }
        val m = Models.find(ctx, id) ?: return true
        Models.delete(ctx, m)
        return true
    }

    /** Lo llama el servicio. Devuelve false si no hay nada que hacer. */
    fun startLoop(ctx: Context, onFinished: () -> Unit): Boolean {
        val app = ctx.applicationContext
        synchronized(lock) { if (loopRunning) return true }
        if (!hasWork(app)) return false
        synchronized(lock) {
            if (loopRunning) return true
            loopRunning = true
            doneIds.clear()
            errors.clear()
        }
        Thread({
            try {
                loop(app)
            } finally {
                onFinished()
            }
        }, "transcriptor-worker").start()
        return true
    }

    // ---------------------------------------------------------------- bucle principal

    private fun loop(ctx: Context) {
        while (true) {
            var task: ModelTask? = null
            var item: Item? = null
            synchronized(lock) {
                signal = ""
                if (modelTasks.isNotEmpty()) {
                    task = modelTasks.removeAt(0)
                } else if (!QueueStore.isPaused(ctx)) {
                    item = QueueStore.nextPending(ctx)
                }
                if (task == null && item == null) {
                    model?.close()
                    model = null
                    loopRunning = false
                }
            }
            val t = task
            val i = item
            try {
                if (t != null) runModelTask(ctx, t) else if (i != null) runItem(ctx, i) else break
            } catch (e: Throwable) {
                addError(friendly(e, i?.title ?: "Transcriptor"))
            }
        }
        update(true) {
            it.copy(running = false, stage = "idle", progress = 0f, tail = emptyList(), note = "", paused = QueueStore.isPaused(ctx))
        }
    }

    private fun resetAbort() {
        try {
            WhisperJni.setAbort(false)
        } catch (e: Throwable) {
            // se informará al cargar el modelo
        }
    }

    private fun abort(reason: String) {
        signal = reason
        try {
            WhisperJni.setAbort(true)
        } catch (e: Throwable) {
            // la librería no está cargada: no hay inferencia que abortar
        }
    }

    private fun runModelTask(ctx: Context, task: ModelTask) {
        resetAbort()
        val cancelled = { signal.isNotEmpty() }
        update(true) {
            it.copy(
                running = true, stage = "copy", itemId = "", thumb = "", folderName = "", name = "Modelos de voz",
                progress = -1f, etaMs = -1L, totalEtaMs = -1L, speed = 0f, tail = emptyList(), note = ""
            )
        }
        try {
            when (task.kind) {
                "download" -> {
                    val m = Models.find(ctx, task.modelId) ?: return
                    if (Models.locate(ctx, m) == null) {
                        downloadModel(ctx, m)
                        toast("Modelo descargado")
                    }
                }
                "import" -> {
                    val source = task.uri ?: return
                    update(true) { it.copy(name = "Importando modelo") }
                    val file = Models.import(ctx, source, cancelled) { done, total -> progress(done, total) }
                    toast("Modelo importado: $file")
                }
                "export" -> {
                    val m = Models.find(ctx, task.modelId) ?: return
                    val dest = task.uri ?: return
                    update(true) { it.copy(name = "Guardando copia de ${m.fileName}") }
                    Models.export(ctx, m, dest, cancelled) { done, total -> progress(done, total) }
                    toast("Copia del modelo guardada")
                }
                "move" -> {
                    update(true) { it.copy(name = "Moviendo modelos a tu carpeta") }
                    Models.moveToFolder(ctx, cancelled) { done, total -> progress(done, total) }
                    toast("Tus modelos están ahora en «${Models.folderName(ctx)}»")
                }
            }
        } catch (e: JobCancelled) {
            toast("Operación cancelada")
        } catch (e: Throwable) {
            addError(friendly(e, "Modelo"))
        } finally {
            emit("models", "true")
        }
    }

    private fun progress(done: Long, total: Long) {
        update {
            it.copy(dlDone = done, dlTotal = total, progress = if (total > 0L) (done.toFloat() / total).coerceAtMost(1f) else -1f)
        }
    }

    private fun downloadModel(ctx: Context, m: Models.Model) {
        if (m.custom) throw IOException("El modelo importado ya no está en el teléfono")
        update(true) {
            it.copy(
                stage = "download", name = if (it.itemId.isEmpty()) m.fileName else it.name,
                dlDone = 0L, dlTotal = m.approxBytes, progress = 0f, note = ""
            )
        }
        Models.download(ctx, m, { signal.isNotEmpty() }, { done, total -> progress(done, total) }) { note ->
            update(true) { it.copy(note = note) }
        }
    }

    // ---------------------------------------------------------------- un video de la cola

    private fun runItem(ctx: Context, item: Item) {
        resetAbort()
        currentId = item.id
        item.attempts++
        QueueStore.save(ctx)
        update(true) {
            it.copy(
                running = true, paused = false, stage = "loading", name = item.name, itemId = item.id,
                thumb = if (Thumbs.exists(ctx, item.transcriptId)) item.transcriptId else "",
                folderName = item.folderName, progress = -1f, elapsedMs = 0L, etaMs = -1L, totalEtaMs = -1L,
                speed = 0f, durationMs = item.durationMs, doneMs = 0L, tail = emptyList(), note = "", cancelled = false
            )
        }
        refreshCounts(ctx)
        try {
            if (item.attempts > 3) {
                throw IllegalStateException("Se interrumpió varias veces. Si usas un modelo muy grande, prueba uno más ligero.")
            }
            val m = Models.find(ctx, item.model) ?: throw IOException("El modelo elegido ya no está en el teléfono")
            if (Models.locate(ctx, m) == null) downloadModel(ctx, m)
            openSource(ctx, item).use { source ->
                if (!Thumbs.exists(ctx, item.transcriptId) && Thumbs.create(ctx, source.fileDescriptor, item.transcriptId)) {
                    update(true) { it.copy(thumb = item.transcriptId) }
                }
                update(true) { it.copy(stage = "loading", progress = -1f, note = "") }
                val wm = loadModel(ctx, m)
                transcribe(ctx, wm, item, source.fileDescriptor)
            }
            item.status = Item.DONE
            item.error = ""
            Checkpoints.delete(ctx, item.id)
            releaseShared(item.id)
            synchronized(lock) { doneIds.add(item.transcriptId) }
            update(true) { it.copy(progress = 1f, doneIds = ArrayList(doneIds)) }
        } catch (e: JobCancelled) {
            when (signal) {
                "pause" -> item.attempts = 0 // continuará desde el último punto de control
                "skip" -> {
                    QueueStore.remove(ctx, item.id)
                    discard(ctx, item)
                }
                "cancel" -> discard(ctx, item)
            }
        } catch (e: Throwable) {
            item.status = Item.ERROR
            item.error = friendly(e, item.title)
            releaseShared(item.id)
            addError(item.error)
        } finally {
            currentId = ""
            QueueStore.save(ctx)
            refreshCounts(ctx)
        }
    }

    private fun openSource(ctx: Context, item: Item): ParcelFileDescriptor {
        val shared = synchronized(lock) { sharedFds[item.id] }
        if (shared != null) return ParcelFileDescriptor.dup(shared.fileDescriptor)
        val opened = try {
            ctx.contentResolver.openFileDescriptor(Uri.parse(item.uri), "r")
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return opened ?: throw IOException("No encuentro el archivo. ¿Lo moviste o lo borraste?")
    }

    private fun releaseShared(id: String) {
        val fd = synchronized(lock) { sharedFds.remove(id) } ?: return
        try {
            fd.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
    }

    private fun discard(ctx: Context, item: Item) {
        Checkpoints.delete(ctx, item.id)
        if (!Store.exists(ctx, item.transcriptId)) Thumbs.delete(ctx, item.transcriptId)
        releaseShared(item.id)
    }

    private fun loadModel(ctx: Context, m: Models.Model): WhisperModel {
        val cur = model
        if (cur != null && cur.modelId == m.id) return cur
        cur?.close()
        model = null
        val loaded = WhisperModel.load(Models.open(ctx, m), m.id)
            ?: throw IllegalStateException("No se pudo cargar el modelo. Puede que falte memoria: elige uno más ligero.")
        model = loaded
        return loaded
    }

    private fun pendingDuration(ctx: Context, exceptId: String): Long {
        val pending = QueueStore.all(ctx).filter { it.status == Item.PENDING && it.id != exceptId }
        val known = pending.filter { it.durationMs > 0L }
        if (known.isEmpty()) return 0L
        val sum = known.sumOf { it.durationMs }
        return sum + (pending.size - known.size) * (sum / known.size)
    }

    private fun transcribe(ctx: Context, wm: WhisperModel, item: Item, fd: FileDescriptor) {
        val checkpoint = Checkpoints.load(ctx, item.id)
        val pipe = Pipeline(wm, item.lang, Device.threads(), item.beam) { signal.isNotEmpty() }
        if (checkpoint != null) pipe.restore(checkpoint)
        val decoder = AudioDecoder(fd)
        val startedAt = SystemClock.elapsedRealtime()
        val startMs = pipe.doneSamples * 1000L / SAMPLE_RATE
        val pendingMs = pendingDuration(ctx, item.id)
        pipe.onChunkDone = {
            Checkpoints.save(ctx, item.id, pipe.snapshot())
            if (item.attempts != 0) {
                item.attempts = 0 // hay avance: un reinicio posterior no cuenta como fallo
                QueueStore.save(ctx)
            }
            report(item, pipe, decoder, startedAt, startMs, pendingMs, true)
        }
        update(true) { it.copy(stage = "transcribing", progress = -1f, doneMs = startMs) }
        decoder.decode(startMs * 1000L, { signal.isNotEmpty() }) { pcm, n, _ ->
            pipe.feed(pcm, n)
            report(item, pipe, decoder, startedAt, startMs, pendingMs, false)
        }
        pipe.finish()
        if (signal.isNotEmpty()) throw JobCancelled()
        if (pipe.segments.isEmpty()) throw NoAudioException("No encontré voz en «${item.title}»")

        val transcript = Transcript(
            id = item.transcriptId,
            title = item.title,
            createdAt = System.currentTimeMillis(),
            durationMs = pipe.totalSamples * 1000L / SAMPLE_RATE,
            language = pipe.detected,
            model = item.model,
            segments = pipe.segments,
            fileName = item.name,
            sourceUri = item.uri,
            mime = item.mime,
            size = item.size,
            folderId = item.folderId,
            folderName = item.folderName,
            thumb = Thumbs.exists(ctx, item.transcriptId)
        )
        Store.save(ctx, transcript)
        if (item.saveTxt && item.parentDoc.isNotEmpty()) writeTextBeside(ctx, item, transcript)
    }

    private fun writeTextBeside(ctx: Context, item: Item, t: Transcript) {
        try {
            val parent = Uri.parse(item.parentDoc)
            val parentId = DocumentsContract.getDocumentId(parent)
            val name = item.title + ".txt"
            val existing = Saf.children(ctx, parent, parentId).firstOrNull { it.name == name }
            val doc = if (existing != null) Saf.docUri(parent, existing.docId) else Saf.create(ctx, parent, parentId, "text/plain", name)
            ctx.contentResolver.openOutputStream(doc, "wt")?.use { it.write(t.plainText().toByteArray(Charsets.UTF_8)) }
        } catch (e: Exception) {
            addError("No pude guardar el .txt junto a «${item.title}»")
        }
    }

    private fun report(
        item: Item, p: Pipeline, d: AudioDecoder, startedAt: Long, startMs: Long, pendingMs: Long, force: Boolean
    ) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastReport < 300L) return
        lastReport = now
        val elapsed = now - startedAt
        val durMs = if (d.durationUs > 0L) d.durationUs / 1000L else item.durationMs
        val decodedMs = p.totalSamples * 1000L / SAMPLE_RATE
        val doneMs = p.doneSamples * 1000L / SAMPLE_RATE
        val processed = doneMs - startMs
        // Clips cortos (una sola ventana) o sin duración conocida: progreso indeterminado.
        val progress = if (durMs > 35_000L) (decodedMs.toFloat() / durMs).coerceIn(0f, 0.99f) else -1f
        var eta = -1L
        var total = -1L
        var speed = 0f
        if (processed >= 20_000L && elapsed > 0L) {
            speed = processed.toFloat() / elapsed
            val left = maxOf(0L, durMs - doneMs)
            eta = (left / speed).toLong()
            if (pendingMs > 0L) total = ((left + pendingMs) / speed).toLong()
        }
        val tail = p.tail()
        update(force) {
            it.copy(
                progress = progress, elapsedMs = elapsed, etaMs = eta, totalEtaMs = total, speed = speed,
                durationMs = durMs, doneMs = doneMs, tail = tail
            )
        }
    }

    // ---------------------------------------------------------------- estado

    private fun update(force: Boolean = false, block: (EngineState) -> EngineState) {
        var snapshot: EngineState? = null
        synchronized(lock) {
            state = block(state)
            val now = SystemClock.elapsedRealtime()
            if (force || now - lastPublish >= 250L) {
                lastPublish = now
                snapshot = state
            }
        }
        val s = snapshot ?: return
        for (l in listeners) l(s)
    }

    private fun refreshCounts(ctx: Context) {
        val all = QueueStore.all(ctx)
        val done = all.count { it.status == Item.DONE }
        val failed = all.count { it.status == Item.ERROR }
        update(true) {
            it.copy(count = all.size, queueDone = done, failed = failed, index = minOf(all.size, done + failed + 1))
        }
    }

    private fun emit(type: String, payload: String) {
        for (l in eventListeners) l(type, payload)
    }

    private fun toast(message: String) = emit("toast", JSONObject.quote(message))

    private fun addError(message: String) {
        synchronized(lock) { errors.add(message) }
        update(true) { it.copy(errors = ArrayList(errors)) }
    }

    private fun friendly(e: Throwable, label: String): String = when (e) {
        is NoAudioException -> e.message ?: "«$label» no tiene audio"
        is UnknownHostException, is ConnectException, is SocketTimeoutException ->
            "Sin conexión: el modelo se descarga una sola vez y necesita internet."
        is SecurityException -> "Android ya no permite leer «$label». Vuelve a elegir el archivo o la carpeta."
        is IOException -> "«$label»: ${e.message ?: "error de lectura"}"
        is UnsatisfiedLinkError, is ExceptionInInitializerError, is NoClassDefFoundError ->
            "No se pudo cargar el motor de voz en este teléfono."
        is OutOfMemoryError -> "Falta memoria. Prueba con un modelo más ligero."
        else -> "«$label»: ${e.message ?: e.javaClass.simpleName}"
    }

    // ---------------------------------------------------------------- audio -> texto

    private class Pipeline(
        private val wm: WhisperModel,
        langPref: String,
        private val threads: Int,
        private val beam: Int,
        private val isCancelled: () -> Boolean
    ) {
        val segments = ArrayList<Segment>()
        var detected: String = if (langPref == "auto") "" else langPref
        var totalSamples = 0L
        var doneSamples = 0L
        var onChunkDone: (() -> Unit)? = null

        private var lang: String = langPref
        private val buf = ShortArray(CHUNK)
        private var len = 0

        fun restore(c: Checkpoints.Data) {
            segments.clear()
            segments.addAll(c.segments)
            lang = c.lang
            detected = c.detected
            doneSamples = c.doneSamples
            totalSamples = c.doneSamples
            len = 0
        }

        fun snapshot() = Checkpoints.Data(doneSamples, lang, detected, segments)

        fun tail(): List<String> {
            val out = ArrayList<String>(3)
            for (i in maxOf(0, segments.size - 3) until segments.size) out.add(segments[i].text)
            return out
        }

        fun feed(pcm: ShortArray, n: Int) {
            var off = 0
            while (off < n) {
                val take = minOf(n - off, CHUNK - len)
                System.arraycopy(pcm, off, buf, len, take)
                len += take
                off += take
                totalSamples += take
                if (len >= CHUNK) runChunk(pickCut(len))
            }
        }

        fun finish() {
            if (len > 0) runChunk(len)
        }

        /** Corta en el instante más silencioso de los últimos 8 s para no partir palabras. */
        private fun pickCut(n: Int): Int {
            val frame = 320
            var best = n
            var bestEnergy = Long.MAX_VALUE
            var i = maxOf(0, n - SAMPLE_RATE * 8)
            while (i + frame <= n) {
                var e = 0L
                for (j in i until i + frame) {
                    val v = buf[j].toLong()
                    e += v * v
                }
                if (e < bestEnergy) {
                    bestEnergy = e
                    best = i + frame / 2
                }
                i += frame
            }
            return best.coerceIn(SAMPLE_RATE * 10, n)
        }

        private fun runChunk(cut: Int) {
            if (isCancelled()) throw JobCancelled()
            val startMs = doneSamples * 1000L / SAMPLE_RATE
            val chunkMs = cut * 1000L / SAMPLE_RATE
            // Whisper necesita al menos 1 s de audio: se rellena con ceros si el bloque es más corto.
            val floats = FloatArray(maxOf(cut, SAMPLE_RATE + 1600))
            var sum = 0.0
            for (i in 0 until cut) {
                val v = buf[i] / 32768f
                floats[i] = v
                sum += (v * v).toDouble()
            }
            if (sqrt(sum / cut) >= SILENCE_RMS) {
                val res = wm.transcribe(floats, lang, threads, beam)
                if (lang == "auto" && res.language.isNotEmpty()) {
                    lang = res.language // se fija el idioma detectado en el primer bloque con voz
                    detected = res.language
                }
                for (p in res.pieces) {
                    val text = cleanText(p.text) ?: continue
                    val prev = segments.lastOrNull()
                    if (prev != null && prev.text == text && text.length >= 12) continue
                    val a = startMs + p.startMs
                    val b = startMs + minOf(p.endMs, chunkMs)
                    segments.add(Segment(a, maxOf(a, b), text))
                }
            }
            System.arraycopy(buf, cut, buf, 0, len - cut)
            len -= cut
            doneSamples += cut
            onChunkDone?.invoke()
        }
    }
}

private val noiseTag = Regex("^[\\[(♪♫*].{0,40}[\\])♪♫*]$")
private val musicOnly = Regex("^[♪♫\\s.,\\-–—]*$")

/** Descarta etiquetas como [Música] y las frases "fantasma" típicas de Whisper en silencio. */
private fun cleanText(raw: String): String? {
    val t = raw.trim()
    if (t.isEmpty() || musicOnly.matches(t) || noiseTag.matches(t)) return null
    val low = t.lowercase()
    if (low.contains("amara.org") || low.contains("subtítulos realizados por") ||
        low.contains("subtitulos realizados por") || low.contains("subtitles by the")
    ) return null
    return t
}
