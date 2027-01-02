package dev.terncode.feature.inbox.row

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Brand
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawBrand
import dev.terncode.design.icons.drawIcon
import dev.terncode.design.project.ProjectColors
import dev.terncode.design.project.ProjectIcons
import dev.terncode.design.project.filter
import dev.terncode.design.tokens.AvatarColors
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.PullState
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowStatus
import dev.terncode.feature.inbox.model.RowStatusKind
import kotlin.math.roundToInt

internal fun ProviderMark.brand(): Brand = when (this) {
    ProviderMark.Claude -> Brands.Claude
    ProviderMark.Codex -> Brands.OpenAi
    ProviderMark.Gemini -> Brands.Antigravity
    ProviderMark.Cursor -> Brands.Cursor
    ProviderMark.Xai -> Brands.Xai
    ProviderMark.OpenCode -> Brands.OpenCode
    ProviderMark.Local -> Brands.Other
}

/** The colours of the environment dots, by [dev.terncode.feature.inbox.model.InboxEnvironment.tint]. */
internal fun Theme.tint(index: Int): Color = when (index.mod(4)) {
    0 -> marks.env.studio
    1 -> marks.env.laptop
    2 -> marks.env.cloud
    else -> marks.env.mini
}

/**
 * Draws one row as T3's thread list draws it (see [RowStyle]). All of it is one recording: a list of rows is a list of
 * layers that only move. [left] shifts the row's own edge (rows in the card start 7 dp in); [picked] is null when the
 * list is not selecting, else whether the row is selected. Allocates nothing.
 */
internal class RowPainter(val theme: Theme, val style: RowStyle) {
    private val inks = style.inks
    private val ring = Stroke(with(style.density) { 1.3.dp.toPx() })
    private val checkRing = Stroke(with(style.density) { 1.75.dp.toPx() })

    fun draw(scope: DrawScope, shape: RowShape, left: Float, picked: Boolean?) {
        val x0 = -left
        if (picked != null) {
            // T3 `--color-thread-hover` behind a selected row, and its circle before the content.
            if (picked) scope.drawRect(theme.bg.inset, Offset(x0, 0f), Size(scope.size.width + left, scope.size.height))
            checkCircle(scope, x0 + style.gutter, shape.titleMiddle - style.check / 2, picked)
        }
        for (i in shape.pieces.indices) piece(scope, shape, shape.pieces[i], x0 + shape.pieces[i].x)
    }

    private fun piece(scope: DrawScope, shape: RowShape, p: Piece, x: Float) {
        val row = shape.row
        val meta = theme.text.tertiary
        when (p.kind) {
            Piece.Kind.ProjectIcon -> icon(scope, shape, p, x)
            Piece.Kind.Captain -> labelled(scope, p, x, Icons.Agents, style.pullIcon, 12.dp, style.pullGap, inks.pull, meta)
            Piece.Kind.Title -> {
                val ink = if (shape.slim || row.recedes) inks.titleSlim else inks.title
                val color = if (shape.slim || row.titleMuted) theme.text.secondary else theme.text.primary
                p.line?.let { ink.draw(scope, it, x, p.y, color) }
                p.more?.let { ink.draw(scope, it, x, p.y + p.height, color) }
            }
            Piece.Kind.ProjectName -> p.line?.let { inks.meta.draw(scope, it, x, middle(p, inks.meta), meta) }
            Piece.Kind.Machine -> labelled(scope, p, x, machineIcon(shape.machine?.kind), style.machineIcon, 13.dp, style.statusGap, inks.meta, meta)
            Piece.Kind.Branch -> labelled(scope, p, x, Icons.Branch, style.machineIcon, 13.dp, style.statusGap, inks.meta, meta)
            Piece.Kind.Issues -> labelled(scope, p, x, Icons.Issue, style.pullIcon, 12.dp, style.pullGap, inks.pull, meta)
            Piece.Kind.Subagents -> labelled(scope, p, x, Icons.Agents, style.pullIcon, 12.dp, style.pullGap, inks.pull, meta)
            Piece.Kind.Pull -> row.marks.pull?.let { labelled(scope, p, x, if (it.state == PullState.Merged) Icons.Merged else Icons.PullRequest, style.pullIcon, 12.dp, style.pullGap, inks.pull, pullColor(theme, it.state)) }
            Piece.Kind.Agents -> {
                scope.drawBrand(row.marks.provider.brand(), meta, Offset(x, p.y + (p.height - style.mark) / 2), 14.dp)
                p.line?.let { tab(scope, it, row.marks.badge?.accent, x, p.y + (p.height + style.mark) / 2) }
            }
            Piece.Kind.Pin -> scope.drawIcon(Icons.Pin, meta, Offset(x, p.y + (p.height - style.pin) / 2), 11.dp)
            Piece.Kind.Queued -> scope.drawIcon(Icons.Queue, meta, Offset(x, p.y + (p.height - style.queued) / 2), 13.dp)
            Piece.Kind.End -> if (style.isSlim(row)) slimEnd(scope, shape, p, x) else end(scope, row, p, x)
            Piece.Kind.Asked -> p.asked?.let { asked(scope, it, x, p.y + inks.meta.baseline) }
        }
    }

