package dev.terncode.feature.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import dev.terncode.calls.MachineCalls
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.TextField
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.ToastAction
import dev.terncode.design.page.Choice
import dev.terncode.design.page.PageFailed
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import java.io.File
import java.net.URI
import java.util.concurrent.Executor

/** What the pages need of the app. */
interface BrowserHost {
    fun external(address: String)
    fun copy(text: String)
    fun share(text: String)

    /** Puts words into the thread's message; null where there is no thread. */
    val quote: ((String) -> Unit)?

    /** The phone's clipboard as text, when it has some. */
    fun clipboard(): String?

    /** A new file another app may read, named [name]; null when there is no room. */
    fun keep(name: String): File?

    /** Offers [file] to save or share. */
    fun share(file: File)

    /** Shows a file of this phone in the app's file viewer (a tab's PDF). */
    fun view(file: File) = share(file)
}

/** The proxy belongs to the process: one page has it, the one in front. Main thread. */
private object Owner {
    private val turns = ProxyTurns<LocalModel>()

    /** Null at the start of a process: what the last one kept is not known to be this machine's. */
    private var machine: String? = null

    fun take(model: LocalModel, apply: (turn: Int) -> Unit) {
        val before = turns.now
        val turn = turns.take(model) ?: return
        before?.blank()
        // What one machine's localhost kept is nothing for another's.
        if (machine != model.calls.environmentId) {
            CookieManager.getInstance().removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
        }
        machine = model.calls.environmentId
        apply(turn)
    }

    fun ready(turn: Int) = turns.ready(turn)

    fun mayLoad(model: LocalModel) = turns.mayLoad(model)

    fun leave(model: LocalModel) {
        if (!turns.leave(model)) return
        runCatching { ProxyController.getInstance().clearProxyOverride(Executor { it.run() }) { } }
    }
}

/** One address of the machine's localhost, or of the web, in a page of this phone. Main thread. */
@Stable
class LocalModel(val calls: MachineCalls, start: String) : AutoCloseable {
    var address by mutableStateOf(start)
    var title by mutableStateOf("")
    var loading by mutableStateOf(true)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var trouble by mutableStateOf("")
    internal var view: WebView? = null

    /** A port the page wants besides those it is known to; 0 when none. */
    var wants by mutableIntStateOf(0)

    fun allow(port: Int) {
        tunnel?.ports?.add(port)
        wants = 0
        if (Owner.mayLoad(this)) view?.reload()
    }

    /** A page that stopped working is made anew. */
    internal var round by mutableIntStateOf(0)
    private var tunnel: Tunnel? = null

