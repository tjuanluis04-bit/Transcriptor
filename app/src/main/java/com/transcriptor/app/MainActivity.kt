package com.transcriptor.app

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsetsController
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * Aloja la interfaz web (assets/www) en un WebView. Todo el contenido se sirve desde la propia app
 * y se bloquea cualquier otra petición de red: lo que se transcribe nunca sale del teléfono.
 */
class MainActivity : Activity() {

    private lateinit var web: WebView
    private var pageLoaded = false
    private var pendingOpenId: String? = null
    private var pendingSave: String? = null
    private var pendingExportModel: String? = null

    @Volatile
    private var lastScan: FolderScan.Result? = null

    private val engineListener: (EngineState) -> Unit = { s -> push("state", s.toJson()) }
    private val eventListener: (String, String) -> Unit = { type, payload -> push(type, payload) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        web = WebView(this)
        web.setBackgroundColor(Color.TRANSPARENT)
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.settings.setSupportZoom(false)
        web.settings.textZoom = 100
        web.addJavascriptInterface(Bridge(), "Native")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                serveAsset(request.url)

            override fun onPageFinished(view: WebView, url: String) {
                pageLoaded = true
                pendingOpenId?.let {
                    push("open", JSONObject.quote(it))
                    pendingOpenId = null
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                recreate()
                return true
            }
        }
        setContentView(web)
        web.loadUrl("https://$HOST/index.html")

        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        Engine.addListener(engineListener)
        Engine.addEventListener(eventListener)
        resumeQueueIfNeeded()
        if (pageLoaded) push("state", Engine.state.toJson())
    }

    override fun onStop() {
        Engine.removeListener(engineListener)
        Engine.removeEventListener(eventListener)
        super.onStop()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        push("theme", "true")
    }

    override fun onBackPressed() {
        web.evaluateJavascript("(window.__onBack&&window.__onBack())===true") { handled ->
            if (handled != "true") finish()
        }
    }

    private fun resumeQueueIfNeeded() {
        if (!Engine.isBusy() && QueueStore.hasPending(this) && !QueueStore.isPaused(this)) {
            try {
                TranscriptionService.start(this)
            } catch (e: Exception) {
                // se intentará en la próxima apertura
            }
        }
    }

    // ------------------------------------------------------------------ contenido web local

    private fun serveAsset(uri: Uri): WebResourceResponse {
        if (uri.host != HOST) return response(403, "Forbidden")
        var path = (uri.path ?: "/").trimStart('/')
        if (path.isEmpty()) path = "index.html"
        if (path.contains("..")) return response(403, "Forbidden")
        val headers = mapOf("Cache-Control" to "no-cache")
        return try {
            if (path.startsWith("thumbs/")) {
                val id = path.removePrefix("thumbs/").removeSuffix(".jpg")
                if (!safeId.matches(id)) return response(404, "Not Found")
                val f = Thumbs.file(this, id)
                if (!f.exists()) return response(404, "Not Found")
                WebResourceResponse("image/jpeg", null, 200, "OK", headers, f.inputStream())
            } else {
                val mime = mimeOf(path)
                val charset = if (mime.startsWith("text/") || mime.endsWith("json") || mime.endsWith("svg+xml")) "utf-8" else null
                WebResourceResponse(mime, charset, 200, "OK", headers, assets.open("www/$path"))
            }
        } catch (e: IOException) {
            response(404, "Not Found")
        }
    }

