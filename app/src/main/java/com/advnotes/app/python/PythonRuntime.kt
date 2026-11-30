package com.advnotes.app.python

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.ai.DevLog
import com.advnotes.app.ai.Http
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What one run printed and returned. [images] are PNGs (matplotlib figures). */
data class PyResult(val stdout: String, val stderr: String, val result: String?, val error: String?, val images: List<ByteArray>) {
    val ok get() = error == null
    /** Plain-text report for the model or the console. */
    fun text(): String = buildString {
        if (stdout.isNotBlank()) appendLine(stdout.trimEnd())
        if (result != null) appendLine(if (stdout.isBlank()) result else "→ $result")
        if (stderr.isNotBlank()) appendLine("[stderr]\n" + stderr.trimEnd())
        if (error != null) appendLine(error.trimEnd())
        if (images.isNotEmpty()) appendLine("(${images.size} figure(s) attached)")
    }.trimEnd()
}

/**
 * Python 3 on the device, via Pyodide (CPython compiled to WebAssembly) in a hidden WebView.
 * Pyodide's files are served to that WebView from app storage; each is downloaded from the Pyodide
 * CDN the first time it's needed (the core is ~12 MB; numpy, sympy, scipy, matplotlib load on import),
 * so after that Python works offline. Variables persist between runs until [restart].
 */
object PythonRuntime {
    const val VERSION = "0.29.5"
    private const val CDN = "https://cdn.jsdelivr.net/pyodide/v$VERSION/full/"
    private const val ORIGIN = "https://appassets.androidplatform.net"

    sealed interface Status {
        data object Stopped : Status
        data class Starting(val message: String) : Status
        data class Ready(val version: String) : Status
        data class Failed(val message: String) : Status
    }
    private val _status = MutableStateFlow<Status>(Status.Stopped)
    val status: StateFlow<Status> = _status

    private val main = Handler(Looper.getMainLooper())
    private val lock = Mutex()
    private val ids = AtomicInteger()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    private var web: WebView? = null
    private var ready: CompletableDeferred<String>? = null

    private val app get() = AdvNotesApp.instance
    val dir: File get() = File(app.filesDir, "pyodide/$VERSION").apply { mkdirs() }

    /** Bytes of Pyodide stored on the device. */
    fun downloadedBytes(): Long = File(app.filesDir, "pyodide").walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Deletes the downloaded runtime and packages (they download again when needed). */
    fun clearDownloads() { restart(); File(app.filesDir, "pyodide").deleteRecursively() }

    /** Starts the interpreter if needed and waits until it's ready (first time: downloads the core). */
    private fun fail(d: CompletableDeferred<String>, msg: String) {
        if (d.isCompleted) return
        _status.value = Status.Failed(msg); DevLog.add("python", "failed: $msg"); d.completeExceptionally(IllegalStateException(msg))
        main.post { web?.destroy(); web = null; if (ready === d) ready = null }
    }

    @Volatile private var lastProgress = 0L

    suspend fun start(): String {
        val d = withContext(Dispatchers.Main) {
            ready ?: CompletableDeferred<String>().also { ready = it; createWebView(it) }
        }
        // Fail if nothing happens for 90 s (each downloaded file or progress message counts as progress).
        lastProgress = System.currentTimeMillis()
        kotlinx.coroutines.coroutineScope {
            val watch = launch {
                while (!d.isCompleted) {
                    kotlinx.coroutines.delay(5_000)
                    if (System.currentTimeMillis() - lastProgress > 90_000) fail(d, "Python didn't start (no progress for 90 s). Check the connection; the first start downloads about 15 MB.")
                }
            }
            d.invokeOnCompletion { watch.cancel() }
        }
        return withTimeoutOrNull(10 * 60_000L) { d.await() }
            ?: run { restart(); throw IllegalStateException("Python took too long to start (check the connection the first time).") }
    }

    /** Runs [code]; a run longer than [timeoutMs] restarts the interpreter (an endless loop can't be interrupted). */
    suspend fun run(code: String, timeoutMs: Long = 120_000): PyResult = call(timeoutMs) { id -> "run($id, ${quote(code)})" }

    /** Installs a pure-Python package from PyPI (micropip). */
    suspend fun install(pkg: String): PyResult = call(300_000) { id -> "install($id, ${quote(pkg)})" }

    /** Forgets all variables (and stops a stuck run). */
    fun restart() = main.post {
        web?.destroy(); web = null
        ready?.completeExceptionally(IllegalStateException("Python was restarted")); ready = null
        pending.values.forEach { it.completeExceptionally(IllegalStateException("Python was restarted")) }; pending.clear()
        _status.value = Status.Stopped
    }.let { }

