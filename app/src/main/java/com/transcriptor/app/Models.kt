package com.transcriptor.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Modelos de voz (Whisper cuantizado) que la app puede descargar una sola vez. */
object Models {

    class Model(val id: String, val fileName: String, val approxBytes: Long) {
        val url: String get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$fileName"
    }

    val all: List<Model> = listOf(
        Model("tiny", "ggml-tiny-q5_1.bin", 32_200_000L),
        Model("base", "ggml-base-q5_1.bin", 59_700_000L),
        Model("small", "ggml-small-q5_1.bin", 190_000_000L)
    )

    fun byId(id: String): Model = all.firstOrNull { it.id == id } ?: all[1]

    private fun dir(ctx: Context): File = File(ctx.filesDir, "models").also { it.mkdirs() }

    fun file(ctx: Context, m: Model): File = File(dir(ctx), m.fileName)

    private fun partFile(ctx: Context, m: Model): File = File(dir(ctx), m.fileName + ".part")

    fun isInstalled(ctx: Context, m: Model): Boolean {
        val f = file(ctx, m)
        return f.exists() && f.length() > 1_000_000L
    }

    fun delete(ctx: Context, m: Model) {
        file(ctx, m).delete()
        partFile(ctx, m).delete()
    }

    fun toJson(ctx: Context): String {
        val arr = JSONArray()
        for (m in all) {
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("installed", isInstalled(ctx, m))
                    .put("bytes", m.approxBytes)
            )
        }
        return arr.toString()
    }

    /**
     * Descarga el modelo (con reanudación si quedó a medias). Lanza [JobCancelled] si se cancela;
     * el archivo parcial se conserva para continuar después.
     */
    fun download(ctx: Context, m: Model, isCancelled: () -> Boolean, onProgress: (done: Long, total: Long) -> Unit) {
        val target = file(ctx, m)
        val part = partFile(ctx, m)
        var existing = if (part.exists()) part.length() else 0L

        var url = URL(m.url)
        var hops = 0
        var conn: HttpURLConnection
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "Transcriptor-Android/1.0")
            if (existing > 0L) conn.setRequestProperty("Range", "bytes=$existing-")
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IOException("Redirección inválida")
                conn.disconnect()
                hops++
                if (hops > 8) throw IOException("Demasiadas redirecciones")
                url = URL(url, loc)
                continue
            }
            break
        }

        try {
            val code = conn.responseCode
            if (code == 416) {
                // El archivo parcial no coincide con el del servidor: empezar de cero.
                part.delete()
                throw IOException("La descarga se reiniciará; vuelve a intentarlo")
            }
            if (code != 200 && code != 206) throw IOException("El servidor respondió con el código $code")

            val append = code == 206
            if (!append) existing = 0L
            val remaining = conn.contentLengthLong
            val total = if (remaining > 0L) existing + remaining else m.approxBytes

            var done = existing
            var lastReport = 0L
            val buffer = ByteArray(64 * 1024)
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    while (true) {
                        if (isCancelled()) throw JobCancelled()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 250L) {
                            lastReport = now
                            onProgress(done, total)
                        }
                    }
                }
            }
            onProgress(done, total)
            if (remaining > 0L && part.length() != existing + remaining) {
                throw IOException("La descarga quedó incompleta; vuelve a intentarlo")
            }
            target.delete()
            if (!part.renameTo(target)) throw IOException("No se pudo guardar el modelo")
        } finally {
            conn.disconnect()
        }
    }
}