    private fun response(code: Int, reason: String) =
        WebResourceResponse("text/plain", "utf-8", code, reason, emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun mimeOf(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html"
        "js" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "woff2" -> "font/woff2"
        else -> "application/octet-stream"
    }

    // ------------------------------------------------------------------ nativo → web

    /** Envía un evento a la interfaz. [payloadJson] debe ser JSON válido (p. ej. JSONObject.quote(texto)). */
    private fun push(type: String, payloadJson: String) {
        val js = "window.__native&&window.__native.emit(${JSONObject.quote(type)},${JSONObject.quote(payloadJson)})"
        runOnUiThread { if (!isDestroyed) web.evaluateJavascript(js, null) }
    }

    private fun toast(message: String) = push("toast", JSONObject.quote(message))

    // ------------------------------------------------------------------ archivos

    @Suppress("DEPRECATION")
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val uris = ArrayList<Uri>()
        when (i.action) {
            Intent.ACTION_SEND -> {
                val u: Uri? = if (Build.VERSION.SDK_INT >= 33) {
                    i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    i.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (u != null) uris.add(u)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val l: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= 33) {
                    i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (l != null) uris.addAll(l)
            }
            Intent.ACTION_VIEW -> i.data?.let { uris.add(it) }
        }
        val openId = i.getStringExtra(EXTRA_OPEN_ID)
        if (openId != null) {
            if (pageLoaded) push("open", JSONObject.quote(openId)) else pendingOpenId = openId
        }
        if (uris.isNotEmpty()) {
            enqueueUris(uris)
            setIntent(Intent()) // evita reprocesar el mismo archivo si la actividad se recrea
        }
    }

    private fun nameAndSize(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "video"
        var size = 0L
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0) ?: name
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        } catch (e: Exception) {
            // se usa el nombre alternativo
        }
        return Pair(name, size)
    }

    private fun duration(pfd: ParcelFileDescriptor): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(pfd.fileDescriptor)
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

    private fun startQueue(items: List<Item>, shared: Map<String, ParcelFileDescriptor>) {
        Engine.enqueue(applicationContext, items, shared)
        startService()
    }

    private fun startService() {
        try {
            TranscriptionService.start(applicationContext)
        } catch (e: Exception) {
            toast("Vuelve a la app para empezar")
        }
    }

    private fun enqueueUris(uris: List<Uri>) {
        askNotificationPermissionOnce()
        Thread {
            val s = readSettings()
            val items = ArrayList<Item>()
            val shared = HashMap<String, ParcelFileDescriptor>()
            for (u in uris) {
                val (name, size) = nameAndSize(u)
                var persisted = false
                try {
                    contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    persisted = true
                } catch (e: Exception) {
                    // p. ej. un archivo compartido desde otra app
                }
                val pfd = try {
                    contentResolver.openFileDescriptor(u, "r")
                } catch (e: Exception) {
                    null
                }
                if (pfd == null) {
                    toast("No pude abrir «$name». Revisa que siga en tu teléfono y vuelve a elegirlo.")
                    continue
                }
                val item = Item(
                    id = Store.newId(), uri = u.toString(), name = name, mime = contentResolver.getType(u) ?: "",
                    size = size, folderId = "", folderName = "", parentDoc = "", saveTxt = false,
                    model = s.optString("model", "base"), lang = s.optString("lang", "auto"),
                    beam = if (s.optBoolean("beam")) 5 else 1, transcriptId = Store.newId(), durationMs = duration(pfd)
                )
                items.add(item)
                if (persisted) pfd.close() else shared[item.id] = pfd
            }
            if (items.isNotEmpty()) startQueue(items, shared)
        }.start()
    }

    private fun scanFolder(tree: Uri) {
        Thread {
            push("scan", "0")
            try {
                val result = FolderScan.scan(applicationContext, tree) { n -> push("scan", n.toString()) }
                lastScan = result
                push("folder", result.summaryJson())
            } catch (e: Exception) {
                push("scan", "-1")
                toast("No pude leer esa carpeta. Prueba a elegirla de nuevo.")
            }
        }.start()
    }

    private fun persist(uri: Uri, write: Boolean) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: Exception) {
            // el proveedor no permite permisos persistentes
        }
    }

    private fun pick(intent: Intent, code: Int) {
        try {
            startActivityForResult(intent, code)
        } catch (e: ActivityNotFoundException) {
            toast("No encontré un selector de archivos en este teléfono")
        }
    }

    private fun askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("app", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_notifications", false)) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        val uri = data.data
        when (requestCode) {
            REQ_PICK -> {
                val uris = ArrayList<Uri>()
                val clip = data.clipData
                if (clip != null) {
                    for (k in 0 until clip.itemCount) uris.add(clip.getItemAt(k).uri)
                } else if (uri != null) {
                    uris.add(uri)
                }
                if (uris.isNotEmpty()) enqueueUris(uris)
            }
            REQ_FOLDER -> {
                if (uri == null) return
                persist(uri, true)
                scanFolder(uri)
            }
            REQ_MODEL_FOLDER -> {
                if (uri == null) return
                persist(uri, true)
                Models.setFolder(applicationContext, uri)
                Engine.addModelTask(ModelTask("move"))
                startService()
                push("models", "true")
            }
            REQ_IMPORT -> {
                if (uri == null) return
                persist(uri, false)
                Engine.addModelTask(ModelTask("import", uri = uri))
                startService()
            }
            REQ_EXPORT -> {
                val id = pendingExportModel ?: return
                pendingExportModel = null
                if (uri == null) return
                persist(uri, true)
                Engine.addModelTask(ModelTask("export", id, uri))
                startService()
            }
            REQ_SAVE -> {
                val text = pendingSave ?: return
                pendingSave = null
                if (uri == null) return
                Thread {
                    try {
                        contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        toast("Archivo guardado")
                    } catch (e: Exception) {
                        toast("No se pudo guardar el archivo")
                    }
                }.start()
            }
        }
    }

    private fun readSettings(): JSONObject = try {
        JSONObject(getSharedPreferences("app", Context.MODE_PRIVATE).getString("settings", "{}") ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    private fun isSystemDark(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    // ------------------------------------------------------------------ web → nativo

    inner class Bridge {

        @JavascriptInterface
        fun getState(): String = Engine.state.toJson()

        @JavascriptInterface
        fun getSettings(): String = readSettings().toString()

        @JavascriptInterface
        fun setSettings(json: String) {
            getSharedPreferences("app", Context.MODE_PRIVATE).edit().putString("settings", json).apply()
        }

        @JavascriptInterface
        fun getModels(): String = Models.toJson(applicationContext)

        @JavascriptInterface
        fun deviceInfo(): String = JSONObject()
            .put("ramBytes", Device.totalRam(applicationContext))
            .put("metered", Device.isMetered(applicationContext))
            .put("batteryExempt", Device.batteryExempt(applicationContext))
            .put("modelFolder", if (Models.folder(applicationContext) == null) "" else Models.folderName(applicationContext))
            .toString()

        // ---- transcripciones

        @JavascriptInterface
        fun listTranscripts(): String {
            val arr = JSONArray()
            for (t in Store.list(applicationContext)) arr.put(t.summaryJson())
            return arr.toString()
        }

        @JavascriptInterface
        fun getTranscript(id: String): String = Store.load(applicationContext, id)?.fullJson()?.toString() ?: ""

        @JavascriptInterface
        fun deleteTranscript(id: String) {
            Store.delete(applicationContext, id)
        }

        @JavascriptInterface
        fun renameTranscript(id: String, title: String) {
            Store.rename(applicationContext, id, title)
        }

        @JavascriptInterface
        fun folderText(folderId: String): String = Store.folderText(applicationContext, folderId)

        @JavascriptInterface
        fun deleteFolder(folderId: String) {
            for (t in Store.folderItems(applicationContext, folderId)) Store.delete(applicationContext, t.id)
        }

        @JavascriptInterface
        fun openVideo(id: String) {
            runOnUiThread {
                val t = Store.load(applicationContext, id)
                if (t == null || t.sourceUri.isEmpty()) {
                    toast("No tengo la ubicación del video original")
                    return@runOnUiThread
                }
                val view = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse(t.sourceUri), t.mime.ifEmpty { "video/*" })
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try {
                    startActivity(view)
                } catch (e: ActivityNotFoundException) {
                    toast("No encontré una app para reproducirlo")
                } catch (e: SecurityException) {
                    toast("Android ya no permite abrir ese archivo")
                }
            }
        }

        // ---- cola

        @JavascriptInterface
        fun pickFiles() {
            runOnUiThread {
                pick(
                    Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*")
                        .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "audio/*"))
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true),
                    REQ_PICK
                )
            }
        }

        @JavascriptInterface
        fun pickFolder() {
            runOnUiThread { pick(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER) }
        }

        @JavascriptInterface
        fun startFolder(options: String) {
            val scan = lastScan ?: return
            val o = JSONObject(options)
            runOnUiThread { askNotificationPermissionOnce() }
            Thread {
                val s = readSettings()
                val recursive = o.optBoolean("recursive", true)
                val includeDone = o.optBoolean("includeDone")
                val saveTxt = o.optBoolean("saveTxt")
                val folderId = "f" + Integer.toHexString(scan.tree.toString().hashCode())
                val items = scan.files
                    .filter { (recursive || it.depth == 0) && (includeDone || !it.done) }
                    .map { f ->
                        Item(
                            id = Store.newId(), uri = f.uri.toString(), name = f.relPath, mime = f.mime, size = f.size,
                            folderId = folderId, folderName = scan.folderName, parentDoc = f.parentDoc.toString(),
                            saveTxt = saveTxt, model = s.optString("model", "base"), lang = s.optString("lang", "auto"),
                            beam = if (s.optBoolean("beam")) 5 else 1, transcriptId = Store.newId(),
                            durationMs = f.durationMs
                        )
                    }
                if (items.isEmpty()) toast("No hay videos nuevos para transcribir") else startQueue(items, emptyMap())
            }.start()
        }

        @JavascriptInterface
        fun getQueue(): String = QueueStore.toJson(applicationContext, Engine.currentId)

        @JavascriptInterface
        fun pause() {
            Engine.pause(applicationContext)
        }

        @JavascriptInterface
        fun resume() {
            Engine.resume(applicationContext)
            startService()
        }

        @JavascriptInterface
        fun cancel() {
            Engine.cancelAll(applicationContext)
        }

        @JavascriptInterface
        fun skip(itemId: String) {
            Engine.skip(applicationContext, itemId)
        }

        @JavascriptInterface
        fun retryFailed() {
            Engine.retryFailed(applicationContext)
            startService()
        }

        @JavascriptInterface
        fun clearFinished() {
            Engine.clearFinished(applicationContext)
        }

        @JavascriptInterface
        fun requestBatteryExemption() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (e2: Exception) {
                        toast("Abre Ajustes > Batería y quita las restricciones a Transcriptor")
                    }
                }
            }
        }

        // ---- modelos

        @JavascriptInterface
        fun downloadModel(id: String) {
            runOnUiThread { askNotificationPermissionOnce() }
            Engine.addModelTask(ModelTask("download", id))
            startService()
        }

        @JavascriptInterface
        fun deleteModel(id: String): Boolean = Engine.deleteModel(applicationContext, id)

        @JavascriptInterface
        fun pickModelFolder() {
            runOnUiThread { pick(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_MODEL_FOLDER) }
        }

        @JavascriptInterface
        fun forgetModelFolder() {
            Models.setFolder(applicationContext, null)
            push("models", "true")
        }

        @JavascriptInterface
        fun importModel() {
            runOnUiThread {
                pick(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT)
            }
        }

        @JavascriptInterface
        fun exportModel(id: String) {
            val m = Models.find(applicationContext, id) ?: return
            runOnUiThread {
                pendingExportModel = id
                pick(
                    Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream")
                        .putExtra(Intent.EXTRA_TITLE, m.fileName),
                    REQ_EXPORT
                )
            }
        }

        // ---- varios

        @JavascriptInterface
        fun copyText(text: String): Boolean = try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Transcripción", text))
            true
        } catch (e: Exception) {
            false
        }

        @JavascriptInterface
        fun shareText(title: String, text: String) {
            runOnUiThread {
                try {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, title)
                        .putExtra(Intent.EXTRA_TEXT, text)
                    startActivity(Intent.createChooser(send, "Compartir transcripción"))
                } catch (e: Exception) {
                    toast("El texto es demasiado largo para compartirlo. Usa «Guardar».")
                }
            }
        }

        @JavascriptInterface
        fun saveFile(name: String, mime: String, text: String) {
            runOnUiThread {
                pendingSave = text
                pick(
                    Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(mime).putExtra(Intent.EXTRA_TITLE, name),
                    REQ_SAVE
                )
            }
        }

        @JavascriptInterface
        fun systemDark(): Boolean = isSystemDark()

        @JavascriptInterface
        fun setBars(color: String, dark: Boolean) {
            runOnUiThread {
                val c = try {
                    Color.parseColor(color)
                } catch (e: Exception) {
                    return@runOnUiThread
                }
                window.statusBarColor = c
                window.navigationBarColor = c
                if (Build.VERSION.SDK_INT >= 30) {
                    val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
                } else {
                    @Suppress("DEPRECATION")
                    var flags = window.decorView.systemUiVisibility
                    flags = if (dark) {
                        flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                    } else {
                        flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                    }
                    @Suppress("DEPRECATION")
                    window.decorView.systemUiVisibility = flags
                }
            }
        }

        @JavascriptInterface
        fun haptic() {
            runOnUiThread {
                val kind = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
                web.performHapticFeedback(kind)
            }
        }

        @JavascriptInterface
        fun appVersion(): String = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    companion object {
        const val EXTRA_OPEN_ID = "open_id"
        private const val HOST = "appassets.androidplatform.net"
        private val safeId = Regex("[A-Za-z0-9_-]{1,64}")
        private const val REQ_PICK = 1001
        private const val REQ_SAVE = 1002
        private const val REQ_NOTIF = 1003
        private const val REQ_FOLDER = 1004
        private const val REQ_MODEL_FOLDER = 1005
        private const val REQ_IMPORT = 1006
        private const val REQ_EXPORT = 1007
    }
}
