package com.transcriptor.app

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Modelos de voz (Whisper en formato ggml). Se descargan una vez y pueden guardarse en una carpeta
 * del teléfono elegida por la persona, de modo que sobreviven a desinstalar la app.
 */
object Models {

    class Model(val id: String, val fileName: String, val approxBytes: Long, val ramGb: Int, val custom: Boolean = false) {
        val url: String get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$fileName"
    }

    /** Dónde está un modelo: en el almacenamiento privado ([file]) o en la carpeta elegida ([uri]). */
    class Located(val file: File?, val uri: Uri?, val size: Long)

    private class HttpError(val code: Int) : IOException("El servidor respondió con el código $code")

    val catalog: List<Model> = listOf(
        Model("tiny", "ggml-tiny-q5_1.bin", 32_200_000L, 2),
        Model("base", "ggml-base-q5_1.bin", 59_700_000L, 3),
        Model("small", "ggml-small-q5_1.bin", 190_100_000L, 4),
        Model("medium", "ggml-medium-q5_0.bin", 539_200_000L, 6),
        Model("turbo", "ggml-large-v3-turbo-q5_0.bin", 574_000_000L, 6),
        Model("turbo-full", "ggml-large-v3-turbo.bin", 1_624_600_000L, 8),
        Model("large", "ggml-large-v3-q5_0.bin", 1_081_100_000L, 8),
        Model("large-full", "ggml-large-v3.bin", 3_095_000_000L, 12)
    )

    private fun dir(ctx: Context): File = File(ctx.filesDir, "models").also { it.mkdirs() }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun folder(ctx: Context): Uri? = prefs(ctx).getString("model_folder", null)?.let { Uri.parse(it) }

    fun folderName(ctx: Context): String = prefs(ctx).getString("model_folder_name", "") ?: ""

    fun setFolder(ctx: Context, tree: Uri?) {
        val editor = prefs(ctx).edit()
        if (tree == null) {
            editor.remove("model_folder").remove("model_folder_name")
        } else {
            editor.putString("model_folder", tree.toString()).putString("model_folder_name", Saf.rootName(ctx, tree))
        }
        editor.apply()
    }

    private fun folderFiles(ctx: Context): List<Saf.Entry> {
        val tree = folder(ctx) ?: return emptyList()
        return try {
            Saf.children(ctx, tree, Saf.rootId(tree)).filter { !it.isDir && it.name.endsWith(".bin") }
        } catch (e: Exception) {
            emptyList() // la carpeta ya no existe o se revocó el permiso
        }
    }

    /** Catálogo + modelos importados a mano (cualquier .bin ggml). */
    fun all(ctx: Context): List<Model> {
        val known = catalog.map { it.fileName }.toSet()
        val extra = LinkedHashMap<String, Long>()
        dir(ctx).listFiles()?.filter { it.name.endsWith(".bin") && it.name !in known }?.forEach { extra[it.name] = it.length() }
        for (e in folderFiles(ctx)) if (e.name !in known) extra[e.name] = e.size
        return catalog + extra.filter { it.value > 1_000_000L }.map { Model("file:" + it.key, it.key, it.value, 0, true) }
    }

    fun find(ctx: Context, id: String): Model? = all(ctx).firstOrNull { it.id == id }

    private fun locate(ctx: Context, m: Model, entries: List<Saf.Entry>): Located? {
        val minSize = if (m.custom) 1_000_000L else (m.approxBytes * 0.85).toLong()
        val f = File(dir(ctx), m.fileName)
        if (f.exists() && f.length() >= minSize) return Located(f, null, f.length())
        val e = entries.firstOrNull { it.name == m.fileName && it.size >= minSize } ?: return null
        val tree = folder(ctx) ?: return null
        return Located(null, Saf.docUri(tree, e.docId), e.size)
    }

    fun locate(ctx: Context, m: Model): Located? = locate(ctx, m, folderFiles(ctx))

    fun open(ctx: Context, m: Model): ParcelFileDescriptor {
        val loc = locate(ctx, m) ?: throw IOException("El modelo no está en el teléfono")
        val file = loc.file
        if (file != null) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return ctx.contentResolver.openFileDescriptor(loc.uri!!, "r")
            ?: throw IOException("No pude abrir el modelo en tu carpeta")
    }

    fun delete(ctx: Context, m: Model) {
        File(dir(ctx), m.fileName).delete()
        File(dir(ctx), m.fileName + ".part").delete()
        val tree = folder(ctx) ?: return
        folderFiles(ctx).filter { it.name == m.fileName }.forEach { Saf.delete(ctx, Saf.docUri(tree, it.docId)) }
    }