    /** Null when this phone's WebView cannot do it. */
    internal fun begin(context: Context): WebView? {
        view?.let { return it }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) || !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)) return null
        val t = Tunnel(calls, { port -> view?.post { wants = port } }) { port, why ->
            view?.post {
                // Another server that a page asks for may well be off: only its own counts.
                if (port == portOf(address)) trouble = when (why) {
                    TunnelTrouble.Port -> "Nothing answers at that port on ${calls.name}."
                    TunnelTrouble.Off -> "${calls.name} does not share its localhost. It is switched on in Settings, Maintenance, Previews on the phone."
                    TunnelTrouble.Machine -> "${calls.name} cannot be reached."
                }
            }
        }
        tunnel = t
        val page = make(context, t)
        view = page
        return page
    }

    /** It is seen, or not any more. */
    internal fun front(on: Boolean) {
        val page = view ?: return
        if (!on) return page.onPause()
        page.onResume()
        val t = tunnel ?: return
        Owner.take(this) { turn -> apply(page, t, turn) }
    }

    /** Another page has the proxy now: what this one would ask for would go to the wrong place. */
    internal fun blank() {
        tunnel?.isOpen = false
        view?.stopLoading()
        view?.loadUrl("about:blank")
    }

    private fun apply(page: WebView, t: Tunnel, turn: Int) {
        // Only the machine's localhost goes through it; everything else as always. The rule that removes the implicit ones would win over these: it stays away.
        val proxy = ProxyConfig.Builder().addProxyRule("socks://127.0.0.1:${t.port}").addBypassRule("localhost").addBypassRule("*.localhost").addBypassRule("127.0.0.1").addBypassRule("[::1]").setReverseBypassEnabled(true).build()
        ProxyController.getInstance().setProxyOverride(proxy, Executor { it.run() }) {
            // To the address of then: another may have been typed meanwhile.
            page.post { if (Owner.ready(turn)) go(address) }
        }
    }

    /** The browser's process is gone. */
    private fun crashed() {
        val gone = view ?: return
        view = null
        tunnel?.close()
        tunnel = null
        Owner.leave(this)
        (gone.parent as? android.view.ViewGroup)?.removeView(gone)
        gone.destroy()
        trouble = "The page stopped working."
        loading = false
    }

    /** Again, by the user's tap: one that crashed is not loaded again by itself, or it crashes for ever. */
    fun again() {
        if (view == null) round++ else go(address)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun make(context: Context, t: Tunnel) = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mediaPlaybackRequiresUserGesture = true
        webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, text: String?) {
                this@LocalModel.title = text.orEmpty()
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val to = request.url.toString()
                // A page of the web does not lead to the machine's localhost by itself.
                if (request.isForMainFrame && isLocal(to) && !isLocal(address) && !request.hasGesture()) return true
                if (request.isForMainFrame) know(t, to)
                // Other apps' addresses are not followed by a page.
                return request.url.scheme != "http" && request.url.scheme != "https" && request.url.scheme != "about"
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                crashed()
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (t.isOpen && isLocal(request.url.toString())) t.ports += portOf(request.url.toString())
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                know(t, url)
                trouble = ""
                loading = true
                sync(view, url)
            }

            override fun onPageFinished(view: WebView, url: String) {
                loading = false
                sync(view, url)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = sync(view, url)

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && trouble.isEmpty()) trouble = "The page did not load: ${error.description}"
            }

            /** A server on the machine itself may well have made its own certificate; everywhere else it counts. */
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                if (hostOf(error.url)?.let { Tunnel.isLocal(it) } == true) handler.proceed() else handler.cancel()
            }
        }
    }

    private fun sync(view: WebView, url: String) {
        if (url != "about:blank" && Owner.mayLoad(this)) address = url
        canGoBack = view.canGoBack()
        canGoForward = view.canGoForward()
    }

    /** A machine's localhost is there for its own pages alone. */
    private fun know(t: Tunnel, url: String) {
        if (!Owner.mayLoad(this)) return
        val own = isLocal(url)
        if (!own) t.ports.clear() else t.ports += portOf(url)
        t.isOpen = own
    }

    private fun isLocal(url: String) = hostOf(url)?.let { Tunnel.isLocal(it) } == true

    /** At once, or when the proxy is this page's: before that the phone's own localhost would answer, or another machine's. */
    fun go(to: String) {
        val url = addressOf(to)
        tunnel?.let { know(it, url) }
        trouble = ""
        loading = true
        address = url
        if (Owner.mayLoad(this)) view?.loadUrl(url)
    }

    /** Not from the empty page to the one before it while the proxy is another's. */
    internal fun back() {
        if (Owner.mayLoad(this)) view?.goBack()
    }

    fun clear() {
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        view?.clearCache(true)
        if (Owner.mayLoad(this)) view?.reload()
    }

    override fun close() {
        view?.let {
            it.stopLoading()
            it.destroy()
        }
        view = null
        tunnel?.close()
        tunnel = null
        Owner.leave(this)
    }
}

internal fun portOf(url: String): Int = runCatching { URI(url).let { if (it.port > 0) it.port else if (it.scheme == "https") 443 else 80 } }.getOrDefault(0)

internal fun hostOf(url: String): String? = runCatching { URI(url).host }.getOrNull()

