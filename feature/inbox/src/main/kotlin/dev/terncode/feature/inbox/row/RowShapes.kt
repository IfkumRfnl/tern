package dev.terncode.feature.inbox.row

import android.content.Context
import androidx.compose.ui.unit.Density
import dev.terncode.design.traceSection
import dev.terncode.feature.inbox.model.GroupDiff
import dev.terncode.feature.inbox.model.InboxRow

/** Finished rows by content, for one [RowStyle]. Main thread. Bounded: a screen shows a dozen. */
internal class RowShapes(private val style: RowStyle, private val clock: () -> Long = System::currentTimeMillis) {
    private val kept = object : LinkedHashMap<InboxRow, RowShape>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<InboxRow, RowShape>) = size > LIMIT
    }

    init {
        Warm.take(style.key)?.forEach { kept[it.row] = it }
    }

    /** The shape with the label of this moment. [machine]: the row's machine, with more than one; [diff]: in a group. */
    fun of(row: InboxRow, machine: MachineMark?, diff: GroupDiff? = null): RowShape {
        val now = clock()
        val label = style.rowLabel(row, now)
        kept[row]?.let { if (it.label == label && it.row === row && it.machine == machine && it.diff == diff) return it }
        return traceSection("tern row") {
            style.shape(row, label, now, machine, diff).also { kept[row] = it }
        }
    }

    fun now(): Long = clock()

    private companion object {
        const val LIMIT = 160
    }
}

/** Rows shaped on another thread while the process starts; the first frame finds them done. */
internal object Warm {
    @Volatile
    private var ready: Pair<String, List<RowShape>>? = null

    /** Any thread but the main one. Waits for the fonts. */
    fun run(context: Context, rows: List<InboxRow>) {
        traceSection("tern warm rows") {
            val res = context.resources
            val style = RowStyle(res, Density(context), res.displayMetrics.widthPixels)
            val now = System.currentTimeMillis()
            ready = style.key to rows.map { style.shape(it, style.rowLabel(it, now), now, null) }
        }
    }

    fun take(key: String): List<RowShape>? = ready?.takeIf { it.first == key }?.second.also { ready = null }
}
