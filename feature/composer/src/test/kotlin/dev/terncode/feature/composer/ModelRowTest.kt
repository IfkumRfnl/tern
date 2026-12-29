package dev.terncode.feature.composer

import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.RulerScope
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.terncode.feature.composer.settings.ModelRowLayout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Evidence/T-0401/shots/dark-05-all-models.png: every star stood somewhere else. Pixels are dp here. */
class ModelRowTest {
    /** A child that wants [want] pixels and takes what it is given, as one line of text does. */
    private class Part(private val want: Int, private val tall: Int) : Measurable {
        var x = -1
        var y = -1
        var wide = 0
        override val parentData: Any? = null

        override fun measure(constraints: Constraints): Placeable = object : Placeable() {
            init {
                wide = want.coerceIn(constraints.minWidth, constraints.maxWidth)
                measuredSize = IntSize(wide, tall)
            }

            override fun get(alignmentLine: AlignmentLine) = AlignmentLine.Unspecified

            override fun placeAt(position: IntOffset, zIndex: Float, layerBlock: (GraphicsLayerScope.() -> Unit)?) {
                x = position.x
                y = position.y
            }
        }

        override fun minIntrinsicWidth(height: Int) = want
        override fun maxIntrinsicWidth(height: Int) = want
        override fun minIntrinsicHeight(width: Int) = tall
        override fun maxIntrinsicHeight(width: Int) = tall
    }

    private class Scope : MeasureScope {
        override val density = 1f
        override val fontScale = 1f
        override val layoutDirection = LayoutDirection.Ltr
        var block: (Placeable.PlacementScope.() -> Unit)? = null

        override fun layout(
            width: Int,
            height: Int,
            alignmentLines: Map<AlignmentLine, Int>,
            rulers: (RulerScope.() -> Unit)?,
            placementBlock: Placeable.PlacementScope.() -> Unit,
        ): MeasureResult {
            block = placementBlock
            return object : MeasureResult {
                override val width = width
                override val height = height
                override val alignmentLines = alignmentLines
                override fun placeChildren() = Unit
            }
        }
    }

    private class Places(override val parentWidth: Int) : Placeable.PlacementScope() {
        override val parentLayoutDirection = LayoutDirection.Ltr
    }

    private class Row(name: Int, note: Int, on: Boolean, width: Int = 393) {
        val icon = Part(18, 18)
        val name = Part(name, 22)
        val note = Part(note, 16)
        val star = Part(48, 48)
        val check = if (on) Part(18, 18) else null
        private val scope = Scope()
        val result: MeasureResult = with(ModelRowLayout) {
            scope.measure(listOfNotNull(icon, this@Row.name, this@Row.note, star, check), Constraints(minWidth = width, maxWidth = width))
        }

        init {
            // The scope `layout` makes for itself belongs to a window; its block is handed one of ours instead.
            scope.block!!(Places(width))
        }
    }

    private val names = listOf(40, 71, 120, 235, 900)
    private val notes = listOf(0, 52, 130, 700)

    @Test fun `the stars stand in one column at the right edge`() {
        val stars = names.flatMap { a -> notes.flatMap { b -> listOf(true, false).map { Row(a, b, it).star.x } } }
        assertEquals(setOf(393 - 48), stars.toSet())
    }

    @Test fun `the check stands beside the star`() {
        for (a in names) for (b in notes) assertEquals(393 - 48 - 12 - 18, Row(a, b, on = true).check!!.x)
    }

    @Test fun `no words reach the check or the star, and the note follows the name`() {
        for (a in names) for (b in notes) for (on in listOf(true, false)) {
            val r = Row(a, b, on)
            val end = (r.check ?: r.star).x - 12
            assertTrue(r.name.x + r.name.wide <= end, "name $a $b $on")
            assertTrue(r.note.wide == 0 || r.note.x + r.note.wide <= end, "note $a $b $on")
            assertEquals(r.name.x + r.name.wide + 12, r.note.x)
        }
    }

    @Test fun `a long name leaves room for the note, as in the prototype`() {
        val r = Row(900, 130, on = false)
        assertEquals(393 * 60 / 100, r.name.wide)
        assertTrue(r.note.wide > 0)
    }

    @Test fun `48 high, in the middle, also on a narrow phone`() {
        val r = Row(120, 52, on = true, width = 320)
        assertEquals(48, r.result.height)
        assertEquals(listOf(15, 13, 16, 0, 15), listOf(r.icon, r.name, r.note, r.star, r.check!!).map { it.y })
        assertEquals(320 - 48, r.star.x)
    }
}
