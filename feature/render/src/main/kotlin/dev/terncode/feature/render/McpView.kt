// The outer page follows apps/mobile/src/features/threads/mcpAppRelayDocument.ts of T3 Code at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.render

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.items
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What the phone does for an app. Main thread. */
interface McpPhone {
    /** The app's document, out of T3's store. */
    suspend fun document(resource: JsonObject): File?

    /** What the user says to it. */
    suspend fun allows(title: String, text: String, action: String): Boolean
    fun open(url: String): Boolean
    suspend fun send(text: String)
    suspend fun save(name: String, type: String, bytes: ByteArray): Boolean

    /** As large as the screen; null when it cannot be now. */
    val fullScreen: (() -> Unit)?
}

/** One app of a thread, which lives on while it is scrolled away. [large]: it has the screen. Main thread. */
@Stable
class McpModel(val app: McpApp, private val threadId: String, private val calls: MachineCalls, private val phone: McpPhone, private val scope: CoroutineScope, private val version: String, private val large: Boolean, private val onLeave: () -> Unit) {
    internal var height by mutableStateOf(HEIGHT)
    internal var state by mutableStateOf(McpState.Loading)
    internal var view: McpWeb? = null
    private var host: McpHost? = null
    private var width = 0
    private var high = 0
    private var theme: Theme? = null
    private var tool: JsonElement? = null
    private var crashes = 0

    private fun of(more: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("threadId", threadId)
        put("itemId", app.itemId)
        more()
    }

    internal fun themed(to: Theme) {
        if (theme === to) return
        theme = to
        host?.changed()
    }

    internal fun sized(w: Int, h: Int) {
        if (w == width && h == high) return
        width = w
        high = h
        host?.changed()
    }

    internal fun start(context: Context) {
        if (view != null || state == McpState.Closed) return
        state = McpState.Loading
        val web = McpWeb(context.applicationContext, large, ::received) { crashed() }
        view = web
        host = McpHost(app, version, Services(), scope, ::context, web::give)
        scope.launch {
            val file = phone.document(buildJsonObject {
                put("_tag", "attachment")
                put("attachmentId", app.attachmentId)
                put("fileName", app.tool.map { if (it.isLetterOrDigit() || it in "_.-") it else '-' }.joinToString("").take(80).ifEmpty { "app" } + ".html")
                put("mimeType", "text/html")
                put("disposition", "inline")
                put("renderIntent", "mcp-app")
            })
            val html = withContext(Dispatchers.IO) { file?.takeIf { it.length() <= MOST_HTML }?.let { runCatching { it.readBytes() }.getOrNull() } }
            if (view !== web) return@launch
            if (html == null) return@launch stop(McpState.Failed)
            web.show(html, app, theme?.dark == true)
            state = McpState.Shown
        }
        scope.launch { calls.ask("mcpApps.toolInfo", of { put("name", app.tool) }).value["tool"]?.let { if (it is JsonObject) tool = it; host?.changed() } }
        ask()
    }

    /** The call that made it: the thread has it without its input and output. */
    private fun ask() = scope.launch {
        val item = calls.ask("orchestration.getTurnItem", of()).value["item"]
        host?.tool(item["input"], item["output"]["result"])
    }

    /** The call has ended since. */
    fun again() {
        ask()
    }

    private fun received(message: JsonElement, touched: Boolean) {
        when (message.text("t3")) {
            "navigated" -> stop(McpState.Left)
            "unlinked" -> stop(McpState.Old)
            else -> host?.receive(message.toString(), touched)
        }
    }

    private fun crashed() {
        stop(if (++crashes > 1) McpState.Failed else McpState.Loading)
    }

    internal fun stop(to: McpState) {
        host?.end()
        host = null
        view?.destroy()
        view = null
        state = to
    }

    internal fun reopen(context: Context) {
        state = McpState.Loading
        start(context)
    }

    private fun leave(to: McpState, then: () -> Unit = {}) {
        val gone = host ?: return
        scope.launch {
            gone.tearDown()
            if (host === gone) stop(to)
            then()
        }
    }

    /** It is not shown any more, ever. */
    fun close() {
        val gone = host
        host = null
        val web = view
        view = null
        if (gone == null) web?.destroy()
        else scope.launch {
            gone.tearDown()
            web?.destroy()
        }
    }

