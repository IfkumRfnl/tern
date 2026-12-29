package dev.terncode.feature.pulls

// The description and long comments: after T3 Code apps/mobile/src/features/pull-requests/PullRequestDescription.tsx,
// botBadgeImages.ts, PullRequestTimeline.tsx and usePullRequestDescription.ts (origin/main 678a906e).

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.prose.Prose
import dev.terncode.feature.prose.ProsePicture
import dev.terncode.feature.prose.ProsePictures
import dev.terncode.feature.prose.ProseText
import dev.terncode.feature.prose.taskBoxCount
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

/** The description, folded at 240 dp; its pictures and videos, less bots' badges, in a strip; its task boxes tick when it may be edited. */
@Composable
internal fun Description(theme: Theme, model: PullModel, p: Pull, host: PullHost) = Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
    // A tick shows before the host has it; the next reading of the host's says what stands.
    var ticked by remember(p.raw) { mutableStateOf<String?>(null) }
    val raw = ticked ?: p.raw
    val text = remember(p.body, ticked) { ticked?.let { ProseText.of(linked(it, p.links)) } ?: p.body }
    val scope = rememberCoroutineScope()
    val onTask: ((Int, Boolean) -> Unit)? = if (!p.canEdit) null else { n, tick ->
        val next = PullTasks.tick(raw, n, tick, text.taskBoxCount)
        if (next == null) model.tell("That box could not be found in the text") else {
            ticked = next
            scope.launch {
                val no = said(model.ask("pullRequests.update") { put("body", next) }, model.calls.name)
                if (no != null) {
                    ticked = null
                    model.tell(no)
                }
                model.load(quiet = true)
            }
        }
    }
    Fold(theme, theme.bg.base) { Prose(theme, text, pictures = host.pictures, onTask = onTask, onLink = host::link) }
    val all = remember(raw) { PullTasks.attachments(raw) }
    if (all.isNotEmpty()) Attachments(theme, all, host)
}

/** A text longer than 240 dp shows that much, faded into [under], with "Show more". */
@Composable
internal fun Fold(theme: Theme, under: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) = Column(modifier) {
    var open by remember { mutableStateOf(false) }
    var full by remember { mutableIntStateOf(0) }
    val most = with(LocalDensity.current) { FOLD.roundToPx() }
    val long = full > most
    val shut = long && !open
    Box(
        Modifier.fillMaxWidth().clipToBounds().layout { m, c ->
            val placed = m.measure(c.copy(maxHeight = Constraints.Infinity))
            full = placed.height
            layout(placed.width, if (open) placed.height else minOf(placed.height, most)) { placed.place(0, 0) }
        }.drawWithContent {
            drawContent()
            if (shut) drawRect(Brush.verticalGradient(listOf(under.copy(alpha = 0f), under), startY = size.height - FADE.toPx(), endY = size.height))
        },
    ) { content() }
    if (long) Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.padding(vertical = 10.dp), Arrangement.Center, Alignment.CenterVertically) {
        Text(if (open) "Show less" else "Show more", Type.labelM, theme.text.primary)
        Icon(Icons.ChevronDown, theme.accent.text, Modifier.padding(start = 4.dp).rotate(if (open) 180f else 0f), size = 12.dp)
    }
}

@Composable
private fun Attachments(theme: Theme, all: List<Attachment>, host: PullHost) = Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
    // The description is indented already.
    Text("Attachments", Type.labelS, theme.text.secondary, Modifier.semantics { heading() })
    val pictures = host.pictures
    val shown = remember(all, pictures) { all.map { a -> a to pictures?.of(a.url) } }
    val gallery = remember(shown) { shown.mapNotNull { it.second?.takeIf { p -> !p.video } } }
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
        for ((a, picture) in shown) Column(Modifier.width(TILE.dp), Arrangement.spacedBy(4.dp)) {
            val open = Modifier.clickable(role = Role.Image, onClickLabel = a.caption) { if (picture == null || pictures?.open(picture, gallery) != true) host.link(a.url) }
            Tile(theme, pictures, picture, a, open)
            Text(a.caption, Type.labelS, theme.text.secondary, maxLines = 1)
        }
    }
}

@Composable
private fun Tile(theme: Theme, pictures: ProsePictures?, picture: ProsePicture?, a: Attachment, open: Modifier) {
    val side = with(LocalDensity.current) { TILE.dp.roundToPx() }
    val bitmap by produceState(pictures?.let { ps -> picture?.let { ps.ready(it, side) } }, picture) {
        if (value == null && pictures != null && picture != null) value = pictures.load(picture, side)
    }
    val box = open.size(TILE.dp, (TILE * 3 / 4).dp).clip(RoundedCornerShape(Radius.input))
    val b = bitmap
    if (b != null) Box(box, Alignment.Center) {
        Image(b, a.caption, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (a.video) Box(Modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)), Alignment.Center) {
            Spacer(Modifier.size(12.dp, 14.dp).drawBehind { drawPath(Path().apply { lineTo(size.width, size.height / 2); lineTo(0f, size.height); close() }, Color.White) })
        }
    }
    else Box(box.surface(theme.bg.inset, theme.stroke.subtle, Radius.input), Alignment.Center) {
        Icon(if (a.video) Icons.Camera else Icons.Image, theme.text.tertiary, size = 24.dp)
    }
}

/** An image or a video named in a text. */
data class Attachment(val url: String, val caption: String, val video: Boolean)

