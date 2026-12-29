// The artifacts of a pull request's revision, ported from T3 Code packages/client-runtime/src/state/pullRequests.ts
// (pullRequestArtifactPage), packages/shared/src/pullRequestArtifact.ts (pullRequestArtifactDocument) and
// apps/mobile/src/features/pull-requests/PullRequestRouteScreen.tsx (PullRequestArtifacts, HtmlArtifact) at bd8b92385
// (MIT, see NOTICE).
package dev.terncode.feature.pulls

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Loaded
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.here
import dev.terncode.design.page.loaded
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.prose.Prose
import dev.terncode.feature.prose.ProseText
import java.io.ByteArrayInputStream
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Immutable
class Artifact(val number: Int, val name: String, val about: String, val text: ProseText?, val htmlAt: String?) {
    val opens: Boolean get() = text != null || htmlAt != null
}

@Immutable
class ArtifactPage(val items: List<Artifact>, val hasNext: Boolean)

internal fun artifactsOf(json: JsonElement): ArtifactPage = ArtifactPage(
    json.list("items").map { i ->
        val about = listOfNotNull(i.text("author")?.takeIf { it.isNotEmpty() }?.let { "@$it" }, i.text("commitSha")?.take(7)).joinToString(" · ")
        Artifact(i.int("number"), i.words("name"), about, i.text("markdown")?.let { ProseText.of(PullText.markdown(it)) }, i.text("htmlUpdatedAt"))
    },
    json.flag("hasNextPage"),
)

/** Where the host lists them, or null where there are none: T3 asks the capability and GitHub's own address. */
internal val Pull.artifactsUrl: String?
    get() = url.trimEnd('/').takeIf { json.at("capabilities").flag("artifacts") && json.text("provider") == "github" && it.startsWith("https://github.com/") }?.plus("/artifacts")

/** The pages of one revision. Main thread. */
@Stable
internal class ArtifactsModel(private val model: PullModel, private val headSha: String?) {
    var page by mutableIntStateOf(1)
        private set
    var open by mutableStateOf<Int?>(null)
    var shown by mutableStateOf<Loaded<ArtifactPage>>(Loaded.Waiting)
        private set

    suspend fun load(at: Int = page) {
        if (at != page || shown is Loaded.Failed) shown = Loaded.Waiting
        if (at != page) open = null
        page = at
        val answer = model.ask("pullRequests.artifacts") { of(at) }
        if (page != at) return
        shown = answer.value?.let { Loaded.Here(artifactsOf(it)) } ?: Loaded.Failed("Could not load artifacts. " + said(answer, model.calls.name).orEmpty())
    }

    /** The page's own HTML, or null when it cannot be had. */
    suspend fun html(a: Artifact): String? = model.ask("pullRequests.artifacts") {
        of(page)
        put("html", buildJsonObject {
            put("number", a.number)
            put("updatedAt", a.htmlAt.orEmpty())
        })
    }.value.text("html")

    private fun kotlinx.serialization.json.JsonObjectBuilder.of(at: Int) {
        put("page", at)
        headSha?.let { put("headSha", it) }
    }
}