    private fun context(): JsonObject = buildJsonObject {
        put("theme", if (theme?.dark == true) "dark" else "light")
        putJsonObject("styles") { put("variables", JsonObject(styles())) }
        put("displayMode", if (large) "fullscreen" else "inline")
        put("availableDisplayModes", buildJsonArray {
            add("inline")
            add("fullscreen")
        })
        putJsonObject("containerDimensions") {
            put("width", width)
            if (large) put("height", high) else put("maxHeight", MOST_HEIGHT)
        }
        put("platform", "mobile")
        put("locale", Locale.getDefault().toLanguageTag())
        put("timeZone", TimeZone.getDefault().id)
        put("userAgent", "t3-code/$version")
        putJsonObject("deviceCapabilities") {
            put("touch", true)
            put("hover", false)
        }
        sides(0, 0, 0, 0)
        tool?.let { t -> putJsonObject("toolInfo") { put("tool", t) } }
    }

    private fun styles(): Map<String, JsonElement> {
        val t = theme ?: return emptyMap()
        val mine = (Json.parseToJsonElement(message(t).replace("<\\/", "</"))["params"]["styles"]["variables"] as? JsonObject).orEmpty()
        return STYLES.mapNotNull { (to, from) -> mine[from]?.let { to to it } }.toMap()
    }

    private inner class Services : McpServices {
        private suspend fun ask(method: String, body: JsonObject, millis: Long = 120_000): JsonElement {
            val answer = calls.ask(method, body, millis)
            return (answer as? Answer.Given)?.value ?: throw McpRefusal(answer.trouble(calls.name) ?: "Request failed.")
        }

        override suspend fun callTool(name: String, arguments: JsonObject): JsonElement {
            val info = ask("mcpApps.toolInfo", of { put("name", name) })
            if (!info.flag("callable")) throw McpRefusal("This app cannot call that tool.")
            if (!info.flag("readOnly") && !phone.allows("Let ${app.server} run ${info.text("title") ?: name}?", PRETTY.encodeToString(JsonElement.serializer(), arguments), "Allow")) throw McpRefusal("Declined by the user.")
            return ask("mcpApps.callTool", of {
                put("name", name)
                put("arguments", arguments)
            })
        }

        override suspend fun readResource(uri: String): JsonElement = ask("mcpApps.readResource", of { put("uri", uri) })

        /** Nothing says that it was the user who touched a link. */
        override suspend fun openLink(url: String) {
            if (!phone.allows("Open a link from ${app.server}?", url, "Open")) throw McpRefusal("Declined by the user.")
            if (!phone.open(url)) throw McpRefusal("The link could not be opened.")
        }

        override suspend fun sendMessage(text: String) {
            if (!phone.allows("Send this message from ${app.server}?", text, "Send")) throw McpRefusal("Declined by the user.")
            phone.send(text)
        }

        override suspend fun updateContext(content: JsonArray?, structured: JsonObject?) {
            ask("mcpApps.updateModelContext", of {
                put("conversationThreadId", threadId)
                content?.let { put("content", it) }
                structured?.let { put("structuredContent", it) }
            })
        }

        override suspend fun display(mode: String, touched: Boolean): String {
            val go = phone.fullScreen
            if (mode == "fullscreen" && !large && touched && go != null) {
                go()
                leave(McpState.Away)
                return "fullscreen"
            }
            if (mode == "inline" && large) {
                leave(McpState.Closed, onLeave)
                return "inline"
            }
            return if (large) "fullscreen" else "inline"
        }

        override suspend fun download(files: List<McpFile>) {
            if (!phone.allows("Save a file from ${app.server}?", files.joinToString(", ") { it.name }, "Save")) throw McpRefusal("Declined by the user.")
            for (f in files) {
                var bytes = f.bytes
                var type = f.type
                if (bytes == null) {
                    val first = readResource(f.uri)["contents"].items.firstOrNull()
                    bytes = McpHost.bytes(first)
                    first.text("mimeType")?.let { type = it }
                }
                if (bytes == null) throw McpRefusal("${f.name} has no contents.")
                if (bytes.size > MOST_FILE) throw McpRefusal("${f.name} is too large to save.")
                if (!phone.save(f.name, type, bytes)) throw McpRefusal("It could not be saved.")
            }
        }

        override fun closed() = leave(McpState.Closed) { if (large) onLeave() }

        override fun sized(height: Double) {
            if (!large) this@McpModel.height = height.toInt().coerceIn(LEAST_HEIGHT, MOST_HEIGHT)
        }
    }

