package dev.terncode.feature.render

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.well
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Diagrams and formulas as pictures. One hidden page of the app's own draws them, one at a time; it loads nothing from
 * anywhere, and goes when nothing was drawn for a minute. Main thread.
 */
class Diagrams {
    private class Key(val isMath: Boolean, val source: String, val dark: Boolean) {
        override fun equals(other: Any?) = other is Key && isMath == other.isMath && dark == other.dark && source == other.source
        override fun hashCode() = (source.hashCode() * 31 + isMath.hashCode()) * 31 + dark.hashCode()
    }

    private val ready = object : LruCache<Key, ImageBitmap>(MOST_BYTES) {
        override fun sizeOf(key: Key, value: ImageBitmap) = value.width * value.height * 4
    }
    private val failed = HashSet<Key>()
    private val turn = Mutex()
    private var page: WebView? = null
    private var isLoaded = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var idle: Job? = null

    fun now(isMath: Boolean, source: String, dark: Boolean): ImageBitmap? = ready[Key(isMath, source, dark)]

    /** Null when it cannot be drawn: then its source is what there is. */
    suspend fun draw(activity: Activity, isMath: Boolean, source: String, dark: Boolean): ImageBitmap? {
        val key = Key(isMath, source, dark)
        ready[key]?.let { return it }
        if (key in failed || source.length > MOST_SOURCE) return null
        try {
            return turn.withLock {
                ready[key] ?: withTimeoutOrNull(PATIENCE) { Made(make(activity, key)) }.let { made ->
                    // A page that did not answer is no fault of the source.
                    if (made == null) drop() else if (made.picture == null) failed += key else ready.put(key, made.picture)
                    made?.picture
                }
            }
        } finally {
            rest()
        }
    }

    private class Made(val picture: ImageBitmap?)

    private fun rest() {
        idle?.cancel()
        idle = scope.launch {
            delay(IDLE)
            turn.withLock { drop() }
        }
    }

    private fun drop() {
        page?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        page = null
        isLoaded = false
    }