/** What was typed as an address: a port, a host with one, an address, or else words to search for (T3 `resolveAddressBarInput`). */
internal fun addressOf(typed: String): String {
    val t = typed.trim()
    return when {
        t.toIntOrNull() in 1..65535 -> "http://localhost:$t/"
        t.startsWith(":") && t.drop(1).takeWhile { it.isDigit() }.toIntOrNull() in 1..65535 -> "http://localhost$t"
        "://" in t -> t
        t.startsWith("localhost") || t.startsWith("127.0.0.1") -> "http://$t"
        t.isEmpty() || isAddress(t) -> "https://$t"
        else -> "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(t, "UTF-8").replace("+", "%20")
    }
}

/** `example.com/a b` is words, and so are `std::vector` and `re:invent`. */
private fun isAddress(t: String): Boolean {
    if (t.any { it.isWhitespace() }) return false
    val place = t.removePrefix("//").takeWhile { it !in "/?#" }
    if ('@' in place) return false
    if (place.startsWith("[")) return true
    val host = place.replace(Regex(":\\d+$"), "")
    return ':' !in host && host.isNotEmpty() && (host.length < place.length || host.trimEnd('.').split('.').let { p -> p.size > 1 && p.none { it.isEmpty() } })
}

internal val AddressKeys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go)

@Composable
fun LocalPage(theme: Theme, model: LocalModel, overlays: Overlays, host: BrowserHost, front: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val page = remember(model, model.round) { model.begin(context) }
    LaunchedEffect(page, front) { model.front(front) }
    LaunchedEffect(model.wants) { if (model.wants > 0) overlays.toast("The page wants port ${model.wants} of ${model.calls.name} too", ToastAction("Allow") { model.allow(model.wants) }) }
    val field = rememberTextFieldState(model.address)
    LaunchedEffect(model.address) { field.setTextAndPlaceCursorAtEnd(model.address) }
    BackHandler(model.canGoBack) { model.back() }
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, model.title.ifEmpty { hostOf(model.address) ?: "Browser" }, onBack = onBack, end = {
            IconButton(theme, Icons.More, "More") {
                val all = buildList<Choice<() -> Unit>> {
                    host.quote?.let { q -> add(Choice({ q("${model.address} "); overlays.toast("In the thread's message") }, "Put the address into the message", icon = Icons.Compose)) }
                    add(Choice({ host.copy(model.address) }, "Copy the address", icon = Icons.Copy))
                    if (hostOf(model.address)?.let { !Tunnel.isLocal(it) } == true) {
                        add(Choice({ host.external(model.address) }, "Open in the browser", icon = Icons.Globe))
                        add(Choice({ host.share(model.address) }, "Share", icon = Icons.Share))
                    }
                    add(Choice({ overlays.confirm("Forget what pages kept?", "Cookies and other data of all pages that were opened here.", "Forget") { model.clear() } }, "Clear site data", icon = Icons.Trash))
                }
                overlays.choose("Browser", all, find = false) { it() }
            }
        })
        HairlineProgress(theme, model.loading && model.trouble.isEmpty())
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            if (page == null) PageWords(theme, "This phone's WebView cannot show the localhost of another machine. Update Android System WebView.")
            else key(page) { AndroidView({ page.also { (it.parent as? android.view.ViewGroup)?.removeView(it) }.apply { setBackgroundColor(android.graphics.Color.WHITE) } }, Modifier.fillMaxSize()) }
            if (model.trouble.isNotEmpty()) Column(Modifier.fillMaxSize().surface(theme.bg.base)) { PageFailed(theme, model.trouble) { model.again() } }
        }
        Row(Modifier.fillMaxWidth().surface(theme.bg.raised).windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)).padding(horizontal = 8.dp, vertical = 6.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
            IconButton(theme, Icons.Back, "Back in the page", color = if (model.canGoBack) theme.text.primary else theme.text.tertiary) { if (model.canGoBack) model.back() }
            TextField(theme, field, "Port or address", Modifier.weight(1f), onDone = { model.go(field.text.toString()) }, keyboard = AddressKeys)
            IconButton(theme, Icons.Refresh, "Load again") { model.go(model.address) }
        }
    }
}