    internal companion object {
        const val HEIGHT = 420
        const val MOST_HEIGHT = 420
        const val LEAST_HEIGHT = 80
        const val MOST_HTML = 8L shl 20
        const val MOST_FILE = 25 shl 20
        val PRETTY = Json { prettyPrint = true }
        val STYLES = listOf(
            "--color-background-primary" to "--background", "--color-background-secondary" to "--card", "--color-background-tertiary" to "--muted", "--color-background-inverse" to "--foreground",
            "--color-background-info" to "--info", "--color-background-danger" to "--destructive-surface", "--color-background-warning" to "--warning-surface",
            "--color-text-primary" to "--foreground", "--color-text-secondary" to "--muted-foreground", "--color-text-tertiary" to "--muted-foreground", "--color-text-inverse" to "--background",
            "--color-text-info" to "--info-foreground", "--color-text-danger" to "--destructive-foreground", "--color-text-success" to "--success-foreground", "--color-text-warning" to "--warning-foreground",
            "--color-border-primary" to "--border", "--color-border-secondary" to "--input", "--color-border-danger" to "--destructive", "--color-ring-primary" to "--ring",
            "--font-sans" to "--font-sans", "--font-mono" to "--font-mono", "--border-radius-md" to "--radius",
        )
    }
}

internal enum class McpState { Loading, Shown, Failed, Left, Old, Closed, Away }

@Composable
fun McpAppView(theme: Theme, model: McpModel, modifier: Modifier, large: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val density = LocalDensity.current
    LaunchedEffect(model) {
        // As a page: made when the list has come to rest.
        kotlinx.coroutines.delay(if (large) 0 else 250)
        model.start(context)
    }
    LaunchedEffect(model, model.state) { if (model.state == McpState.Loading) model.start(context) }
    model.themed(theme)
    val name = model.app.server
    Box((if (large) modifier else modifier.fillMaxWidth().height(model.height.dp)).onSizeChanged { model.sized((it.width / density.density).toInt(), (it.height / density.density).toInt()) }, Alignment.Center) {
        val view = model.view
        when (model.state) {
            McpState.Loading -> Text("Loading…", Type.bodyM, theme.text.tertiary)
            McpState.Shown -> if (view != null) AndroidView({ view.also { v -> (v.parent as? ViewGroup)?.removeView(v) } }, Modifier.fillMaxSize())
            McpState.Failed -> Words(theme, "The app of $name did not come", "Try again") { model.reopen(context) }
            McpState.Left -> Words(theme, "The app of $name left its page and was stopped", "Show it again") { model.reopen(context) }
            McpState.Old -> Words(theme, "The app of $name needs a newer T3 Code on its machine", null) { }
            McpState.Closed -> Words(theme, "The app of $name was closed", "Show it") { model.reopen(context) }
            McpState.Away -> Words(theme, "The app of $name has the whole screen", "Show it here") { model.reopen(context) }
        }
    }
}