@Composable
fun PullArtifacts(theme: Theme, model: PullModel, given: PullHost) {
    val pull = model.pull.here
    val head = pull?.headSha
    val url = pull?.artifactsUrl
    val host = pageHost(given, pull)
    val all = remember(model, head) { ArtifactsModel(model, head) }
    var asks by remember(all) { mutableStateOf(1 to 0) }
    LaunchedEffect(all, asks, url != null) { if (url != null) all.load(asks.first) }
    Page(theme, "Artifacts", host::back, busy = pull == null || all.shown is Loaded.Waiting) {
        if (pull != null && url == null) item("none") { PageWords(theme, "This host keeps no artifacts.") }
        if (url == null) return@Page
        loaded(theme, all.shown, { asks = all.page to asks.second + 1 }) { p ->
            if (p.items.isEmpty()) item("none") { PageWords(theme, "No artifacts for this revision.") }
            items(p.items, { it.number }) { a ->
                val at = "$url/${a.number}"
                val isOpen = all.open == a.number && a.opens
                CardGroup(theme, Modifier.padding(top = 12.dp)) {
                    Column {
                        ListRow(theme, a.name, icon = if (a.opens) Icons.File else Icons.Link, sub = a.about.ifEmpty { null }, onClick = { if (!a.opens) host.link(at) else all.open = if (isOpen) null else a.number }) { if (!a.opens) OpensEnd(theme) }
                        if (isOpen) Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 14.dp), Arrangement.spacedBy(12.dp)) {
                            if (a.htmlAt != null) HtmlArtifact(theme, all, a)
                            else a.text?.let { t -> Prose(theme, t, pictures = host.pictures, onLink = { host.link(PageLinks.ofArtifact(it, at) ?: it) }) }
                            Button(theme, pull.openOn, small = true, kind = ButtonKind.Quiet, icon = Icons.Globe) { host.link(at) }
                        }
                    }
                }
            }
            if (all.page > 1 || p.hasNext) item("pages") {
                Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.SpaceBetween) {
                    Button(theme, "Previous", enabled = all.page > 1) { asks = all.page - 1 to 0 }
                    Button(theme, "Next", enabled = p.hasNext) { asks = all.page + 1 to 0 }
                }
            }
        }
    }
}

/** Somebody else's page: its source first, and it runs only when the user asks for the preview. */
@Composable
private fun HtmlArtifact(theme: Theme, all: ArtifactsModel, a: Artifact) {
    var html by remember(all, a.number, a.htmlAt) { mutableStateOf<Loaded<String>>(Loaded.Waiting) }
    var preview by remember(all, a.number, a.htmlAt) { mutableStateOf(false) }
    LaunchedEffect(all, a.number, a.htmlAt) { html = all.html(a)?.let { Loaded.Here(it) } ?: Loaded.Failed("Preview unavailable") }
    val text = html.here ?: return PageWords(theme, (html as? Loaded.Failed)?.words ?: "Loading…")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(theme, "Source", tone = if (preview) ChipTone.Plain else ChipTone.Accent) { preview = false }
        Chip(theme, "Preview", tone = if (preview) ChipTone.Accent else ChipTone.Plain) { preview = true }
    }
    key(preview) { SandboxedPage(theme, remember(text, preview) { artifactDocument(text, preview) }, preview, Modifier.fillMaxWidth().height(384.dp).clipToBounds()) }
}

private val POLICY = listOf(
    "default-src 'none'", "script-src 'unsafe-inline'", "style-src 'unsafe-inline'", "img-src data: blob:", "font-src data:", "worker-src 'none'", "form-action 'none'", "base-uri 'none'",
).joinToString("; ")

/** T3 `pullRequestArtifactDocument`: the page in a frame of no origin, under a policy that lets nothing in or out; else its source. */
internal fun artifactDocument(html: String, preview: Boolean): String {
    val escaped = html.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
    val content = if (preview) "<iframe sandbox=\"allow-scripts\" referrerpolicy=\"no-referrer\" srcdoc=\"$escaped\" style=\"display:block;width:100%;height:100vh;border:0\"></iframe>"
    else "<pre style=\"margin:12px;font:13px/1.5 monospace\">$escaped</pre>"
    return "<!doctype html><meta charset=\"utf-8\"><meta http-equiv=\"Content-Security-Policy\" content=\"$POLICY\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><meta name=\"color-scheme\" content=\"light dark\"><body style=\"margin:0\">$content"
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SandboxedPage(theme: Theme, document: String, scripts: Boolean, modifier: Modifier) = AndroidView(
    factory = { context ->
        WebView(context).apply {
            settings.javaScriptEnabled = scripts
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            settings.domStorageEnabled = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            isNestedScrollingEnabled = true
            setBackgroundColor((if (scripts) android.graphics.Color.WHITE else theme.bg.raised.toArgb()))
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.url.toString().let { it != "about:blank" && it != "about:srcdoc" }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (request.url.scheme == "data" || request.url.scheme == "about" || request.url.scheme == "blob") null else WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    (view.parent as? ViewGroup)?.removeView(view)
                    return true
                }
            }
            loadDataWithBaseURL(null, document, "text/html", "utf-8", null)
        }
    },
    modifier, onRelease = { it.destroy() },
)
