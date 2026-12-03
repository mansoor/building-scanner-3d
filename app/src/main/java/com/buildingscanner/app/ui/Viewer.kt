package com.buildingscanner.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The link between the screens and the 3D view, which is the same web page the browser version
 * uses (web/viewer), shown in a WebView and loaded from the app's own files.
 */
class ViewerState {
    var webView: WebView? = null
    var ready by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private var loadedVersion: Int? = null

    /** A command given before the page was ready; run as soon as it is. */
    private var pending: String? = null

    fun load(scanId: String, version: Int) {
        val view = webView ?: return
        if (loadedVersion == version) return
        loadedVersion = version
        ready = false
        error = null
        view.loadUrl("https://${WebViewAssetLoader.DEFAULT_DOMAIN}/assets/viewer/index.html?embedded=1&scan=/scans/$scanId/&v=$version")
    }

    /** Lights up surfaces or items and turns the camera to them. */
    fun highlight(ids: List<String>) = run("window.BSViewer.highlight(${JSONArray(ids)})")

    /** Lights up one item and shows its details. */
    fun focus(id: String) = run("window.BSViewer.focus(${JSONObject.quote(id)})")

    private fun run(script: String) {
        val view = webView
        if (ready && view != null) view.evaluateJavascript(script, null) else pending = script
    }

    internal fun onReady() {
        ready = true
        error = null
        val script = pending ?: return
        pending = null
        webView?.evaluateJavascript(script, null)
    }

    internal fun onError(message: String) {
        error = message
    }

    internal fun released() {
        webView = null
        ready = false
        loadedVersion = null
    }
}

/** What the page can call. Calls arrive on a WebView thread, so each one moves to the main thread. */
private class ViewerBridge(private val viewer: ViewerState) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onViewerReady() {
        main.post { viewer.onReady() }
    }

    @JavascriptInterface
    fun onViewerError(message: String?) {
        main.post { viewer.onError(message ?: "The 3D view could not be shown.") }
    }

    @JavascriptInterface
    fun onObjectSelected(id: String?) {
        // The page shows the item's details itself.
    }
}

@Composable
fun ViewerPane(scanId: String, version: Int, viewer: ViewerState, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            createWebView(context, viewer).also {
                viewer.webView = it
                viewer.load(scanId, version)
            }
        },
        update = { viewer.load(scanId, version) },
        onRelease = {
            viewer.released()
            it.destroy()
        },
    )
}

@SuppressLint("SetJavaScriptEnabled")
private fun createWebView(context: Context, viewer: ViewerState): WebView {
    // The page and the scans are served from the app's own storage under one https origin,
    // so the page needs no file access and nothing is fetched from the network.
    val loader = WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
        .addPathHandler("/scans/", WebViewAssetLoader.InternalStoragePathHandler(context, File(context.filesDir, "scans")))
        .build()
    val view = WebView(context)
    view.setBackgroundColor(0xFF14171C.toInt())
    view.settings.javaScriptEnabled = true
    view.settings.allowFileAccess = false
    view.settings.allowContentAccess = false
    view.settings.cacheMode = WebSettings.LOAD_NO_CACHE
    view.webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            loader.shouldInterceptRequest(request.url)

        // The view only ever shows the app's own page.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.url.host != WebViewAssetLoader.DEFAULT_DOMAIN
    }
    view.addJavascriptInterface(ViewerBridge(viewer), "AndroidBridge")
    return view
}
