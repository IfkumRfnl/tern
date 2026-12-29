package dev.terncode.feature.render

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Message
import android.view.MotionEvent
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.terncode.design.components.Text
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A page that an agent made. It has scripts and may load from the web, as T3 lets it; it has no access to the app, its files
 * or any machine, and it goes nowhere: a link opens outside. [bring] gives its file. [nested]: in the thread; made only when
 * the list has come to rest, because it costs a frame or two.
 */
@Composable
fun RenderedPage(theme: Theme, key: String, bring: suspend () -> File?, nested: Boolean, modifier: Modifier, onLink: (String) -> Unit) {
    var html by remember(key) { mutableStateOf<String?>(null) }
    var failed by remember(key) { mutableStateOf(false) }
    var round by remember(key) { mutableIntStateOf(0) }
    LaunchedEffect(key, round) {
        failed = false
        if (nested) delay(REST)
        val file = bring()
        html = withContext(Dispatchers.IO) { file?.takeIf { it.length() <= MOST }?.let { runCatching { it.readText() }.getOrNull() } }
        failed = html == null
    }
    val page = html
    Box(modifier, Alignment.Center) {
        when {
            failed -> Text("The page did not come. Tap to try again.", Type.bodyM, theme.text.secondary, Modifier.tap(theme) { round++ }.padding(16.dp))
            page == null -> Text("Loading…", Type.bodyM, theme.text.tertiary)
            else -> AndroidView({ context -> PageView(context, nested, onLink) { failed = true } }, Modifier.fillMaxSize(), onRelease = { it.destroy() }) { it.show(page, theme) }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
private class PageView(context: Context, private val nested: Boolean, private val onLink: (String) -> Unit, private val onGone: () -> Unit) : WebView(context) {
    private var shown: String? = null

    @Volatile
    private var bytes = ByteArray(0)
    private var themed: Theme? = null
    private var isLoaded = false
    private var theme: Theme? = null

    init {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setGeolocationEnabled(false)
        settings.setSupportMultipleWindows(true)
        settings.mediaPlaybackRequiresUserGesture = true
        isVerticalScrollBarEnabled = !nested
        isHorizontalScrollBarEnabled = !nested
        if (nested) overScrollMode = OVER_SCROLL_NEVER
        alpha = 0f
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.isForMainFrame && request.hasGesture() && isWeb(request.url)) onLink(request.url.toString())
                return request.isForMainFrame
            }

            /** Nothing of this phone or of the network it is in. */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url
                if (u.host == HOST) return if (request.isForMainFrame) WebResourceResponse("text/html", "utf-8", 200, "OK", RULES, ByteArrayInputStream(bytes)) else WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                return if (u.scheme == "data" || u.scheme == "blob" || u.scheme == "about" || (u.scheme == "https" && !isNear(u.host.orEmpty()))) null
                else WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageFinished(view: WebView, url: String) {
                isLoaded = true
                themed = null
                tell()
                view.animate().alpha(1f).setDuration(120).start()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                onGone()
                return true
            }
        }
        webChromeClient = object : WebChromeClient() {
            /** A link to a new window: it opens outside. */
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (!isUserGesture) return false
                val probe = WebView(view.context)
                view.postDelayed({ probe.destroy() }, 10_000)
                probe.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        if (isWeb(request.url)) onLink(request.url.toString())
                        v.stopLoading()
                        return true
                    }
                }
                (resultMsg.obj as WebViewTransport).webView = probe
                resultMsg.sendToTarget()
                return true
            }
        }
    }

    fun show(html: String, to: Theme) {
        theme = to
        setBackgroundColor(Color.Transparent.toArgb())
        if (shown != html) {
            shown = html
            isLoaded = false
            // Without an origin, as T3 serves it, and with rules that also hold for where a request is led to, and for sockets.
            bytes = html.toByteArray()
            loadUrl("https://$HOST/")
        } else tell()
    }

    private fun tell() {
        val t = theme ?: return
        if (!isLoaded || themed === t) return
        themed = t
        evaluateJavascript("window.postMessage(${message(t)}, '*');", null)
    }

    /** What is wider or higher than its frame takes the finger; a page that fits leaves it to the list. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (nested && event.actionMasked == MotionEvent.ACTION_DOWN && (canScrollHorizontally(1) || canScrollHorizontally(-1))) parent?.requestDisallowInterceptTouchEvent(true)
        return super.onTouchEvent(event)
    }

    private fun isWeb(u: Uri) = u.scheme == "https" || u.scheme == "http"
}

internal fun isNear(host: String): Boolean = host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") || '.' !in host || host.startsWith("[") || Regex("^[0-9.]+$").matches(host) || host.endsWith(".ts.net")

private fun css(c: Color): String = "#%02x%02x%02x".format((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())

/** The theme as a machine takes it, for pages that agents look at themselves. */
fun previewTheme(t: Theme): JsonObject = buildJsonObject {
    put("appearance", if (t.dark) "dark" else "light")
    put("colors", JsonObject(variables(t).filterValues { it.startsWith("#") }.mapValues { JsonPrimitive(it.value) }))
}