    private suspend fun call(timeoutMs: Long, js: (Int) -> String): PyResult = lock.withLock {
        start()
        val id = ids.incrementAndGet()
        val d = CompletableDeferred<String>()
        pending[id] = d
        main.post { web?.evaluateJavascript(js(id), null) }
        val t0 = System.currentTimeMillis()
        val json = withTimeoutOrNull(timeoutMs) { d.await() }
        pending.remove(id)
        if (json == null) {
            restart()
            DevLog.add("python", "timeout after ${timeoutMs / 1000} s; interpreter restarted")
            return@withLock PyResult("", "", null, "Timed out after ${timeoutMs / 1000} s, so Python was restarted (variables were cleared).", emptyList())
        }
        val o = Http.json.parseToJsonElement(json).jsonObject
        fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull
        val images = o["images"]?.jsonArray?.mapNotNull { runCatching { Base64.decode(it.jsonPrimitive.content, Base64.DEFAULT) }.getOrNull() }.orEmpty()
        PyResult(s("stdout").orEmpty(), s("stderr").orEmpty(), s("result"), s("error"), images).also {
            DevLog.add("python", "run ${if (it.ok) "ok" else "error"} in ${System.currentTimeMillis() - t0} ms" + (it.error?.let { e -> ": " + e.lineSequence().lastOrNull { l -> l.isNotBlank() } } ?: ""))
        }
    }

    private fun quote(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(readyD: CompletableDeferred<String>) {
        _status.value = Status.Starting("Starting Python…")
        DevLog.add("python", "starting Pyodide $VERSION")
        val loader = WebViewAssetLoader.Builder()
            // AssetsPathHandler serves the path *after* the prefix from the assets root: /assets/python/host.html → assets/python/host.html
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(app))
            .addPathHandler("/pyodide/", PyodideFiles())
            .build()
        web = WebView(app).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    loader.shouldInterceptRequest(request.url)

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                    DevLog.add("python", "load error ${error.errorCode} ${error.description} for ${request.url}")
                    if (request.isForMainFrame) fail(readyD, "Couldn't load the Python page (${error.description}).")
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, resp: WebResourceResponse) {
                    DevLog.add("python", "HTTP ${resp.statusCode} for ${request.url}")
                    if (request.isForMainFrame) fail(readyD, "Couldn't load the Python page (HTTP ${resp.statusCode}).")
                }
            }
            webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                    DevLog.add("python", "js ${m.messageLevel().name.lowercase()}: ${m.message()}")
                    return true
                }
            }
            addJavascriptInterface(object {
                @JavascriptInterface fun progress(m: String) { lastProgress = System.currentTimeMillis(); _status.value = Status.Starting(m); DevLog.add("python", m) }
                @JavascriptInterface fun ready(v: String) { _status.value = Status.Ready(v); DevLog.add("python", "ready (Python $v)"); readyD.complete(v) }
                @JavascriptInterface fun failed(m: String) { _status.value = Status.Failed(m); DevLog.add("python", "failed: $m"); readyD.completeExceptionally(IllegalStateException(m)) }
                @JavascriptInterface fun result(id: Int, json: String) { pending[id]?.complete(json) }
            }, "PyHost")
            loadUrl("$ORIGIN/assets/python/host.html")
        }
    }

    /** Serves Pyodide from app storage, downloading a file from the CDN the first time it is asked for. */
    private class PyodideFiles : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            if (path.contains("..")) return null
            val f = File(dir, path)
            if (!f.isFile) {
                val tmp = File(dir, "$path.part")
                try {
                    _status.value.let { if (it !is Status.Ready) _status.value = Status.Starting("Downloading ${path.substringAfterLast('/')}…") }
                    Http.client.newCall(Request.Builder().url(CDN + path).build()).execute().use { r ->
                        if (!r.isSuccessful) { DevLog.add("python", "download $path: HTTP ${r.code}"); return null }
                        tmp.parentFile?.mkdirs()
                        r.body!!.byteStream().use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    }
                    tmp.renameTo(f)
                    lastProgress = System.currentTimeMillis()
                    DevLog.add("python", "downloaded $path (${f.length() / 1024} KB)")
                } catch (e: Exception) {
                    tmp.delete(); DevLog.add("python", "download $path failed: ${e.message}"); return null
                }
            }
            val mime = when (f.extension) {
                "js", "mjs" -> "application/javascript"; "wasm" -> "application/wasm"; "json" -> "application/json"
                "zip", "whl" -> "application/zip"; "tar" -> "application/x-tar"; else -> "application/octet-stream"
            }
            return WebResourceResponse(mime, null, f.inputStream())
        }
    }
}
