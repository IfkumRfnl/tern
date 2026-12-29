package dev.terncode.design.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Dp
import dev.terncode.design.icons.IconShape
import dev.terncode.design.tokens.Motion
import kotlin.math.max
import kotlin.math.min

@Immutable
sealed interface MenuItem {
    class Action(
        val text: String,
        val icon: IconShape? = null,
        val sub: String? = null,
        val danger: Boolean = false,
        val selected: Boolean = false,
        /** In place of an icon; gets the colour it would have. */
        val lead: (@Composable (Color) -> Unit)? = null,
        /** Drawn greyed, as a choice that cannot be had; a tap still reaches [onClick], which says why. */
        val dimmed: Boolean = false,
        val onClick: () -> Unit,
    ) : MenuItem

    data object Line : MenuItem
}

enum class MenuAlign { Start, Center, End }

/**
 * [up] prefers the side above the anchor. Without [width] the widest item decides, 208 dp at least.
 */
@Immutable
class MenuPlace(
    val align: MenuAlign = MenuAlign.Start,
    val up: Boolean = false,
    val width: Dp? = null,
    val head: String? = null,
)

/** Remembers where a control is, so a menu can open at it. Cheap: no state, read when the menu opens. */
@Stable
class Anchor {
    internal var at: LayoutCoordinates? = null

    fun bounds(): Rect = at?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero
}

fun Modifier.anchor(anchor: Anchor): Modifier = onPlaced { anchor.at = it }

@Stable
class MenuState internal constructor(
    internal val anchor: Rect,
    internal val items: List<MenuItem>,
    internal val place: MenuPlace,
    private val owner: Overlays,
    private val onClosed: () -> Unit,
) : Layer() {
    private val fade = Fade(owner.scope)
    internal val shown: Float get() = fade.value

    /** Decided by the first layout; which way it slides in. */
    internal var opensUp by mutableStateOf(false)

    internal fun open() = fade.to(1f, Motion.FADE_MS, Motion.ease)

    override fun close() {
        if (closing) return
        closing = true
        fade.to(0f, Motion.PRESS_MS, { it }) { owner.remove(this) }
        onClosed()
    }

    /** Closing and acting are one step: the action may open the next layer at once. */
    internal fun pick(item: MenuItem.Action) {
        close()
        item.onClick()
    }
}

/**
 * `openMenu` of core.js: 12 dp from the edges, 8 dp from the anchor. Pixels, relative to the host. [top] and [bottom]:
 * the system bars, which a menu never goes under.
 */
internal class MenuFrame(private val width: Float, private val height: Float, private val px: Float, private val top: Float = 0f, private val bottom: Float = 0f) {
    class Spot(val left: Float, val top: Float, val up: Boolean)

    fun spot(a: Rect, menuWidth: Float, menuHeight: Float, place: MenuPlace): Spot {
        val edge = 12f * px
        val gap = 8f * px
        val wish = when (place.align) {
            MenuAlign.Start -> a.left
            MenuAlign.Center -> a.center.x - menuWidth / 2
            MenuAlign.End -> a.right - menuWidth
        }
        val left = max(edge, min(wish, max(edge, width - menuWidth - edge)))
        val above = a.top - menuHeight - gap
        val below = a.bottom + gap
        val fitsAbove = above >= top + edge
        val fitsBelow = below + menuHeight <= height - bottom - edge
        val up = if (place.up) fitsAbove || !fitsBelow else !fitsBelow
        return Spot(left, if (up) max(top + edge, above) else max(top + edge, min(below, height - bottom - menuHeight - edge)), up)
    }

    /** The tallest the menu may be: between the bars, and above its anchor when it opens upwards and there is room there. */
    fun tallest(a: Rect, place: MenuPlace): Float {
        val edge = 12f * px
        val all = height - top - bottom - 2 * edge
        val aboveAnchor = a.top - 8f * px - top - edge
        return if (place.up && a != Rect.Zero && aboveAnchor >= 240f * px) min(all, aboveAnchor) else all
    }
}