/** The colours of the app in T3's own names. */
private fun variables(t: Theme): Map<String, String> {
    val chart = if (t.dark) listOf("#2dd4bf", "#fbbf24", "#c084fc", "#fb7185", "#a3e635") else listOf("#0d9488", "#d97706", "#9333ea", "#e11d48", "#65a30d")
    val vars = linkedMapOf(
        "--background" to css(t.bg.base), "--foreground" to css(t.text.primary), "--muted" to css(t.bg.inset), "--muted-foreground" to css(t.text.secondary), "--card" to css(t.bg.raised), "--card-foreground" to css(t.text.primary),
        "--popover" to css(t.bg.raised), "--popover-foreground" to css(t.text.primary), "--secondary" to css(t.bg.inset), "--secondary-foreground" to css(t.text.primary), "--border" to css(t.stroke.strong), "--input" to css(t.stroke.strong),
        "--ring" to css(t.accent.fill), "--primary" to css(t.accent.fill), "--primary-foreground" to css(t.accent.onFill), "--accent" to css(t.accent.fill), "--accent-foreground" to css(t.accent.onFill), "--accent-surface" to css(t.bg.inset),
        "--accent-surface-foreground" to css(t.accent.text), "--destructive" to css(t.status.dangerText), "--destructive-foreground" to css(t.status.dangerText), "--destructive-surface" to css(t.bg.inset), "--warning" to css(t.status.warning),
        "--warning-foreground" to css(t.status.warning), "--warning-surface" to css(t.bg.inset), "--success" to css(t.status.success), "--success-foreground" to css(t.status.success), "--info" to css(t.accent.fill), "--info-foreground" to css(t.accent.text),
        "--code-background" to css(t.bg.inset), "--code-foreground" to css(t.text.primary), "--chart-1" to css(t.accent.fill), "--radius" to "0.625rem",
        "--font-sans" to "system-ui, sans-serif", "--font-mono" to "\"Roboto Mono\", monospace",
    )
    chart.forEachIndexed { i, c -> vars["--chart-${i + 2}"] = c }
    return vars
}

internal fun message(t: Theme): String {
    val vars = variables(t)
    return buildJsonObject {
        put("jsonrpc", "2.0")
        put("method", "ui/notifications/host-context-changed")
        put("params", buildJsonObject {
            put("theme", if (t.dark) "dark" else "light")
            put("styles", buildJsonObject { put("variables", JsonObject(vars.mapValues { JsonPrimitive(it.value) })) })
        })
    }.toString().replace("</", "<\\/")
}

private const val HOST = "page.render.invalid"
private val RULES = mapOf(
    "Content-Security-Policy" to "sandbox allow-scripts allow-popups; default-src https: data: blob: 'unsafe-inline' 'unsafe-eval'; connect-src https: wss: data: blob:; form-action 'none'; base-uri 'none'",
    "Cache-Control" to "no-store",
)
private const val REST = 250L
private const val MOST = 8L shl 20