    private suspend fun make(activity: Activity, key: Key): ImageBitmap? {
        val view = page?.takeIf { it.context === activity } ?: run {
            drop()
            open(activity).also { page = it }
        }
        while (!isLoaded) {
            if (page !== view) return null
            delay(20)
        }
        val density = view.resources.displayMetrics.density
        place(view, (WIDTH * density).toInt(), (HEIGHT * density).toInt())
        view.evaluateJavascript("start(${JsonPrimitive(if (key.isMath) "math" else "mermaid")}, ${quoted(key.source)}, ${key.dark})", null)
        var size: Pair<Double, Double>? = null
        while (size == null) {
            delay(30)
            if (page !== view) return null
            val json = ask(view, "JSON.stringify(result())")?.let { runCatching { Json.parseToJsonElement(Json.parseToJsonElement(it).let { e -> (e as JsonPrimitive).content }) as? JsonObject }.getOrNull() } ?: continue
            if ("error" in json) return null
            val w = (json["w"] as? JsonPrimitive)?.doubleOrNull ?: continue
            val h = (json["h"] as? JsonPrimitive)?.doubleOrNull ?: continue
            size = w to h
        }
        val scale = min(1.0, min(MOST_SIDE / (size.first * density), MOST_SIDE / (size.second * density)))
        val w = max(1, ceil(size.first * density).toInt())
        val h = max(1, ceil(size.second * density).toInt())
        place(view, w, h)
        suspendCancellableCoroutine { waiting ->
            view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (waiting.isActive) waiting.resume(Unit)
                }
            })
        }
        delay(32)
        val bitmap = Bitmap.createBitmap(max(1, (w * scale).toInt()), max(1, (h * scale).toInt()), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale.toFloat(), scale.toFloat())
        view.draw(canvas)
        return bitmap.asImageBitmap()
    }

    private suspend fun ask(view: WebView, code: String): String? = suspendCancellableCoroutine { waiting -> view.evaluateJavascript(code) { if (waiting.isActive) waiting.resume(it) } }

    private fun quoted(s: String) = JsonPrimitive(s).toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029").replace("</", "<\\/")

    private fun place(view: WebView, w: Int, h: Int) {
        view.layoutParams = FrameLayout.LayoutParams(w, h)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(activity: Activity) = WebView(activity).apply {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        settings.textZoom = 100
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = false
        settings.setSupportZoom(false)
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(0)
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // It has to be in the window to be drawn; nobody sees it there.
        translationX = 100_000f
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val path = request.url.path.orEmpty().trimStart('/')
                val none = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                if (request.url.host != HOST || ".." in path) return none
                if (path.isEmpty()) return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(PAGE.toByteArray()))
                val type = when (path.substringAfterLast('.')) {
                    "js" -> "text/javascript"
                    "css" -> "text/css"
                    "woff2" -> "font/woff2"
                    else -> return none
                }
                return runCatching { WebResourceResponse(type, "utf-8", activity.assets.open("diagrams/$path")) }.getOrDefault(none)
            }

            override fun onPageFinished(view: WebView, url: String) {
                isLoaded = true
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (page === view) drop() else view.destroy()
                return true
            }
        }
        activity.findViewById<ViewGroup>(android.R.id.content).addView(this, FrameLayout.LayoutParams(1, 1))
        // Its size is there before the page: the page takes its scale from it.
        val density = resources.displayMetrics.density
        place(this, (WIDTH * density).toInt(), (HEIGHT * density).toInt())
        // What comes out of the app's assets is no load from the network.
        settings.blockNetworkLoads = false
        loadUrl("https://$HOST/")
    }

    private companion object {
        const val HOST = "diagrams.tern.invalid"
        const val PATIENCE = 12_000L
        const val IDLE = 60_000L
        const val MOST_BYTES = 24 shl 20
        const val MOST_SOURCE = 40_000
        const val MOST_SIDE = 3_000.0
        const val WIDTH = 900
        const val HEIGHT = 700
        const val PAGE = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,minimum-scale=1,maximum-scale=1,user-scalable=no">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; font-src 'self'; img-src data:">
<link rel="stylesheet" href="katex.min.css">
<style>html,body{margin:0;background:transparent;overflow:hidden}#out{display:inline-block;padding:6px}#out svg{max-width:none!important;display:block}.katex-display{margin:0!important}.katex{font-size:20px}</style></head>
<body><div id="out"></div><script src="katex.min.js"></script><script src="mermaid.min.js"></script><script>
let state=null,round=0;
function result(){return state}
async function start(kind,source,dark){
  const mine=++round;state=null;const out=document.getElementById('out');out.innerHTML='';
  document.body.style.color=dark?'#ededef':'#17171a';
  try{
    if(kind==='math'){katex.render(source,out,{displayMode:true,throwOnError:true,trust:false,maxSize:20,maxExpand:500,output:'html'});}
    else{
      mermaid.initialize({startOnLoad:false,securityLevel:'strict',theme:dark?'dark':'neutral',themeVariables:{edgeLabelBackground:dark?'#141416':'#ffffff'},fontFamily:'sans-serif',flowchart:{useMaxWidth:false},sequence:{useMaxWidth:false},gantt:{useMaxWidth:false},class:{useMaxWidth:false},state:{useMaxWidth:false},er:{useMaxWidth:false},pie:{useMaxWidth:false},journey:{useMaxWidth:false}});
      const r=await mermaid.render('d'+mine,source);if(mine!==round)return;out.innerHTML=r.svg;
      const svg=out.querySelector('svg');const box=svg.viewBox.baseVal;if(box&&box.width){svg.setAttribute('width',box.width);svg.setAttribute('height',box.height);}
    }
    await document.fonts.ready;const b=out.getBoundingClientRect();
    if(mine===round)state={w:Math.max(1,b.width),h:Math.max(1,b.height)};
  }catch(e){if(mine===round)state={error:1};}
}
</script></body></html>"""
    }
}

/** The picture of a diagram or a formula, once there is one; [plain] until then, and when it cannot be drawn. */
@Composable
fun Drawing(theme: Theme, desk: Diagrams, activity: Activity, isMath: Boolean, source: String, modifier: Modifier, onOpen: () -> Unit, onSource: () -> Unit, plain: @Composable () -> Unit) {
    var picture by remember(source, theme.dark) { mutableStateOf(desk.now(isMath, source, theme.dark)) }
    LaunchedEffect(source, theme.dark) {
        if (picture == null) {
            delay(REST)
            picture = desk.draw(activity, isMath, source, theme.dark)
        }
    }
    val shown = picture ?: return plain()
    val wide = modifier.fillMaxWidth().padding(horizontal = 16.dp)
    if (isMath) {
        Box(wide, Alignment.Center) {
            Image(shown, "Formula", Modifier.tap(theme, label = "Open") { onOpen() }.fillMaxWidth().heightIn(max = 220.dp), contentScale = ContentScale.Inside)
        }
        return
    }
    // As a block of code: its name and buttons over a line, then the picture (T3 MermaidCodeBlock).
    Column(wide.surface(theme.well, theme.edge, Radius.input)) {
        Row(Modifier.fillMaxWidth().height(HEAD).padding(start = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Mermaid", Type.labelS, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
            Row(Modifier.wrapContentHeight(unbounded = true)) {
                IconButton(theme, Icons.Code, "Show the source", Modifier.offset(x = 4.dp), size = 18.dp, onClick = onSource)
                CopySource(theme, source)
            }
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(theme.stroke.subtle))
        Image(shown, "Diagram", Modifier.tap(theme, label = "Open") { onOpen() }.padding(12.dp).fillMaxWidth().heightIn(max = 460.dp), contentScale = ContentScale.Fit)
    }
}

@Composable
private fun CopySource(theme: Theme, source: String) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }
    if (copied) LaunchedEffect(Unit) {
        delay(COPIED)
        copied = false
    }
    IconButton(theme, if (copied) Icons.Check else Icons.Copy, if (copied) "Copied" else "Copy the source", size = 18.dp, color = if (copied) theme.status.success else theme.text.secondary) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Diagram", source))
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        copied = true
    }
}

private const val COPIED = 1_500L

/** The head of a block of code in a message. */
private val HEAD = 36.dp

private const val REST = 350L