    fun toJson(ctx: Context): String {
        val entries = folderFiles(ctx)
        val arr = JSONArray()
        for (m in all(ctx)) {
            val loc = locate(ctx, m, entries)
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("file", m.fileName)
                    .put("bytes", if (m.custom) loc?.size ?: m.approxBytes else m.approxBytes)
                    .put("ram", m.ramGb)
                    .put("custom", m.custom)
                    .put("installed", loc != null)
                    .put("where", if (loc == null) "" else if (loc.file != null) "app" else "folder")
            )
        }
        return arr.toString()
    }

    fun sizeText(bytes: Long): String =
        if (bytes >= 1_000_000_000L) String.format(Locale("es"), "%.1f GB", bytes / 1e9)
        else "${(bytes / 1e6).toInt()} MB"

    // ------------------------------------------------------------------ descargar, importar, exportar

    fun download(
        ctx: Context, m: Model, isCancelled: () -> Boolean,
        onProgress: (Long, Long) -> Unit, onStatus: (String) -> Unit
    ) {
        val part = File(dir(ctx), m.fileName + ".part")
        val needed = m.approxBytes - part.length() + 150_000_000L
        if (StatFs(dir(ctx).path).availableBytes < needed) {
            throw IOException("No hay espacio suficiente: libera al menos ${sizeText(needed)} y vuelve a intentarlo")
        }
        var attempt = 0
        while (true) {
            try {
                onStatus("")
                fetch(m.url, part, m.approxBytes, isCancelled, onProgress)
                break
            } catch (e: HttpError) {
                if (e.code == 416) part.delete()
                else if (e.code in 400..499 && e.code != 408 && e.code != 429) throw e
                if (++attempt > 8) throw e
            } catch (e: IOException) {
                // Redes móviles inestables: se reintenta y la descarga continúa donde iba.
                if (++attempt > 40) throw e
            }
            onStatus("Conexión inestable, reintentando…")
            val until = System.currentTimeMillis() + minOf(30, attempt * 3) * 1000L
            while (System.currentTimeMillis() < until) {
                if (isCancelled()) throw JobCancelled()
                Thread.sleep(300)
            }
        }
        if (folder(ctx) != null) onStatus("Guardando en tu carpeta de modelos…")
        install(ctx, part, m.fileName, isCancelled, onProgress)
    }

    private fun fetch(address: String, part: File, approx: Long, isCancelled: () -> Boolean, onProgress: (Long, Long) -> Unit) {
        var existing = if (part.exists()) part.length() else 0L
        var url = URL(address)
        var hops = 0
        var conn: HttpURLConnection
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20_000
            conn.readTimeout = 45_000
            conn.setRequestProperty("User-Agent", "Transcriptor-Android/2.0")
            if (existing > 0L) conn.setRequestProperty("Range", "bytes=$existing-")
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IOException("Redirección inválida")
                conn.disconnect()
                if (++hops > 8) throw IOException("Demasiadas redirecciones")
                url = URL(url, loc)
                continue
            }
            break
        }
        try {
            val code = conn.responseCode
            if (code != 200 && code != 206) throw HttpError(code)
            val append = code == 206
            if (!append) existing = 0L
            val remaining = conn.contentLengthLong
            val total = if (remaining > 0L) existing + remaining else approx
            val base = existing
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    copy(input, out, isCancelled) { done -> onProgress(base + done, total) }
                }
            }
            if (remaining > 0L && part.length() != base + remaining) throw IOException("La descarga quedó incompleta")
        } finally {
            conn.disconnect()
        }
    }

    /** Coloca un archivo ya completo en su destino final (almacenamiento privado o carpeta). */
    private fun install(ctx: Context, tmp: File, fileName: String, isCancelled: () -> Boolean, onProgress: (Long, Long) -> Unit) {
        val tree = folder(ctx)
        if (tree == null) {
            val target = File(dir(ctx), fileName)
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("No se pudo guardar el modelo")
        } else {
            copyToFolder(ctx, tree, FileInputStream(tmp), tmp.length(), fileName, isCancelled, onProgress)
            tmp.delete()
        }
    }

    private fun copyToFolder(
        ctx: Context, tree: Uri, input: InputStream, total: Long, fileName: String,
        isCancelled: () -> Boolean, onProgress: (Long, Long) -> Unit
    ) {
        input.use { source ->
            val existing = folderFiles(ctx).filter { it.name == fileName }
            // Ya está (p. ej. se importó desde la propia carpeta): no se toca, para no borrar el original.
            if (existing.any { it.size == total }) return
            existing.forEach { Saf.delete(ctx, Saf.docUri(tree, it.docId)) }
            val doc = Saf.create(ctx, tree, Saf.rootId(tree), "application/octet-stream", fileName)
            var ok = false
            try {
                (ctx.contentResolver.openOutputStream(doc, "w") ?: throw IOException("No pude escribir en la carpeta")).use { out ->
                    copy(source, out, isCancelled) { done -> onProgress(done, total) }
                }
                ok = true
            } finally {
                if (!ok) Saf.delete(ctx, doc)
            }
        }
    }

    /** Importa un .bin elegido por la persona y devuelve el nombre del archivo guardado. */
    fun import(ctx: Context, source: Uri, isCancelled: () -> Boolean, onProgress: (Long, Long) -> Unit): String {
        var name = "modelo.bin"
        var size = 0L
        ctx.contentResolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0) ?: name
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        checkMagic(ctx, source)
        val lower = name.lowercase()
        val match = catalog.firstOrNull { it.fileName == lower }
            ?: catalog.firstOrNull { size > 0 && kotlin.math.abs(it.approxBytes - size) < it.approxBytes / 500 }
        val fileName = match?.fileName
            ?: name.replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.endsWith(".bin")) it else "$it.bin" }
        if (match != null && size > 0 && size < match.approxBytes * 0.85) {
            throw IOException("El archivo parece incompleto (${sizeText(size)} de ${sizeText(match.approxBytes)})")
        }
        val input = ctx.contentResolver.openInputStream(source) ?: throw IOException("No pude abrir el archivo")
        val tree = folder(ctx)
        if (tree != null) {
            copyToFolder(ctx, tree, input, size, fileName, isCancelled, onProgress)
        } else {
            val tmp = File(dir(ctx), "$fileName.import")
            try {
                input.use { i -> FileOutputStream(tmp).use { o -> copy(i, o, isCancelled) { onProgress(it, size) } } }
                install(ctx, tmp, fileName, isCancelled, onProgress)
            } finally {
                tmp.delete()
            }
        }
        return fileName
    }

    private fun checkMagic(ctx: Context, source: Uri) {
        val head = ByteArray(4)
        var got = 0
        (ctx.contentResolver.openInputStream(source) ?: throw IOException("No pude abrir el archivo")).use { i ->
            while (got < 4) {
                val n = i.read(head, got, 4 - got)
                if (n < 0) break
                got += n
            }
        }
        // Los modelos ggml empiezan con los bytes "lmgg".
        if (got != 4 || String(head, Charsets.US_ASCII) != "lmgg") {
            throw IOException("Ese archivo no es un modelo de Whisper (formato ggml .bin)")
        }
    }

    fun export(ctx: Context, m: Model, dest: Uri, isCancelled: () -> Boolean, onProgress: (Long, Long) -> Unit) {
        val pfd = open(ctx, m)
        val total = pfd.statSize
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            (ctx.contentResolver.openOutputStream(dest, "w") ?: throw IOException("No pude escribir el archivo")).use { out ->
                copy(input, out, isCancelled) { onProgress(it, total) }
            }
        }
    }

    /** Al elegir una carpeta, los modelos ya descargados se mueven allí. */
    fun moveToFolder(ctx: Context, isCancelled: () -> Boolean, onProgress: (Long, Long) -> Unit) {
        val tree = folder(ctx) ?: return
        val files = dir(ctx).listFiles()?.filter { it.name.endsWith(".bin") } ?: return
        for (f in files) {
            copyToFolder(ctx, tree, FileInputStream(f), f.length(), f.name, isCancelled, onProgress)
            f.delete()
        }
    }

    private fun copy(input: InputStream, output: OutputStream, isCancelled: () -> Boolean, onProgress: (Long) -> Unit) {
        val buffer = ByteArray(256 * 1024)
        var done = 0L
        var last = 0L
        while (true) {
            if (isCancelled()) throw JobCancelled()
            val n = input.read(buffer)
            if (n < 0) break
            output.write(buffer, 0, n)
            done += n
            val now = System.currentTimeMillis()
            if (now - last >= 300L) {
                last = now
                onProgress(done)
            }
        }
        onProgress(done)
    }
}