    /** The initials of an account over the lower right of its agent's logo, which starts at [x] and ends at [bottom]. */
    private fun tab(scope: DrawScope, initials: Line, accent: Int?, x: Float, bottom: Float) {
        val at = Offset(x + style.mark - style.tabOver, bottom + style.tabDrop - style.tabHeight)
        val size = Size(initials.width + style.tabPad * 2, style.tabHeight)
        val r = style.tabRing
        scope.drawRoundRect(theme.bg.base, Offset(at.x - r, at.y - r), Size(size.width + r * 2, size.height + r * 2), CornerRadius(style.tabRound + r))
        val fill = if (accent != null) Color(accent) else if (theme.dark) Color(0xFF454545) else Color(0xFFE4E4E7)
        scope.drawRoundRect(fill, at, size, CornerRadius(style.tabRound))
        // T3 `providerAccentForegroundColor`: whichever of the two is told better from it.
        inks.tab.draw(scope, initials, at.x + style.tabPad, at.y + (size.height - inks.tab.height) / 2, if (fill.luminance() >= 0.179f) Color.Black else Color.White)
    }

    private fun middle(p: Piece, ink: Ink) = p.y + (p.height - ink.height) / 2

    /** A small picture and its words. */
    private fun labelled(scope: DrawScope, p: Piece, x: Float, icon: IconShape, side: Float, size: Dp, gap: Float, ink: Ink, color: Color) {
        scope.drawIcon(icon, color, Offset(x, p.y + (p.height - side) / 2), size)
        p.line?.let { ink.draw(scope, it, x + side + gap, middle(p, ink), color) }
    }

    /** T3 draws a slim row's icon at 40%. */
    private fun icon(scope: DrawScope, shape: RowShape, p: Piece, x: Float) {
        if (!shape.slim) return drawAvatar(scope, inks, shape.row.project, Offset(x, p.y), theme.text.primary, 20.dp)
        val canvas = scope.drawContext.canvas.nativeCanvas
        val saved = canvas.saveLayerAlpha(x, p.y, x + style.icon, p.y + style.icon, 102)
        drawAvatar(scope, inks, shape.row.project, Offset(x, p.y), theme.text.primary, 20.dp)
        canvas.restoreToCount(saved)
    }

    /** A card's end: its status after its sign, or its time. */
    private fun end(scope: DrawScope, row: InboxRow, p: Piece, x: Float) {
        val status = style.statusOf(row)
        val ink = style.endInk(row)
        // Up to the tern, which is a node of its own (ThreadRowBody).
        if (style.flies(row)) {
            p.line?.let { ink.draw(scope, it, x + p.width - style.tern - style.ternGap - it.width, middle(p, ink), theme.text.secondary) }
            return
        }
        val color = endColor(theme, status)
        if (status != null) StatusGlyphs.draw(scope, status.kind, Offset(x, p.y + (p.height - style.statusIcon) / 2), style.statusIcon, color, ring)
        p.line?.let { ink.draw(scope, it, x + if (status != null) style.statusIcon + style.statusGap else 0f, middle(p, ink), color) }
    }

    /** A slim row's end: until when it sleeps, after an alarm, in T3's sky; else its time. */
    private fun slimEnd(scope: DrawScope, shape: RowShape, p: Piece, x: Float) {
        val ink = if (shape.slim) inks.slimTime else inks.ago
        val line = p.line ?: return
        if (shape.row.bucket != Bucket.Snoozed || shape.row.time.snoozedUntil <= 0) {
            ink.draw(scope, line, x, middle(p, ink), theme.text.tertiary)
            return
        }
        scope.drawIcon(Icons.Clock, theme.accent.text, Offset(x, p.y + (p.height - style.statusIcon) / 2), 13.dp)
        ink.draw(scope, line, x + style.statusIcon + style.statusGap, middle(p, ink), theme.accent.text)
    }

    /** What a request asks, or a failed run's error. */
    private fun asked(scope: DrawScope, line: AskedLine, x: Float, base: Float) {
        if (line.mark != null) {
            val at = inks.code.drawOn(scope, line.mark, x, base, theme.text.tertiary)
            inks.code.drawOn(scope, line.words, at, base, theme.text.secondary)
            return
        }
        var at = inks.meta.drawOn(scope, line.words, x, base, if (line.failed) theme.status.dangerText else theme.text.secondary)
        if (line.added != null) at = inks.diff.drawOn(scope, line.added, at, base, theme.status.success)
        if (line.removed != null) inks.diff.drawOn(scope, line.removed, at + style.diffGap, base, theme.status.dangerText)
    }

