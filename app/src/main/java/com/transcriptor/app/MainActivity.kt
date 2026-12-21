package com.transcriptor.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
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

    private val engineListener: (EngineState) -> Unit = { s -> push("state", s.toJson()) }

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
        if (pageLoaded) push("state", Engine.state.toJson())
    }

    override fun onStop() {
        Engine.removeListener(engineListener)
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

    // ------------------------------------------------------------------ contenido web local

    private fun serveAsset(uri: Uri): WebResourceResponse {
        if (uri.host != HOST) return response(403, "Forbidden", "text/plain", ByteArray(0))
        var path = (uri.path ?: "/").trimStart('/')
        if (path.isEmpty()) path = "index.html"
        if (path.contains("..")) return response(403, "Forbidden", "text/plain", ByteArray(0))
        return try {
            val mime = mimeOf(path)
            val charset = if (mime.startsWith("text/") || mime.endsWith("json") || mime.endsWith("svg+xml")) "utf-8" else null
            val stream = assets.open("www/$path")
            WebResourceResponse(mime, charset, 200, "OK", mapOf("Cache-Control" to "no-cache"), stream)
        } catch (e: IOException) {
            response(404, "Not Found", "text/plain", ByteArray(0))
        }
    }

    private fun response(code: Int, reason: String, mime: String, body: ByteArray) =
        WebResourceResponse(mime, "utf-8", code, reason, emptyMap(), ByteArrayInputStream(body))

    private fun mimeOf(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html"
        "js" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "woff2" -> "font/woff2"
        "woff" -> "font/woff"
        "ico" -> "image/x-icon"
        else -> "application/octet-stream"
    }

    // ------------------------------------------------------------------ nativo → web

    /** Envía un evento a la interfaz. [payloadJson] debe ser JSON válido (p. ej. JSONObject.quote(texto)). */
    private fun push(type: String, payloadJson: String) {
        val js = "window.__native&&window.__native.emit(${JSONObject.quote(type)},${JSONObject.quote(payloadJson)})"
        runOnUiThread { if (!isDestroyed) web.evaluateJavascript(js, null) }
    }

    private fun toast(message: String) = push("toast", JSONObject.quote(message))

    // ------------------------------------------------------------------ archivos entrantes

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

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        } catch (e: Exception) {
            // se usa el nombre alternativo
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "archivo"
    }

    private fun enqueueUris(uris: List<Uri>) {
        askNotificationPermissionOnce()
        Thread {
            val settings = readSettings()
            val modelId = settings.optString("model", "base")
            val lang = settings.optString("lang", "auto")
            val tasks = ArrayList<Task>()
            for (u in uris) {
                val name = displayName(u)
                try {
                    contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) {
                    // no todos los proveedores lo permiten; el descriptor abierto basta
                }
                val pfd = try {
                    contentResolver.openFileDescriptor(u, "r")
                } catch (e: Exception) {
                    null
                }
                if (pfd == null) {
                    toast("No pude abrir «$name». Revisa que siga en tu teléfono y vuelve a elegirlo.")
                } else {
                    tasks.add(Task(Job(name, pfd), modelId, lang))
                }
            }
            if (tasks.isNotEmpty()) {
                Engine.enqueue(tasks)
                TranscriptionService.start(applicationContext)
            }
        }.start()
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
        when (requestCode) {
            REQ_PICK -> {
                val uris = ArrayList<Uri>()
                val clip = data.clipData
                if (clip != null) {
                    for (k in 0 until clip.itemCount) uris.add(clip.getItemAt(k).uri)
                } else {
                    data.data?.let { uris.add(it) }
                }
                if (uris.isNotEmpty()) enqueueUris(uris)
            }
            REQ_SAVE -> {
                val uri = data.data ?: return
                val text = pendingSave ?: return
                pendingSave = null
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
        fun pickFiles() {
            runOnUiThread {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "audio/*"))
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                try {
                    startActivityForResult(i, REQ_PICK)
                } catch (e: Exception) {
                    toast("No encontré un selector de archivos en este teléfono")
                }
            }
        }

        @JavascriptInterface
        fun downloadModel(id: String) {
            askNotificationPermissionOnceOnUi()
            Engine.enqueue(listOf(Task(null, id, "auto")))
            TranscriptionService.start(applicationContext)
        }

        @JavascriptInterface
        fun deleteModel(id: String): Boolean = Engine.deleteModel(applicationContext, id)

        @JavascriptInterface
        fun cancel() {
            Engine.cancel()
        }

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
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(mime)
                    .putExtra(Intent.EXTRA_TITLE, name)
                try {
                    startActivityForResult(i, REQ_SAVE)
                } catch (e: Exception) {
                    pendingSave = null
                    toast("No encontré dónde guardar el archivo")
                }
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
                val kind = if (Build.VERSION.SDK_INT >= 30) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.CONTEXT_CLICK
                }
                web.performHapticFeedback(kind)
            }
        }

        @JavascriptInterface
        fun appVersion(): String = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }

        private fun askNotificationPermissionOnceOnUi() {
            runOnUiThread { askNotificationPermissionOnce() }
        }
    }

    companion object {
        const val EXTRA_OPEN_ID = "open_id"
        private const val HOST = "appassets.androidplatform.net"
        private const val REQ_PICK = 1001
        private const val REQ_SAVE = 1002
        private const val REQ_NOTIF = 1003
    }
}
