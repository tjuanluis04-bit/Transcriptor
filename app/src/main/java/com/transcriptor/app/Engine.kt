package com.transcriptor.app

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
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

/** Un archivo abierto (se mantiene el descriptor para no depender de permisos temporales). */
class Job(val name: String, private val pfd: ParcelFileDescriptor) {
    val fd: FileDescriptor get() = pfd.fileDescriptor

    fun close() {
        try {
            pfd.close()
        } catch (e: Exception) {
            // ya estaba cerrado
        }
    }
}

/** Trabajo pendiente: transcribir un archivo, o solo descargar el modelo si [job] es null. */
class Task(val job: Job?, val modelId: String, val lang: String)

data class EngineState(
    val running: Boolean = false,
    val stage: String = "idle",          // idle | loading | download | transcribing
    val index: Int = 0,
    val count: Int = 0,
    val name: String = "",
    val progress: Float = 0f,            // 0..1, o -1 si no se puede calcular
    val elapsedMs: Long = 0L,
    val etaMs: Long = -1L,
    val speed: Float = 0f,               // veces el tiempo real
    val durationMs: Long = 0L,
    val dlDone: Long = 0L,
    val dlTotal: Long = 0L,
    val tail: List<String> = emptyList(),
    val doneIds: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
    val cancelled: Boolean = false,
    val modelId: String = ""
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("running", running)
        o.put("stage", stage)
        o.put("index", index)
        o.put("count", count)
        o.put("name", name)
        o.put("progress", progress.toDouble())
        o.put("elapsedMs", elapsedMs)
        o.put("etaMs", etaMs)
        o.put("speed", speed.toDouble())
        o.put("durationMs", durationMs)
        o.put("dlDone", dlDone)
        o.put("dlTotal", dlTotal)
        o.put("tail", JSONArray(tail))
        o.put("doneIds", JSONArray(doneIds))
        o.put("errors", JSONArray(errors))
        o.put("cancelled", cancelled)
        o.put("modelId", modelId)
        return o.toString()
    }
}

/**
 * Cola de trabajos + estado compartido. Un único hilo trabajador (lanzado desde el servicio en
 * primer plano) descarga el modelo si hace falta, decodifica el audio y se lo pasa a Whisper en
 * bloques de ~30 s cortados en los silencios.
 */
object Engine {
    private val lock = Any()
    private val queue = ArrayList<Task>()
    private val listeners = CopyOnWriteArrayList<(EngineState) -> Unit>()

    @Volatile
    var state: EngineState = EngineState()
        private set

    @Volatile
    private var cancelFlag = false
    private var loopRunning = false
    private var runActive = false
    private var runTotal = 0
    private var runFinished = 0
    private val doneIds = ArrayList<String>()
    private val errors = ArrayList<String>()
    private var lastPublish = 0L
    private var model: WhisperModel? = null

    fun addListener(l: (EngineState) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (EngineState) -> Unit) {
        listeners.remove(l)
    }

    fun isBusy(): Boolean = synchronized(lock) { loopRunning || runActive }

    // ---------------------------------------------------------------- API para la interfaz

    fun enqueue(tasks: List<Task>) {
        if (tasks.isEmpty()) return
        synchronized(lock) {
            if (!runActive) {
                runActive = true
                cancelFlag = false
                runTotal = 0
                runFinished = 0
                doneIds.clear()
                errors.clear()
                state = EngineState(running = true, stage = "loading", progress = -1f)
            }
            runTotal += tasks.size
            queue.addAll(tasks)
        }
        update(true) {
            it.copy(
                running = true,
                count = runTotal,
                index = if (it.index == 0) 1 else it.index,
                name = if (it.name.isEmpty()) (tasks[0].job?.name ?: "Modelo de voz") else it.name,
                modelId = if (it.modelId.isEmpty()) tasks[0].modelId else it.modelId
            )
        }
    }

    fun cancel() {
        cancelFlag = true
        try {
            WhisperJni.setAbort(true)
        } catch (e: Throwable) {
            // la librería nativa no está cargada: no hay nada que abortar
        }
        update(true) { it.copy(cancelled = true) }
    }

    /** Borra un modelo descargado. Devuelve false si el motor está ocupado. */
    fun deleteModel(ctx: Context, id: String): Boolean {
        synchronized(lock) {
            if (loopRunning || runActive) return false
            val cur = model
            if (cur != null && cur.modelId == id) {
                cur.close()
                model = null
            }
        }
        Models.delete(ctx, Models.byId(id))
        return true
    }

