package dev.terncode.shell

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.nav.BackEntry
import dev.terncode.nav.BackStack
import dev.terncode.nav.Destination

/** From [x], [width] wide, in pixels. */
@Immutable
data class Pane(val x: Int, val width: Int)

/**
 * Where the screens of the stack stand: above one another in a narrow window; the inbox beside the others in a wide one;
 * in a wider one a tool of a thread beside that thread. [list] is 0 in a narrow window.
 */
@Immutable
data class Panes(val total: Int = 0, val list: Int = 0, val tools: Int = 0) {
    val wide: Boolean get() = list > 0

    /** A thread keeps this much of what the list leaves when a tool stands beside it. */
    private val middle: Int get() = total - list - tools

    fun of(column: Int, beside: Boolean): Pane = when {
        !wide -> Pane(0, total)
        column == 0 -> Pane(0, list)
        column == 2 -> Pane(list + middle, tools)
        beside -> Pane(list, middle)
        else -> Pane(list, total - list)
    }

    companion object {
        /** [total], [height] and [density] of the window without its edges. */
        fun of(total: Int, height: Int, density: Float, hinge: Pane? = null): Panes {
            val dp = total / density
            if (dp < TWO) return Panes(total)
            val list = if (hinge != null) hinge.x else ((dp * 0.36f).coerceIn(290f, 400f) * density).toInt()
            val tools = if (dp >= THREE && height / density >= TALL) ((total - list) * 0.5f).toInt() else 0
            return Panes(total, list, tools)
        }

        private const val TWO = 600f
        private const val THREE = 840f

        /** A phone on its side is wide, and too low for three. */
        private const val TALL = 480f
    }
}

/** The panes as they are, and which screen stands in which. Main thread. */
@Stable
internal class PaneState(private val stack: BackStack<Destination>) {
    var panes by mutableStateOf(Panes())

    private fun isTool(to: Destination) = to is Destination.Changes || to is Destination.At && FeatureKey.entries.firstOrNull { it.name == to.feature } in TOOLS

    /** 0: the list. 1: beside it. 2: a tool beside its thread. */
    fun column(entry: BackEntry<Destination>): Int {
        val all = stack.entries
        val at = all.indexOfFirst { it === entry }
        if (!panes.wide || at <= 0) return 0
        if (panes.tools == 0 || !isTool(entry.value)) return 1
        // All that stands on the thread is a tool of it.
        var i = at
        while (i > 0 && isTool(all[i].value)) i--
        return if (all[i].value is Destination.Thread) 2 else 1
    }

    fun of(entry: BackEntry<Destination>): Pane {
        val column = column(entry)
        val top = stack.top
        return panes.of(if (stack.entries.firstOrNull() === entry) 0 else column, beside = column == 1 && panes.tools > 0 && column(top) == 2)
    }

    fun hasTools(): Boolean = panes.tools > 0 && column(stack.top) == 2

    fun isVisible(index: Int): Boolean {
        val all = stack.entries
        if (!panes.wide) return stack.isVisible(index)
        if (index == 0) return true
        val column = column(all[index])
        return (index + 1..all.lastIndex).none { all[it].settled && (column(all[it]) == column || column == 2 && column(all[it]) == 1) }
    }

    /** It is seen whole and can be used: in front, or beside what is in front. */
    fun isFront(to: Destination): Boolean {
        val all = stack.entries
        val top = stack.top
        if (top.value == to) return true
        if (!panes.wide) return false
        if (to == Destination.Inbox) return true
        if (column(top) != 2) return false
        return all.lastOrNull { column(it) == 1 }?.value == to
    }

    private companion object {
        val TOOLS = setOf(FeatureKey.Files, FeatureKey.Git, FeatureKey.Terminal, FeatureKey.Browser, FeatureKey.Agents, FeatureKey.Page, FeatureKey.PullRequests, FeatureKey.Devices)
    }
}