    private fun checkCircle(scope: DrawScope, x: Float, y: Float, on: Boolean) = with(scope) {
        val r = style.check / 2
        val c = Offset(x + r, y + r)
        if (on) {
            drawCircle(theme.accent.fill, r, c)
            val icon = 12.dp
            drawIcon(Icons.Check, theme.accent.onFill, Offset(c.x - icon.toPx() / 2, c.y - icon.toPx() / 2), icon)
        } else {
            drawCircle(theme.stroke.strong, r - checkRing.width / 2, c, style = checkRing)
        }
    }
}

/** T3 `EnvironmentMachineSymbol`. */
internal fun machineIcon(kind: MachineKind?): IconShape = when (kind) {
    MachineKind.Laptop -> Icons.Laptop
    MachineKind.Cloud -> Icons.Cloud
    MachineKind.Server -> Icons.Server
    MachineKind.Linux -> Icons.Terminal
    MachineKind.Desktop, null -> Icons.Monitor
}

/**
 * The colour of a card's end: its status's, as T3 tints them; a time is tertiary (T3 shows an unseen finish as Done).
 * Working and Woke are drawn in the accent, where T3 has its sky; Input in its indigo, a guest's Request in its fuchsia.
 */
internal fun endColor(theme: Theme, status: RowStatus?): Color = when (status?.kind) {
    null -> theme.text.tertiary
    RowStatusKind.Approval, RowStatusKind.Limited -> theme.status.warning
    RowStatusKind.Input, RowStatusKind.NeedsYou -> if (theme.dark) Color(0xFFA5B4FC) else Color(0xFF4F46E5)
    RowStatusKind.Request -> if (theme.dark) Color(0xFFF0ABFC) else Color(0xFFC026D3)
    RowStatusKind.Failed -> theme.status.dangerText
    RowStatusKind.Done -> theme.status.success
    RowStatusKind.SettingUp, RowStatusKind.Working, RowStatusKind.Goal, RowStatusKind.Woke -> theme.accent.text
    RowStatusKind.Waiting, RowStatusKind.Connecting, RowStatusKind.Reconnecting, RowStatusKind.Offline -> theme.text.tertiary
}

internal fun pullColor(theme: Theme, state: PullState): Color = when (state) {
    PullState.Open -> theme.status.success
    PullState.Merged -> theme.status.merged
    PullState.Draft, PullState.Closed, PullState.Unknown -> theme.text.secondary
}

/** The project's favicon, else its emoji, else its monogram on its colour: as T3 draws it. Reads the favicon in draw, so it comes in by itself. */
internal fun drawAvatar(scope: DrawScope, inks: RowInks, project: RowProject, at: Offset, text: Color = Color.Black, side: Dp = 36.dp) = with(scope) {
    val size = side.toPx()
    val small = side < 30.dp
    val mark = project.badge
    val icon = ProjectIcons.icon(mark)
    if (icon != null) {
        val r = size * 0.16f
        clipPath(Path().apply { addRoundRect(RoundRect(at.x, at.y, at.x + size, at.y + size, r, r)) }) {
            drawImage(icon.bitmap, IntOffset.Zero, IntSize(icon.bitmap.width, icon.bitmap.height), IntOffset(at.x.roundToInt(), at.y.roundToInt()), IntSize(size.roundToInt(), size.roundToInt()), colorFilter = icon.filter(text), filterQuality = FilterQuality.Medium)
        }
        return@with
    }
    if (mark.isScratch) {
        drawRoundRect(ProjectColors.fill(mark.color), at, Size(size, size), CornerRadius(size * 0.25f))
        val glyph = side * (24f / 36f)
        val g = glyph.toPx()
        drawIcon(Icons.NoProject, ProjectColors.ink(mark.color), Offset(at.x + (size - g) / 2, at.y + (size - g) / 2), glyph)
        return@with
    }
    val emoji = mark.emoji
    if (emoji != null) {
        val ink = if (small) inks.emojiSmall else inks.emoji
        val line = ink.line(emoji)
        ink.draw(this, line, at.x + (size - line.width) / 2, at.y + (size - ink.height) / 2, Color.Black)
        return@with
    }
    drawRoundRect(ProjectColors.fill(mark.color), at, Size(size, size), CornerRadius(size * 0.25f))
    val one = mark.text.codePointCount(0, mark.text.length) == 1
    val ink = if (small) (if (one) inks.monogramOneSmall else inks.monogramSmall) else if (one) inks.monogramOne else inks.monogram
    val line = ink.line(mark.text)
    ink.draw(this, line, at.x + (size - line.width) / 2, at.y + (size - ink.height) / 2, ProjectColors.ink(mark.color))
    Unit
}

/** The machine's dot at the corner of an avatar, cut out of [under]. */
internal fun drawDot(scope: DrawScope, at: Offset, size: Float, dot: Color, under: Color) = with(scope) {
    val c = Offset(at.x + size - 3.dp.toPx(), at.y + size - 3.dp.toPx())
    drawCircle(under, 6.dp.toPx(), c)
    drawCircle(dot, 4.dp.toPx(), c)
}
