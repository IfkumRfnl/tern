// Ported from T3 Code apps/mobile/src/features/files/WorkspaceFileWebPreview.tsx (DocumentWebPreview) at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.feature.files

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.terncode.design.components.Text
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An HTML file as T3 shows it: its scripts run, it loads from the web, and with [page] (its path in the workspace) what lies
 * beside it comes through the machine ([load]). Another page of the workspace opens in place, with Back; a PDF, any other file
 * and another site go to [onLink]. It has no access to the app, its files or its keys.
 */
@Composable
internal fun WebPreview(theme: Theme, html: String, modifier: Modifier, page: String? = null, load: suspend (String) -> File? = { null }, onLink: (HtmlPreview.Link) -> Unit = {}) {
    var progress by remember { mutableFloatStateOf(0f) }
    var trouble by remember { mutableStateOf<String?>(null) }
    var goesBack by remember { mutableStateOf(false) }
    var isThere by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<PageView?>(null) }
    BackHandler(goesBack) { view?.goBack() }
    // A view that had the focus hands it on as it goes: to the search of the files behind it, which opens the keyboard.
    val focus = LocalFocusManager.current
    DisposableEffect(focus) { onDispose { focus.clearFocus() } }
    Box(modifier) {
        AndroidView(
            { context -> PageView(context, page ?: ALONE, load, onLink, { progress = it }, { trouble = it }, { isThere = true }) { goesBack = it }.also { view = it } },
            Modifier.fillMaxSize(), onRelease = { it.end() },
        ) { it.show(html) }
        // Until the page is there: white paper would flash before a dark one.
        if (!isThere) Spacer(Modifier.fillMaxSize().background(theme.bg.base))
        Column(Modifier.fillMaxWidth()) {
            if (progress > 0f && progress < 1f) Spacer(Modifier.fillMaxWidth(progress).height(2.dp).background(theme.accent.fill))
            trouble?.let {
                Column(Modifier.fillMaxWidth().background(theme.bg.raised).padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text("Preview failed", Type.labelL, theme.text.primary)
                    Text(it, Type.labelM, theme.text.secondary)
                }
            }
        }
    }
}

/** Where a file stands that is in no workspace. */
private const val ALONE = "page.html"

@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
private class PageView(
    context: Context,
    private val page: String,
    private val load: suspend (String) -> File?,
    private val onLink: (HtmlPreview.Link) -> Unit,
    private val onProgress: (Float) -> Unit,
    private val onTrouble: (String?) -> Unit,
    private val onThere: () -> Unit,
    private val onBack: (Boolean) -> Unit,
) : WebView(context) {
    private var shown: String? = null

    @Volatile
    private var bytes = ByteArray(0)
    private val address = HtmlPreview.baseOf(page)

    init {
        // A page that says nothing of its colours is written for white paper.
        setBackgroundColor(android.graphics.Color.WHITE)
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setSupportMultipleWindows(false)
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val link = HtmlPreview.linkOf(request.url.toString())
                if (link is HtmlPreview.Link.File && (link.path == page || HtmlPreview.isPage(link.path) && HtmlPreview.served(page, request.url.toString()) != null)) return false
                if (link != null) view.post { onLink(link) }
                return true
            }

            // Not on the main thread: a workspace file may wait for the machine here.
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (!HtmlPreview.isOwn(url)) return null
                if (url.substringBefore('#').substringBefore('?') == address) return answer(page, ByteArrayInputStream(bytes))
                val path = HtmlPreview.served(page, url) ?: return missing()
                val file = runBlocking { withTimeoutOrNull(30_000) { load(path) } } ?: return missing()
                return try {
                    answer(path, file.inputStream())
                } catch (_: IOException) {
                    missing()
                }
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                onTrouble(null)
                onProgress(0.05f)
            }

            override fun onPageCommitVisible(view: WebView, url: String) = onThere()

            override fun onPageFinished(view: WebView, url: String) {
                onProgress(0f)
                onThere()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = onBack(view.canGoBack())

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) onTrouble(error.description?.toString().orEmpty().ifEmpty { FAILED })
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) onTrouble(FAILED)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                (view.parent as? ViewGroup)?.removeView(view)
                onProgress(0f)
                onTrouble(FAILED)
                return true
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, at: Int) = onProgress(at / 100f)

            override fun onShowCustomView(video: View, callback: CustomViewCallback) = fill(video, callback)

            override fun onHideCustomView() = unfill()
        }
        setDownloadListener { url, _, _, _, _ -> HtmlPreview.linkOf(url)?.let(onLink) }
    }

    private fun answer(path: String, from: InputStream) =
        WebResourceResponse(HtmlPreview.typeOf(path), if (HtmlPreview.isText(path)) "utf-8" else null, 200, "OK", HtmlPreview.rules(path), from)

    private fun missing() = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    fun show(html: String) {
        if (shown == html) return
        shown = html
        bytes = html.toByteArray()
        loadUrl(address)
    }

    // A video over the whole screen.

    private var filling: Pair<View, WebChromeClient.CustomViewCallback>? = null

    private fun fill(video: View, callback: WebChromeClient.CustomViewCallback) {
        val root = activityOf(context)?.window?.decorView as? ViewGroup ?: return callback.onCustomViewHidden()
        unfill()
        filling = video to callback
        video.setBackgroundColor(android.graphics.Color.BLACK)
        root.addView(video, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        onBack(true)
    }

    private fun unfill() {
        val (video, callback) = filling ?: return
        filling = null
        (video.parent as? ViewGroup)?.removeView(video)
        callback.onCustomViewHidden()
        onBack(canGoBack())
    }

    /** Back ends a video that fills the screen, else it is a page back. */
    override fun goBack() = if (filling != null) unfill() else super.goBack()

    fun end() {
        unfill()
        destroy()
    }

    private companion object {
        const val FAILED = "The file could not be rendered."

        tailrec fun activityOf(context: Context?): Activity? = when (context) {
            is Activity -> context
            is ContextWrapper -> activityOf(context.baseContext)
            else -> null
        }
    }
}
