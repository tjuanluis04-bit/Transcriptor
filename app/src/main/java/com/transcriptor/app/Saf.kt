package com.transcriptor.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Utilidades para carpetas elegidas por la persona (Storage Access Framework). */
object Saf {
    class Entry(val docId: String, val name: String, val mime: String, val size: Long) {
        val isDir: Boolean get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
    }

    fun rootId(tree: Uri): String = DocumentsContract.getTreeDocumentId(tree)

    fun docUri(tree: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    fun children(ctx: Context, tree: Uri, parentId: String): List<Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val out = ArrayList<Entry>()
        ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                out.add(Entry(id, c.getString(1) ?: "", c.getString(2) ?: "", if (c.isNull(3)) 0L else c.getLong(3)))
            }
        }
        return out
    }

    fun rootName(ctx: Context, tree: Uri): String {
        try {
            val doc = docUri(tree, rootId(tree))
            ctx.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        } catch (e: Exception) {
            // se usa el nombre alternativo
        }
        return rootId(tree).substringAfterLast(':').substringAfterLast('/').ifEmpty { "Carpeta" }
    }

    fun create(ctx: Context, tree: Uri, parentId: String, mime: String, name: String): Uri =
        DocumentsContract.createDocument(ctx.contentResolver, docUri(tree, parentId), mime, name)
            ?: throw IOException("No pude crear «$name» en la carpeta")

    fun delete(ctx: Context, doc: Uri) {
        try {
            DocumentsContract.deleteDocument(ctx.contentResolver, doc)
        } catch (e: Exception) {
            // no existe o el proveedor no lo permite
        }
    }

    private val mediaExtensions = setOf(
        "mp4", "m4v", "mov", "mkv", "webm", "3gp", "ts", "mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "amr"
    )

    fun isMedia(name: String, mime: String): Boolean = !name.startsWith(".") &&
        (mime.startsWith("video/") || mime.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in mediaExtensions)

    /** Orden "natural": «Clase 2» va antes que «Clase 10». */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                var ni = i
                while (ni < a.length && a[ni].isDigit()) ni++
                var nj = j
                while (nj < b.length && b[nj].isDigit()) nj++
                val x = a.substring(i, ni).trimStart('0')
                val y = b.substring(j, nj).trimStart('0')
                val c = if (x.length != y.length) x.length - y.length else x.compareTo(y)
                if (c != 0) return c
                i = ni
                j = nj
            } else {
                val c = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}

/** Busca los videos y audios de una carpeta (incluidas las subcarpetas). */
object FolderScan {
    private const val MAX_FILES = 5000

    class Found(
        val uri: Uri,
        val relPath: String,
        val mime: String,
        val size: Long,
        val parentDoc: Uri,
        val depth: Int,
        val durationMs: Long,
        val done: Boolean
    )

    class Result(val tree: Uri, val folderName: String, val files: List<Found>) {
        fun summaryJson(): String {
            val arr = JSONArray()
            for (f in files) {
                arr.put(JSONObject().put("d", f.durationMs).put("s", f.depth > 0).put("x", f.done).put("b", f.size))
            }
            return JSONObject().put("folderName", folderName).put("files", arr).toString()
        }
    }

    fun scan(ctx: Context, tree: Uri, onProgress: (Int) -> Unit): Result {
        val known = Store.sourceKeys(ctx)
        val found = ArrayList<Found>()
        val pending = arrayListOf(Triple(Saf.rootId(tree), "", 0))
        var head = 0
        while (head < pending.size && found.size < MAX_FILES) {
            val (dirId, prefix, depth) = pending[head++]
            for (e in Saf.children(ctx, tree, dirId)) {
                if (e.isDir) {
                    if (depth < 8 && !e.name.startsWith(".")) pending.add(Triple(e.docId, prefix + e.name + "/", depth + 1))
                } else if (Saf.isMedia(e.name, e.mime) && found.size < MAX_FILES) {
                    val uri = Saf.docUri(tree, e.docId)
                    val rel = prefix + e.name
                    val done = uri.toString() in known || "${e.name}|${e.size}" in known
                    found.add(Found(uri, rel, e.mime, e.size, Saf.docUri(tree, dirId), depth, duration(ctx, uri), done))
                    if (found.size % 4 == 0) onProgress(found.size)
                }
            }
        }
        found.sortWith { a, b -> Saf.naturalCompare(a.relPath, b.relPath) }
        return Result(tree, Saf.rootName(ctx, tree), found)
    }

    private fun duration(ctx: Context, uri: Uri): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            try {
                r.release()
            } catch (e: Exception) {
                // nada
            }
        }
    }
}
