package dev.terncode.feature.thread.ui

import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Fonts
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.hairline
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.CodeInfo
import dev.terncode.feature.thread.model.CodeLabels
import dev.terncode.feature.thread.text.ViewerCode
import dev.terncode.feature.thread.view.AttachmentMark

/** What lies over the whole thread and goes away with one back. */
internal sealed interface Page {
    class Code(val info: CodeInfo, val code: String, val lines: Int) : Page

    /** Words to select as a text view does: for a screen reader, and what helpers did. */
    class Text(val text: String) : Page

    /** [gallery]: the pictures of its message, to swipe through. */
    class Picture(val gallery: Gallery) : Page

    /** A video of a message, played from [at] milliseconds. */
    class Video(val video: AttachmentMark, val at: Int) : Page
}

@Stable
internal class Pages {
    var shown: Page? by mutableStateOf(null)
        private set
    var leaving by mutableStateOf(false)
        private set

    fun open(page: Page) {
        leaving = false
        shown = page
    }

    fun close() {
        leaving = true
    }

    fun gone() {
        if (leaving) shown = null
        leaving = false
    }
}

/** The motion of a pushed screen: a quarter of the width and a fade, in 220 ms. */
@Composable
internal fun PageHost(theme: Theme, model: ThreadModel, pages: Pages, host: ThreadHost) {
    val page = pages.shown ?: return
    val at = remember(page) { Animatable(0f) }
    LaunchedEffect(page, pages.leaving) {
        at.animateTo(if (pages.leaving) 0f else 1f, tween(Motion.NAV_MS, easing = Motion.ease))
        if (pages.leaving) pages.gone()
    }
    BackHandler(!pages.leaving, pages::close)
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer {
                translationX = (1f - at.value) * size.width * ASIDE
                alpha = at.value
            }
            // What is under it gets no touch.
            .pointerInput(Unit) { }
            .surface(theme.bg.base),
    ) {
        when (page) {
            is Page.Code -> CodeViewer(theme, model, page, host, pages::close)
            is Page.Text -> SelectText(theme, page, pages::close)
            is Page.Picture -> PictureGallery(theme, model.source.pictures, page.gallery, host::picture, pages::close)
            is Page.Video -> VideoPage(theme, model.source.pictures, page.video, page.at, host::picture) { title -> PageBar(theme, title, "", { false }, pages::close) }
        }
    }
}

private const val ASIDE = 0.26f

@Composable
private fun PageBar(theme: Theme, title: String, quiet: String, line: () -> Boolean, onBack: () -> Unit) {
    val edge = theme.stroke.subtle
    Row(
        Modifier.fillMaxWidth().surface(theme.bg.base)
            .drawBehind {
                val h = hairline()
                if (line()) drawRect(edge, Offset(0f, size.height - h), Size(size.width, h))
            }
            .windowInsetsPadding(WindowInsets.statusBars).defaultMinSize(minHeight = 56.dp).padding(horizontal = 4.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically,
    ) {
        IconButton(theme, Icons.Back, "Back", size = 22.dp, onClick = onBack)
        Text(title, Type.titleM, theme.text.primary, Modifier.semantics { heading() }, maxLines = 1)
        if (quiet.isNotEmpty()) Text(quiet, Type.ui(17f, 22f, 400, -0.2f), theme.text.tertiary, maxLines = 1)
    }
}

/** `.viewer`: all of it, numbered, in pieces of 40 lines that are shaped and recorded off the main thread. */
@Composable
private fun CodeViewer(theme: Theme, model: ThreadModel, page: Page.Code, host: ThreadHost, onBack: () -> Unit) {
    val look = model.renderer.look ?: return
    val state = remember(page, look) { ViewerCode(look, page.info, page.code, model.renderer.code) }
    val list = rememberLazyListState()
    val scroll = remember(page) { HScroll() }
    LaunchedEffect(state, list) {
        snapshotFlow { list.firstVisibleItemIndex to (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) }.collect { (a, b) -> state.moveTo(a, b) }
    }
    Column(Modifier.fillMaxSize()) {
        PageBar(theme, page.info.path.substringAfterLast('/').ifEmpty { CodeLabels.of(page.info.label) }.ifEmpty { if (page.info.isDiff) "Diff" else "Code" }, "${page.lines} lines", { list.canScrollBackward }, onBack)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().scrollable(scroll.state, Orientation.Horizontal, reverseDirection = true, enabled = !state.wrapped),
            list, PaddingValues(top = 8.dp, bottom = 16.dp),
        ) {
            items(state.count, { it }) { ViewerPiece(state, it, scroll) }
        }
        val edge = theme.stroke.subtle
        Row(
            Modifier.fillMaxWidth().drawBehind { drawRect(edge, Offset.Zero, Size(size.width, hairline())) }
                .sheetBottom(12.dp).padding(start = 16.dp, top = 9.dp, end = 16.dp),
            Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            if (!page.info.isDiff) Chip(theme, "Wrap", tone = if (state.wrapped) ChipTone.Accent else ChipTone.Plain, icon = Icons.Wrap) { state.toggleWrap() }
            Chip(theme, "Copy", icon = Icons.Copy) { host.copy(page.code) }
        }
    }
}

@Composable
private fun ViewerPiece(state: ViewerCode, i: Int, scroll: HScroll) {
    Spacer(
        Modifier.fillMaxWidth()
            .layout { m, c ->
                val p = m.measure(Constraints.fixed(c.maxWidth, state.height(i)))
                scroll.reach = state.reach(c.maxWidth)
                layout(p.width, p.height) { p.place(0, 0) }
            }
            .semantics { text = AnnotatedString(state.text(i)) }
            .drawBehind { state.draw(drawContext.canvas.nativeCanvas, i, if (state.wrapped) 0f else -scroll.x) },
    )
}

/** `.seltext`: the platform's own selection, which Compose cannot offer across the items of a list. */
@Composable
private fun SelectText(theme: Theme, page: Page.Text, onBack: () -> Unit) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    Column(Modifier.fillMaxSize()) {
        PageBar(theme, "Select text", "", { scroll.value > 0 }, onBack)
        AndroidView(
            factory = { context ->
                TextView(context).apply {
                    typeface = Fonts.ui(resources, 400)
                    setTextIsSelectable(true)
                    movementMethod = LinkMovementMethod.getInstance()
                }
            },
            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 32.dp),
        ) { view ->
            with(density) {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16.sp.toPx())
                view.lineHeight = 24.sp.roundToPx()
            }
            view.setTextColor(theme.text.primary.toArgb())
            view.highlightColor = theme.accent.base.copy(alpha = 0.35f).toArgb()
            if (view.text.toString() != page.text) view.text = page.text
        }
    }
}
