package dev.terncode.feature.thread

import android.content.Context
import dev.terncode.feature.thread.view.MachineMark
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.TailStore
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.ThreadFrame
import dev.terncode.feature.thread.view.ThreadSource
import dev.terncode.feature.thread.view.ThreadWatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Where an open thread comes from. This is the release and debug side: no machine, and nothing is there until the sync
 * core is wired (a later task). The bench build has its own.
 */
object ThreadStart {
    @Suppress("UNUSED_PARAMETER")
    fun source(context: Context, environmentId: String, threadId: String): ThreadSource = EmptyThread
}

private object EmptyThread : ThreadSource {
    override val frame: StateFlow<ThreadFrame> = MutableStateFlow(ThreadFrame("Thread", "", MachineMark("", 0, false)))
    override val outgoing: StateFlow<List<Outgoing>> = MutableStateFlow(emptyList())
    override val tails: TailStore = object : TailStore {
        override fun read(): StoredTail? = null
        override fun write(tail: StoredTail) = Unit
    }

    override fun watch(watcher: ThreadWatcher) = AutoCloseable { }
    override fun dispatch(action: ThreadAction) = Unit
    override fun detail(itemId: String, tell: (StepContent) -> Unit) = AutoCloseable { }
}