    /** Lo llama el servicio. Devuelve false si no hay nada que hacer. */
    fun startLoop(ctx: Context, onFinished: () -> Unit): Boolean {
        synchronized(lock) {
            if (loopRunning) return true
            if (queue.isEmpty()) return false
            loopRunning = true
        }
        val app = ctx.applicationContext
        Thread({
            try {
                loop(app)
            } finally {
                onFinished()
            }
        }, "transcriptor-worker").start()
        return true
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

    private fun addError(msg: String) {
        synchronized(lock) { errors.add(msg) }
        update(true) { it.copy(errors = ArrayList(errors)) }
    }

    // ---------------------------------------------------------------- bucle principal

    private fun loop(ctx: Context) {
        try {
            WhisperJni.setAbort(false)
        } catch (e: Throwable) {
            // se reportará al cargar el modelo
        }
        while (true) {
            val task: Task = synchronized(lock) {
                if (cancelFlag || queue.isEmpty()) {
                    for (t in queue) t.job?.close()
                    queue.clear()
                    model?.close()
                    model = null
                    loopRunning = false
                    runActive = false
                    state = state.copy(running = false, stage = "idle", progress = 0f, tail = emptyList())
                    null
                } else {
                    queue.removeAt(0)
                }
            } ?: break
            runOne(ctx, task)
        }
        for (l in listeners) l(state)
    }

    private fun runOne(ctx: Context, t: Task) {
        val job = t.job
        val m = Models.byId(t.modelId)
        val label = job?.name ?: "Modelo de voz"
        update(true) {
            it.copy(
                running = true, stage = "loading", index = runFinished + 1, count = runTotal, name = label,
                progress = -1f, elapsedMs = 0L, etaMs = -1L, speed = 0f, durationMs = 0L,
                tail = emptyList(), modelId = m.id
            )
        }
        try {
            if (!Models.isInstalled(ctx, m)) {
                update(true) { it.copy(stage = "download", dlDone = 0L, dlTotal = m.approxBytes, progress = 0f) }
                Models.download(ctx, m, { cancelFlag }) { done, total ->
                    update {
                        it.copy(dlDone = done, dlTotal = total, progress = if (total > 0L) done.toFloat() / total else 0f)
                    }
                }
            }
            if (job != null) {
                update(true) { it.copy(stage = "loading", progress = -1f) }
                val wm = loadModel(ctx, m)
                transcribeJob(ctx, wm, m, job, t.lang)
            }
        } catch (e: JobCancelled) {
            // cancelado por la persona: no es un error
        } catch (e: Throwable) {
            addError(friendly(e, label))
        } finally {
            job?.close()
            synchronized(lock) { runFinished++ }
        }
    }

    private fun friendly(e: Throwable, label: String): String = when (e) {
        is NoAudioException -> e.message ?: "Este archivo no tiene audio"
        is UnknownHostException, is ConnectException, is SocketTimeoutException ->
            "Sin conexión. El modelo de voz se descarga una sola vez y necesita internet."
        is IOException -> "No pude leer «$label»: ${e.message ?: "error de lectura"}"
        is UnsatisfiedLinkError, is ExceptionInInitializerError, is NoClassDefFoundError ->
            "No se pudo cargar el motor de voz en este teléfono."
        is OutOfMemoryError -> "Falta memoria. Prueba con la calidad «Rápida»."
        else -> "No se pudo transcribir «$label»: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun loadModel(ctx: Context, m: Models.Model): WhisperModel {
        val cur = model
        if (cur != null && cur.modelId == m.id) return cur
        cur?.close()
        model = null
        val file = Models.file(ctx, m)
        val loaded = WhisperModel.load(file.path, m.id)
        if (loaded == null) {
            if (file.length() < m.approxBytes * 0.9) Models.delete(ctx, m) // descarga dañada
            throw IllegalStateException(
                "No se pudo cargar el modelo de voz. Si el problema continúa, elige una calidad menor o libera memoria."
            )
        }
        model = loaded
        return loaded
    }

    private fun transcribeJob(ctx: Context, wm: WhisperModel, m: Models.Model, job: Job, langPref: String) {
        val decoder = AudioDecoder(job.fd)
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val pipe = Pipeline(wm, langPref, threads) { cancelFlag }
        val startedAt = SystemClock.elapsedRealtime()
        pipe.onChunkDone = { report(pipe, decoder, startedAt, true) }

        update(true) { it.copy(stage = "transcribing", progress = -1f) }
        decoder.decode({ cancelFlag }) { pcm, n, _ ->
            pipe.feed(pcm, n)
            report(pipe, decoder, startedAt, false)
        }
        pipe.finish()
        if (cancelFlag) throw JobCancelled()
        if (pipe.segments.isEmpty()) throw NoAudioException("No encontré voz en «${job.name}»")

        val transcript = Transcript(
            id = Store.newId(),
            title = job.name.substringBeforeLast('.', job.name),
            createdAt = System.currentTimeMillis(),
            durationMs = pipe.totalSamples * 1000L / SAMPLE_RATE,
            language = pipe.detected,
            model = m.id,
            segments = pipe.segments
        )
        Store.save(ctx, transcript)
        synchronized(lock) { doneIds.add(transcript.id) }
        update(true) { it.copy(progress = 1f, doneIds = ArrayList(doneIds)) }
    }

    private fun report(p: Pipeline, d: AudioDecoder, startedAt: Long, force: Boolean) {
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        val durMs = if (d.durationUs > 0L) d.durationUs / 1000L else 0L
        val decodedMs = p.totalSamples * 1000L / SAMPLE_RATE
        val doneMs = p.doneSamples * 1000L / SAMPLE_RATE
        // Clips cortos (una sola ventana) o sin duración conocida: progreso indeterminado.
        val progress = if (durMs > 35_000L) (decodedMs.toFloat() / durMs).coerceIn(0f, 0.99f) else -1f
        var eta = -1L
        var speed = 0f
        if (doneMs >= 20_000L && elapsed > 0L) {
            speed = doneMs.toFloat() / elapsed
            if (durMs > doneMs) eta = (durMs - doneMs) * elapsed / doneMs
        }
        val tail = p.tail()
        update(force) {
            it.copy(progress = progress, elapsedMs = elapsed, etaMs = eta, speed = speed, durationMs = durMs, tail = tail)
        }
    }

    // ---------------------------------------------------------------- pipeline

    private class Pipeline(
        private val wm: WhisperModel,
        langPref: String,
        private val threads: Int,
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

        fun tail(): List<String> {
            val from = maxOf(0, segments.size - 3)
            val out = ArrayList<String>(3)
            for (i in from until segments.size) out.add(segments[i].text)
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
            val rms = sqrt(sum / cut)
            if (rms >= SILENCE_RMS) {
                val res = wm.transcribe(floats, lang, threads)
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
}
