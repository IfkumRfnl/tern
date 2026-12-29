// The one-row composer follows T3 Code apps/mobile/src/components/ComposerSurface.tsx (useCompactComposerEditor,
// COMPOSER_TRANSITION_DURATION_MS), apps/mobile/src/features/threads/ThreadComposer.tsx (the compact row, the model
// control iconOnly while compact, the toolbar revealed once the text has lifted) and compactEditorInsets.ts at ec4afc4a9
// (MIT, see NOTICE).
package dev.terncode.feature.composer

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.field.ComposerText
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** T3's COMPOSER_TRANSITION_DURATION_MS. */
internal const val COMPOSER_TRANSITION_MS = 220

/** A line more or less in the editor above the controls: shorter than the move between the two shapes. */
private const val LINE_MS = 160

/**
 * T3's rule: the draft leaves the one-row composer once it takes more than one line, or a line wider than the words have
 * in that row. The words are always laid out at the editor's width, so a line that outgrows the row is still one line
 * and never wraps inside it; [slack] is only the caret's room at the end of the row.
 */
internal fun compactExpanded(hasText: Boolean, lines: Int, widest: Float, compactWidth: Int, slack: Float = 1f): Boolean =
    hasText && (lines > 1 || compactWidth > 0 && widest > compactWidth - slack)

/** Whether the draft stands in the one row or above the controls, read from the field's own text layout. Main thread. */
@Stable
internal class EditorShape(private val text: ComposerText) {
    private var layout by mutableStateOf<(() -> TextLayoutResult?)?>(null)

    /** The width of the words in the one row. */
    var compactWidth by mutableIntStateOf(0)

    /** Pixels: the caret's room. Set in layout before [compactWidth], which is what makes [expanded] look again. */
    var slack = 1f

    /** The width of the model's mark, which is not there while the editor is above the controls. */
    var markWidth = 0

    /** 0 is the one row, 1 the editor above the controls; read only in layout. */
    var progress by mutableFloatStateOf(0f)

    /** Set in composition: the shape lands at once, in the frame that changes it. Read in the layout of the same frame. */
    var snaps = true

    /** How much higher than one line the editor above the controls is, as laid out; [extraShown] follows it. Pixels. */
    var extra by mutableIntStateOf(0)
    var extraShown by mutableFloatStateOf(-1f)

    /** Changes only when the answer does: a keystroke that keeps the shape invalidates nothing. */
    val expanded: Boolean by derivedStateOf {
        val words = text.text
        val result = layout?.invoke()
        when {
            words.isEmpty() -> false
            // The field is not built yet (its first frame draws only the words).
            result == null -> words.contains('\n')
            else -> compactExpanded(true, result.lineCount, if (result.lineCount == 1) result.getLineRight(0) - result.getLineLeft(0) else 0f, compactWidth, slack)
        }
    }

    /** False for the frames of the move between the two shapes, and twice per move the answer changes. */
    private val settled: Boolean by derivedStateOf { progress == if (expanded) 1f else 0f }

    /** The model's mark of the one row and its chips under the editor are both there only while one becomes the other. */
    val showsMark: Boolean get() = !expanded || !snaps && !settled
    val showsChips: Boolean get() = expanded || !snaps && !settled

    fun laidOut(get: () -> TextLayoutResult?) {
        layout = get
    }
}

/**
 * The words and the controls. Compact: `[lead] [words] [mark] [actions]` in one row as high as the bar is round, so its
 * ends are half circles that [lead] and Send stand in the middle of. Expanded: the words on top, at most four lines, and
 * `[lead] … [chips] [actions]` under them.
 *
 * Moving between the two, [lead] and [actions] never change and keep their place at the bottom: on the screen, where the
 * bar's bottom stays, they stand still. The words rise with the top edge and the model's [mark] becomes its [chips].
 * A line more or less moves the top edge the same way, the last line staying where it is. Only placement and this row's
 * height change, never what the children are measured with, so a frame of a move measures nothing again.
 *
 * [animates]: only while the user types, as T3 does; a restored draft lands in place. The system's animation scale of 0
 * ends a move at once.
 */
