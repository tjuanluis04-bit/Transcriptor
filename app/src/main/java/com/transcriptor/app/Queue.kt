package com.transcriptor.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Un video pendiente de la cola. Se guarda en disco para poder continuar tras un reinicio. */
class Item(
    val id: String,
    val uri: String,
    val name: String,          // ruta relativa dentro de la carpeta, o nombre del archivo
    val mime: String,
    val size: Long,
    val folderId: String,
    val folderName: String,
    val parentDoc: String,     // carpeta que contiene el video (para guardar el .txt al lado)
    val saveTxt: Boolean,
    val model: String,
    val lang: String,
    val beam: Int,
    val transcriptId: String,
    var durationMs: Long = 0L,
    var status: String = PENDING,
    var attempts: Int = 0,
    var error: String = ""
) {
    val title: String get() = name.substringAfterLast('/').let { it.substringBeforeLast('.', it) }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("uri", uri).put("name", name).put("mime", mime).put("size", size)
        .put("folderId", folderId).put("folderName", folderName).put("parentDoc", parentDoc)
        .put("saveTxt", saveTxt).put("model", model).put("lang", lang).put("beam", beam)
        .put("transcriptId", transcriptId).put("durationMs", durationMs).put("status", status)
        .put("attempts", attempts).put("error", error)

    companion object {
        const val PENDING = "pending"
        const val DONE = "done"
        const val ERROR = "error"

        fun fromJson(o: JSONObject): Item = Item(
            id = o.getString("id"), uri = o.getString("uri"), name = o.optString("name", "video"),
            mime = o.optString("mime"), size = o.optLong("size"), folderId = o.optString("folderId"),
            folderName = o.optString("folderName"), parentDoc = o.optString("parentDoc"),
            saveTxt = o.optBoolean("saveTxt"), model = o.optString("model", "base"),
            lang = o.optString("lang", "auto"), beam = o.optInt("beam", 1),
            transcriptId = o.getString("transcriptId"), durationMs = o.optLong("durationMs"),
            status = o.optString("status", PENDING), attempts = o.optInt("attempts"), error = o.optString("error")
        )
    }
}

/** Cola persistente (queue.json). */
object QueueStore {
    private var items: ArrayList<Item>? = null
    private var pausedFlag = false

    private fun file(ctx: Context) = File(ctx.filesDir, "queue.json")

    private fun load(ctx: Context): ArrayList<Item> {
        items?.let { return it }
        val list = ArrayList<Item>()
        try {
            val f = file(ctx)
            if (f.exists()) {
                val o = JSONObject(f.readText())
                pausedFlag = o.optBoolean("paused")
                val arr = o.optJSONArray("items") ?: JSONArray()
                for (i in 0 until arr.length()) list.add(Item.fromJson(arr.getJSONObject(i)))
            }
        } catch (e: Exception) {
            // archivo dañado: se empieza con la cola vacía
        }
        items = list
        return list
    }

    @Synchronized
    fun save(ctx: Context) {
        val arr = JSONArray()
        for (i in load(ctx)) arr.put(i.toJson())
        val f = file(ctx)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(JSONObject().put("paused", pausedFlag).put("items", arr).toString())
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    @Synchronized
    fun all(ctx: Context): List<Item> = ArrayList(load(ctx))

    @Synchronized
    fun get(ctx: Context, id: String): Item? = load(ctx).firstOrNull { it.id == id }

    @Synchronized
    fun isPaused(ctx: Context): Boolean {
        load(ctx)
        return pausedFlag
    }

    @Synchronized
    fun setPaused(ctx: Context, value: Boolean) {
        load(ctx)
        pausedFlag = value
        save(ctx)
    }

    @Synchronized
    fun nextPending(ctx: Context): Item? = load(ctx).firstOrNull { it.status == Item.PENDING }

    fun hasPending(ctx: Context): Boolean = nextPending(ctx) != null

    @Synchronized
    fun add(ctx: Context, newItems: List<Item>) {
        val list = load(ctx)
        if (list.none { it.status == Item.PENDING }) list.clear() // empieza una tanda nueva
        list.addAll(newItems)
        pausedFlag = false
        save(ctx)
    }

    @Synchronized
    fun remove(ctx: Context, id: String) {
        if (load(ctx).removeAll { it.id == id }) save(ctx)
    }

    @Synchronized
    fun removePending(ctx: Context): List<Item> {
        val list = load(ctx)
        val pending = list.filter { it.status == Item.PENDING }
        list.removeAll { it.status == Item.PENDING }
        pausedFlag = false
        save(ctx)
        return pending
    }

    @Synchronized
    fun clearFinished(ctx: Context) {
        load(ctx).removeAll { it.status != Item.PENDING }
        save(ctx)
    }

    @Synchronized
    fun retryErrors(ctx: Context) {
        for (i in load(ctx)) if (i.status == Item.ERROR) {
            i.status = Item.PENDING
            i.attempts = 0
            i.error = ""
        }
        pausedFlag = false
        save(ctx)
    }

    fun toJson(ctx: Context, currentId: String): String {
        val arr = JSONArray()
        for (i in all(ctx)) {
            arr.put(
                JSONObject().put("id", i.id).put("name", i.name).put("folderName", i.folderName)
                    .put("status", if (i.id == currentId) "running" else i.status)
                    .put("error", i.error).put("durationMs", i.durationMs).put("transcriptId", i.transcriptId)
                    .put("folderId", i.folderId)
            )
        }
        return JSONObject().put("paused", isPaused(ctx)).put("items", arr).toString()
    }
}

/** Avance guardado de un video largo: si la app se cierra, continúa donde iba. */
object Checkpoints {
    class Data(val doneSamples: Long, val lang: String, val detected: String, val segments: List<Segment>)

    private fun file(ctx: Context, id: String): File =
        File(File(ctx.filesDir, "partial").also { it.mkdirs() }, "$id.json")

    fun load(ctx: Context, id: String): Data? {
        val f = file(ctx, id)
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            val arr = o.getJSONArray("segments")
            val segments = ArrayList<Segment>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.getJSONObject(i)
                segments.add(Segment(s.getLong("a"), s.getLong("b"), s.getString("t")))
            }
            Data(o.getLong("done"), o.getString("lang"), o.getString("detected"), segments)
        } catch (e: Exception) {
            null
        }
    }

    fun save(ctx: Context, id: String, data: Data) {
        val arr = JSONArray()
        for (s in data.segments) arr.put(JSONObject().put("a", s.startMs).put("b", s.endMs).put("t", s.text))
        val o = JSONObject().put("done", data.doneSamples).put("lang", data.lang).put("detected", data.detected).put("segments", arr)
        val f = file(ctx, id)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    fun delete(ctx: Context, id: String) {
        file(ctx, id).delete()
    }
}
