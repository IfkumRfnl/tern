// Ported from T3 Code packages/shared/src/orchestrationV2BoundedSnapshot.ts at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.ThreadProjection
import dev.terncode.protocol.model.ThreadSnapshot
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.Visibility
import dev.terncode.sync.list.Chunked

/** Undoes what the server left out of a snapshot and brings it into the form of the state. Off the sync thread. */
internal object BoundedSnapshot {
    fun restore(snapshot: ThreadSnapshot): ThreadData {
        BodyRestore.snapshot(snapshot.projection)
        return data(snapshot)
    }

    /** Of a window that was restored before it was kept. */
    fun data(snapshot: ThreadSnapshot): ThreadData {
        val projection = snapshot.projection
        val items = if (snapshot.turnItemsOmitLocalVisible) withLocalVisible(projection) else projection.turnItems
        return ThreadData(projection.thread, Records.of(projection), Chunked.of(items), Chunked.of(projection.visibleTurnItems), projection.updatedAt)
    }

    /** The items of the thread's own rows lead the full list. */
    private fun withLocalVisible(projection: ThreadProjection): List<TurnItem> {
        val out = ArrayList<TurnItem>(projection.visibleTurnItems.size + projection.turnItems.size)
        for (row in projection.visibleTurnItems) {
            if (row.visibility == Visibility.Local || row.sourceThreadId == projection.thread.id) out += row.item
        }
        return if (out.isEmpty()) projection.turnItems else out.apply { addAll(projection.turnItems) }
    }
}