@Composable
internal fun EditorRow(
    shape: EditorShape,
    animates: Boolean,
    field: @Composable () -> Unit,
    lead: @Composable () -> Unit,
    mark: @Composable () -> Unit,
    chips: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    val target = if (shape.expanded) 1f else 0f
    shape.snaps = !animates
    SideEffect { if (!animates) shape.progress = target }
    LaunchedEffect(target) {
        if (!animates) shape.progress = target
        else animate(shape.progress, target, animationSpec = tween(COMPOSER_TRANSITION_MS, easing = Motion.ease)) { v, _ -> shape.progress = v }
    }
    LaunchedEffect(shape) {
        snapshotFlow { shape.extra }.collectLatest { to ->
            if (shape.snaps || shape.extraShown < 0f) shape.extraShown = to.toFloat()
            else animate(shape.extraShown, to.toFloat(), animationSpec = tween(LINE_MS, easing = Motion.ease)) { v, _ -> shape.extraShown = v }
        }
    }
    Layout(listOf(field, lead, mark, chips, actions), Modifier.clipToBounds()) { (fieldM, leadM, markM, chipsM, actionsM), c ->
        val width = c.maxWidth
        val expanded = shape.expanded
        val snaps = shape.snaps
        val p = if (snaps) (if (expanded) 1f else 0f) else shape.progress
        val band = BAND.roundToPx()
        val inset = 18.dp.roundToPx()
        val top = 14.dp.roundToPx()
        val gap = 4.dp.roundToPx()
        val leadP = leadM.first().measure(Constraints())
        val actionsP = actionsM.first().measure(Constraints())
        val markP = markM.firstOrNull()?.measure(Constraints())
        if (markP != null) shape.markWidth = markP.width else if (shape.markWidth == 0) shape.markWidth = MARK.roundToPx()
        val chipsP = chipsM.firstOrNull()?.measure(Constraints(maxWidth = max(0, width - leadP.width - actionsP.width - gap)))
        val compactX = leadP.width
        val compactWidth = max(0, width - compactX - shape.markWidth - actionsP.width)
        shape.slack = 2.dp.toPx()
        if (shape.compactWidth != compactWidth) shape.compactWidth = compactWidth
        // Always the editor's width: the row uses every pixel up to the mark, the line it outgrows is never wrapped in it,
        // and the words keep their line breaks through the move, which only slides them.
        val editorWidth = max(0, width - 2 * inset)
        val fieldP = fieldM.first().measure(Constraints.fixedWidth(editorWidth))
        // One line of the words. In the one row the field is never more: a line that wraps there is on its way out.
        val one = min(fieldP.height, max(24.dp.roundToPx(), Type.bodyL.lineHeight.roundToPx()))
        val extra = if (expanded) fieldP.height - one else 0
        if (shape.extra != extra) shape.extra = extra
        val shown = if (snaps || shape.extraShown < 0f) extra.toFloat() else shape.extraShown
        val compactHeight = max(band, one + 20.dp.roundToPx())
        val height = (lerp(compactHeight.toFloat(), (top + one + gap + band).toFloat(), p) + shown).roundToInt().coerceAtLeast(band)
        layout(width, height) {
            // The last line keeps its place over the controls while the top edge catches up with a line more or less.
            val y = lerp((compactHeight - one) / 2f, top.toFloat(), p) - (extra - shown)
            // What shows of the words: the row's room, opening to the editor's width with the move. The field reaches under
            // the mark and the controls, which are placed after it and so take the touches there.
            val seen = lerp(compactWidth.toFloat(), editorWidth.toFloat(), p)
            val x = lerp(compactX.toFloat(), inset.toFloat(), p).roundToInt()
            if (seen >= editorWidth) fieldP.place(x, y.roundToInt())
            else fieldP.placeWithLayer(x, y.roundToInt()) { clip = true; this.shape = Seen(seen) }
            val bottom = height - band
            leadP.place(0, bottom + (band - leadP.height) / 2)
            val actionsX = width - actionsP.width
            actionsP.place(actionsX, bottom + (band - actionsP.height) / 2)
            // The mark goes as the words start to lift; the chips take the room they leave once they have.
            if (markP != null) fade(markP, actionsX - markP.width, bottom + (band - markP.height) / 2, 1f - p / 0.4f)
            if (chipsP != null) fade(chipsP, actionsX - chipsP.width, bottom + (band - chipsP.height) / 2, (p - 0.45f) / 0.55f)
        }
    }
}

/** The height of the one row and of the controls under the editor: twice the bar's radius. */
private val BAND = 48.dp

/** The model's mark, before it was first measured. */
private val MARK = 44.dp

/** The words' layer as far as [width] from their start; above and below, nothing is cut. */
private class Seen(private val width: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rectangle(Rect(-size.height, -size.height, width, size.height * 2))
}

/** What cannot be seen is not placed, so it takes no touch either. */
private fun Placeable.PlacementScope.fade(p: Placeable, x: Int, y: Int, alpha: Float) {
    if (alpha >= 1f) p.place(x, y) else if (alpha > 0f) p.placeWithLayer(x, y) { this.alpha = alpha }
}

private fun lerp(from: Float, to: Float, at: Float) = from + (to - from) * at
