package com.transcriptor.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Un fragmento de texto con su tiempo (milisegundos desde el inicio del video). */
class Segment(val startMs: Long, val endMs: Long, val text: String)

class Transcript(
    val id: String,
    var title: String,
    val createdAt: Long,
    val durationMs: Long,
    val language: String,
    val model: String,
    val segments: List<Segment>,
    val fileName: String = "",       // ruta relativa dentro de la carpeta, o nombre del archivo
    val sourceUri: String = "",
    val mime: String = "",
    val size: Long = 0L,
    val folderId: String = "",
    val folderName: String = "",
    val thumb: Boolean = false
) {
    private fun wordCount(): Int {
        var words = 0
        for (s in segments) {
            var inWord = false
            for (ch in s.text) {
                if (ch.isWhitespace()) {
                    inWord = false
                } else if (!inWord) {
                    inWord = true
                    words++
                }
            }
        }
        return words
    }

    private fun preview(): String {
        val sb = StringBuilder()
        for (s in segments) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(s.text.trim())
            if (sb.length >= 200) break
        }
        return if (sb.length > 200) sb.substring(0, 200) else sb.toString()
    }

    private fun base(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("createdAt", createdAt)
        .put("durationMs", durationMs)
        .put("language", language)
        .put("model", model)
        .put("words", wordCount())
        .put("fileName", fileName)
        .put("mime", mime)
        .put("folderId", folderId)
        .put("folderName", folderName)
        .put("thumb", thumb)
        .put("hasSource", sourceUri.isNotEmpty())

    /** Versión corta para la lista de inicio. */
    fun summaryJson(): JSONObject = base().put("preview", preview())

    /** Versión completa (guardada en disco y enviada a la pantalla de resultado). */
    fun fullJson(): JSONObject {
        val arr = JSONArray()
        for (s in segments) {
            arr.put(JSONObject().put("a", s.startMs).put("b", s.endMs).put("t", s.text))
        }
        return base().put("sourceUri", sourceUri).put("size", size).put("segments", arr)
    }

    /** Texto en párrafos (mismas reglas que la pantalla). */
    fun plainText(): String {
        val out = StringBuilder()
        val paragraph = StringBuilder()
        var previousEnd = 0L
        for (s in segments) {
            val t = s.text.trim()
            if (t.isEmpty()) continue
            val pause = s.startMs - previousEnd
            val longEnough = paragraph.length > 700 && paragraph.last() in ".!?…"
            if (paragraph.isNotEmpty() && ((pause > 1500 && paragraph.length > 180) || longEnough)) {
                out.append(paragraph).append("\n\n")
                paragraph.setLength(0)
            }
            if (paragraph.isNotEmpty()) paragraph.append(' ')
            paragraph.append(t)
            previousEnd = s.endMs
        }
        out.append(paragraph)
        return out.toString().trim()
    }

    companion object {
        fun fromJson(o: JSONObject): Transcript {
            val arr = o.optJSONArray("segments") ?: JSONArray()
            val list = ArrayList<Segment>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.getJSONObject(i)
                list.add(Segment(s.optLong("a"), s.optLong("b"), s.optString("t")))
            }
            return Transcript(
                id = o.getString("id"),
                title = o.optString("title", "Sin título"),
                createdAt = o.optLong("createdAt"),
                durationMs = o.optLong("durationMs"),
                language = o.optString("language", ""),
                model = o.optString("model", ""),
                segments = list,
                fileName = o.optString("fileName", ""),
                sourceUri = o.optString("sourceUri", ""),
                mime = o.optString("mime", ""),
                size = o.optLong("size"),
                folderId = o.optString("folderId", ""),
                folderName = o.optString("folderName", ""),
                thumb = o.optBoolean("thumb")
            )
        }
    }
}

/** Guarda cada transcripción como un archivo JSON dentro del almacenamiento privado de la app. */
object Store {
    private val safeId = Regex("^[A-Za-z0-9_-]{1,64}$")

    private fun dir(ctx: Context): File = File(ctx.filesDir, "transcripts").also { it.mkdirs() }

    private fun fileFor(ctx: Context, id: String): File? =
        if (safeId.matches(id)) File(dir(ctx), "$id.json") else null

    fun newId(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(20)

    fun save(ctx: Context, t: Transcript) {
        val f = fileFor(ctx, t.id) ?: return
        val tmp = File(f.path + ".tmp")
        tmp.writeText(t.fullJson().toString(), Charsets.UTF_8)
        f.delete()
        tmp.renameTo(f)
    }

    fun load(ctx: Context, id: String): Transcript? {
        val f = fileFor(ctx, id) ?: return null
        if (!f.exists()) return null
        return try {
            Transcript.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
        } catch (e: Exception) {
            null
        }
    }

    fun list(ctx: Context): List<Transcript> {
        val files = dir(ctx).listFiles { f -> f.name.endsWith(".json") } ?: return emptyList()
        val out = ArrayList<Transcript>(files.size)
        for (f in files) {
            try {
                out.add(Transcript.fromJson(JSONObject(f.readText(Charsets.UTF_8))))
            } catch (e: Exception) {
                // archivo dañado: se ignora
            }
        }
        out.sortByDescending { it.createdAt }
        return out
    }

    fun exists(ctx: Context, id: String): Boolean = fileFor(ctx, id)?.exists() == true

    fun delete(ctx: Context, id: String) {
        fileFor(ctx, id)?.delete()
        if (safeId.matches(id)) Thumbs.delete(ctx, id)
    }

    /** Claves de lo ya transcrito, para no repetir al volver a procesar una carpeta. */
    fun sourceKeys(ctx: Context): Set<String> {
        val keys = HashSet<String>()
        for (t in list(ctx)) {
            if (t.sourceUri.isNotEmpty()) keys.add(t.sourceUri)
            if (t.size > 0) keys.add("${t.fileName.substringAfterLast('/')}|${t.size}")
        }
        return keys
    }

    fun folderItems(ctx: Context, folderId: String): List<Transcript> =
        list(ctx).filter { it.folderId == folderId }.sortedWith { a, b -> Saf.naturalCompare(a.fileName, b.fileName) }

    /** Todos los textos de una carpeta, con el nombre de cada video como encabezado. */
    fun folderText(ctx: Context, folderId: String): String =
        folderItems(ctx, folderId).joinToString("\n\n\n") { "${it.title}\n\n${it.plainText()}" }

    fun rename(ctx: Context, id: String, title: String) {
        val t = load(ctx, id) ?: return
        t.title = title.trim().ifEmpty { t.title }
        save(ctx, t)
    }
}