@Composable
private fun Words(theme: Theme, words: String, action: String?, onTap: () -> Unit) = Column(Modifier.padding(16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
    Text(words, Type.bodyM, theme.text.secondary)
    if (action != null) Button(theme, action, small = true, onClick = onTap)
}

/**
 * The frame of an app. The app's document is in a frame without an origin of its own; the page around it relays what that
 * document says, marked with a secret that only the page knows.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
internal class McpWeb(context: Context, private val large: Boolean, private val onMessage: (JsonElement, Boolean) -> Unit, private val onGone: () -> Unit) : WebView(context) {
    private val secret = UUID.randomUUID().toString()

    @Volatile
    private var html = ByteArray(0)

    init {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setGeolocationEnabled(false)
        settings.setSupportMultipleWindows(false)
        settings.mediaPlaybackRequiresUserGesture = true
        setBackgroundColor(Color.Transparent.toArgb())
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        if (!large) overScrollMode = OVER_SCROLL_NEVER
        addJavascriptInterface(Bridge(), "TernBridge")
        webViewClient = object : WebViewClient() {
            /** The page itself goes nowhere; what the app's frame does is the sandbox's matter. */
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url
                if (u.host == APP) return WebResourceResponse("text/html", "utf-8", 200, "OK", HEADERS, ByteArrayInputStream(html))
                return if (u.scheme == "data" || u.scheme == "blob" || u.scheme == "about" || (u.scheme == "https" || u.scheme == "wss") && !isNear(u.host.orEmpty()) && u.host != PAGE) null
                else WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                onGone()
                return true
            }
        }
    }

    fun show(html: ByteArray, app: McpApp, dark: Boolean) {
        this.html = html
        loadDataWithBaseURL("https://$PAGE/", relay("https://$APP/app.html?t3-color-scheme=${if (dark) "dark" else "light"}", allow(app.permissions), secret), "text/html", "utf-8", null)
    }

    fun give(message: JsonObject) = evaluateJavascript("window.__t3McpAppReceive&&window.__t3McpAppReceive(${message.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")});", null)

    private inner class Bridge {
        /** On a thread of the browser's; any frame can call it, so what has no secret is nothing. */
        @JavascriptInterface
        fun postMessage(text: String) {
            if (text.length > MOST) return
            val envelope = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return
            if (envelope.text("secret") != secret) return
            val message = envelope["message"] as? JsonObject ?: return
            val touched = envelope.flag("active")
            post { onMessage(message, touched) }
        }
    }

    /** What can scroll in itself takes the finger; else it is the list's. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!large && event.actionMasked == MotionEvent.ACTION_DOWN && (canScrollHorizontally(1) || canScrollHorizontally(-1))) parent?.requestDisallowInterceptTouchEvent(true)
        return super.onTouchEvent(event)
    }

    internal companion object {
        private const val APP = "app.tern.invalid"
        private const val PAGE = "page.tern.invalid"
        private const val MOST = 2 shl 20
        private val HEADERS = mapOf("Content-Security-Policy" to "sandbox allow-scripts allow-forms", "Cache-Control" to "no-store", "Access-Control-Allow-Origin" to "*")

        fun allow(permissions: JsonElement?): String = listOf("camera" to "camera", "microphone" to "microphone", "geolocation" to "geolocation", "clipboardWrite" to "clipboard-write").filter { permissions[it.first] is JsonObject }.joinToString("; ") { it.second }

        private fun attribute(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")

        fun relay(src: String, allow: String, secret: String) = """<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
<style>html,body{margin:0;height:100%;background:transparent}iframe{border:0;display:block;width:100%;height:100%}</style></head>
<body><iframe id="app" sandbox="allow-scripts allow-forms" allow="${attribute(allow)}"></iframe>
<script>(function(){var frame=document.getElementById("app"),secret=${JsonPrimitive(secret)},loads=0,live=true;
var send=function(m){var u=navigator.userActivation;TernBridge.postMessage(JSON.stringify({secret:secret,active:!!(u&&u.isActive)&&document.activeElement===frame,message:m}));};
frame.addEventListener("load",function(){loads+=1;if(loads>1&&live){live=false;send({t3:"navigated"});}});
var port=null,unconfirmed=Object.create(null),waiting=0,probe=0;
window.addEventListener("message",function(e){if(!live||e.source!==frame.contentWindow)return;
if(!port){if(e.data&&e.data.t3==="t3-mcp-app-document"&&e.ports[0]){port=e.ports[0];
port.onmessage=function(r){var k=r.data&&r.data.alive;if(live&&k in unconfirmed){var m=unconfirmed[k];delete unconfirmed[k];waiting-=1;send(m);}};}else{live=false;send({t3:"unlinked"});}return;}
if(waiting<256){unconfirmed[probe]=e.data;waiting+=1;port.postMessage({alive:probe++});}});
window.__t3McpAppReceive=function(m){if(live&&port)port.postMessage({message:m,origin:location.origin});};
frame.src=${JsonPrimitive(src)};})();</script></body></html>"""
    }
}