/** Task boxes and attachments of a pull request's text, in its markdown. */
object PullTasks {
    private val Fence = Regex("^ {0,3}(`{3,}|~{3,})")
    private val Task = Regex("^((?: {0,3}>[ \\t]?)*[ \\t]*(?:[-*+]|\\d{1,9}[.)])[ \\t]+)\\[([ xX])](?=[ \\t]|$)")
    private val MarkdownImage = Regex("!\\[([^\\]]*)]\\(\\s*<?([^)\\s>]+)>?(?:\\s+\"([^\"]*)\")?\\s*\\)")
    private val HtmlMedia = Regex("<(img|video|source)\\b[^>]*?\\ssrc\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>", RegexOption.IGNORE_CASE)
    private val HtmlAlt = Regex("\\balt\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
    private val BareMedia = Regex("^\\s*(https://(?:github\\.com/user-attachments/assets/|user-images\\.githubusercontent\\.com/|private-user-images\\.githubusercontent\\.com/)\\S+)\\s*$")
    private val VideoPath = Regex("\\.(mp4|mov|webm|m4v)$", RegexOption.IGNORE_CASE)

    /**
     * [raw] with its [n]th task box (from 0) ticked or not; null when its boxes are not the [drawn] ones, so that no other box
     * is changed (T3 undoes such a tick).
     */
    fun tick(raw: String, n: Int, on: Boolean, drawn: Int): String? {
        val at = boxes(raw)
        if (at.size != drawn || n !in at.indices) return null
        val i = at[n]
        return raw.substring(0, i) + (if (on) "x" else " ") + raw.substring(i + 1)
    }

    /** Where the mark inside each task box's brackets is, outside code fences. */
    fun boxes(raw: String): List<Int> {
        val all = ArrayList<Int>()
        var fence: String? = null
        var start = 0
        for (line in raw.split('\n')) {
            val f = Fence.find(line)?.groupValues?.get(1)
            when {
                fence != null -> if (f != null && f[0] == fence[0] && f.length >= fence.length) fence = null
                f != null -> fence = f
                else -> Task.find(line)?.let { m -> all += start + m.groups[1]!!.value.length + 1 }
            }
            start += line.length + 1
        }
        return all
    }

    /** The web pictures and videos of [raw] in their order, once each, less bots' badges (T3 `isBotBadgeImage`). */
    fun attachments(raw: String): List<Attachment> {
        val found = LinkedHashMap<String, Attachment>()
        fun add(url: String, caption: String) {
            val u = url.trim()
            if (!u.startsWith("https://", true) && !u.startsWith("http://", true) || u in found || isBotBadge(u)) return
            val video = VideoPath.containsMatchIn(u.substringBefore('?').substringBefore('#'))
            found[u] = Attachment(u, caption.ifBlank { if (video) "Video" else "Image" }, video)
        }
        var fence: String? = null
        for (line in raw.split('\n')) {
            val f = Fence.find(line)?.groupValues?.get(1)
            if (fence != null) {
                if (f != null && f[0] == fence[0] && f.length >= fence.length) fence = null
                continue
            }
            if (f != null) {
                fence = f
                continue
            }
            BareMedia.find(line)?.let { add(it.groupValues[1], "") }
            for (m in MarkdownImage.findAll(line)) add(m.groupValues[2], m.groupValues[1].ifEmpty { m.groupValues[3] })
            for (m in HtmlMedia.findAll(line)) add(m.groupValues[2], HtmlAlt.find(m.value)?.groupValues?.get(1).orEmpty())
        }
        return found.values.toList()
    }

    /** Only asset paths are bot badges; same-host screenshots stay. */
    fun isBotBadge(href: String): Boolean {
        val path = href.replace(Regex("^https?://(?:www\\.)?", RegexOption.IGNORE_CASE), "").lowercase()
        return BotBadges.any { path.startsWith(it) }
    }

    private val BotBadges = listOf(
        "static.devin.ai/assets/", "cursor.com/assets/images/", "storage.googleapis.com/coderabbit_public_assets/",
        "greptile-static-assets.s3.amazonaws.com/badges/", "static.graphite.dev/", "qodo.ai/wp-content/uploads/", "cubic.dev/buttons/",
        "github.githubassets.com/static/images/icons/copilot-code-review/", "gstatic.com/codereviewagent/", "vercel.com/vercel-agent-view-suggestion-",
        "agents-vade-review.vercel.sh/", "new-codeant-butcket.s3.us-west-1.amazonaws.com/badges/", "pr-comments-assets.blacksmith.sh/",
        "app.roocode.com/cloud-agents/github/", "app.parameter.ai/_static/icons/", "img.shields.io/", "raster.shields.io/",
        "dependabot-badges.githubapp.com/", "developer.mend.io/api/mc/badges/", "api.securityscorecards.dev/projects/",
        "github-app-statics.socket.dev/", "static.deepsource.com/comment_artifacts/", "sonarsource.github.io/sonarcloud-github-static-resources/",
        "codescene.io/imgs/svg/", "app.codecov.io/gh/", "github.com/codecov/engineering-team/assets/", "codspeed.io/pr-report/",
        "static.trunk.io/assets/", "res.cloudinary.com/snyk/", "api.segment.io/v1/pixel/", "cla-assistant.io/pull/badge/",
        "vercel.com/static/status/", "vercel.com/api/www/avatar", "app.netlify.com/qr-code/", "workers.cloudflare.com/logo.svg",
        // Cloudflare Pages reuses one old GitHub upload as its logo.
        "user-images.githubusercontent.com/23264/106598434-9e719e00-654f-11eb-9e59-6167043cfa01.png", "qr.expo.dev/",
    )
}

private val FOLD = 240.dp
private val FADE = 80.dp
private const val TILE = 160
