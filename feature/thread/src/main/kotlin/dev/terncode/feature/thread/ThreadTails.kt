package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.model.Timeline
import dev.terncode.feature.thread.sync.SyncView
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.sync.thread.ThreadState
import java.time.ZoneId

/** What a thread that nobody has on screen would leave for its next visit. Any thread, but not the main one. */
object ThreadTails {
    fun of(state: ThreadState, threadId: String): StoredTail? {
        val view = SyncView(state, threadId)
        val list = Timeline(ZoneId.systemDefault()).apply(view, listOf(ViewChange.EVERYTHING), Engine.FIRST_TEXT).list
        return if (list.entries.isEmpty()) null else TailCodec.encode(list, view.sequence)
    }
}
