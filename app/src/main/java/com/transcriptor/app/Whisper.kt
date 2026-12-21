package com.transcriptor.app

/** Se lanza para abortar el trabajo en curso cuando la persona pulsa "Cancelar". */
class JobCancelled : RuntimeException("Cancelado")

/** Puente nativo hacia whisper.cpp (ver app/src/main/cpp/whisper_jni.cpp). */
object WhisperJni {
    init {
        System.loadLibrary("transcriptor")
    }

    @JvmStatic external fun load(path: String): Long
    @JvmStatic external fun release(ptr: Long)
    @JvmStatic external fun setAbort(value: Boolean)
    @JvmStatic external fun transcribe(ptr: Long, samples: FloatArray, nSamples: Int, lang: String, threads: Int): Int
    @JvmStatic external fun segmentText(ptr: Long, index: Int): ByteArray
    @JvmStatic external fun segmentStart(ptr: Long, index: Int): Long
    @JvmStatic external fun segmentEnd(ptr: Long, index: Int): Long
    @JvmStatic external fun language(ptr: Long): String
}

/** Un modelo de Whisper cargado en memoria. Úsalo siempre desde el mismo hilo. */
class WhisperModel private constructor(private var ptr: Long, val modelId: String) {

    class Piece(val startMs: Long, val endMs: Long, val text: String)
    class Result(val pieces: List<Piece>, val language: String)

    /** Transcribe hasta ~30 s de audio (16 kHz, mono, float -1..1). */
    fun transcribe(samples: FloatArray, lang: String, threads: Int): Result {
        check(ptr != 0L) { "El modelo ya fue liberado" }
        val rc = WhisperJni.transcribe(ptr, samples, samples.size, lang, threads)
        when {
            rc == -3 -> throw JobCancelled()
            rc < 0 -> throw IllegalStateException("Falló la transcripción (código $rc)")
        }
        val pieces = ArrayList<Piece>(rc)
        for (i in 0 until rc) {
            val text = String(WhisperJni.segmentText(ptr, i), Charsets.UTF_8)
            pieces.add(
                Piece(
                    WhisperJni.segmentStart(ptr, i) * 10L,
                    WhisperJni.segmentEnd(ptr, i) * 10L,
                    text
                )
            )
        }
        return Result(pieces, WhisperJni.language(ptr))
    }

    fun close() {
        if (ptr != 0L) {
            WhisperJni.release(ptr)
            ptr = 0L
        }
    }

    companion object {
        fun load(path: String, modelId: String): WhisperModel? {
            val p = WhisperJni.load(path)
            return if (p == 0L) null else WhisperModel(p, modelId)
        }
    }
}
