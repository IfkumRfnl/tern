package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.Timeline
import dev.terncode.feature.thread.sync.SyncView
import dev.terncode.feature.thread.sync.changeOf
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.Cancellable
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.ShellLoad
import dev.terncode.sync.ShellRequest
import dev.terncode.sync.ShellSubscription
import dev.terncode.sync.StreamSink
import dev.terncode.sync.SyncClock
import dev.terncode.sync.SyncHttp
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.SyncProblems
import dev.terncode.sync.SyncStore
import dev.terncode.sync.SyncTransport
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.ThreadSubscription
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.sync.thread.ThreadState
import java.io.File
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A real session over the golden streams, and the timeline that its own change hints keep up. */
class SyncViewsTest {
    private class Transport : SyncTransport {
        var sink: StreamSink<ThreadInput>? = null

        override fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>): Cancellable {
            this.sink = sink
            return Cancellable { }
        }

        override fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>) = Cancellable { }
        override fun turnItem(threadId: String, itemId: String, done: (TurnItem?) -> Unit) = done(null)
    }

    private object Http : SyncHttp {
        override fun thread(threadId: String, done: (ThreadLoad) -> Unit) = done(ThreadLoad.Unavailable)
        override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) = done(HistoryLoad.Failed("none"))
        override fun shell(request: ShellRequest, done: (ShellLoad) -> Unit): Cancellable = Cancellable { }
    }

    private object Store : SyncStore {
        override fun loadThread(threadId: String, done: (CachedThread?) -> Unit) = done(null)
        override fun saveThread(thread: CachedThread, change: ThreadChange) = Unit
        override fun removeThread(threadId: String) = Unit
        override fun loadShell(done: (CachedShell?) -> Unit) = done(null)
        override fun saveShell(shell: CachedShell, change: ShellChange) = Unit
    }

    private object Clock : SyncClock {
        override fun nowMillis() = 0L
        override fun after(delayMillis: Long, task: () -> Unit) = Cancellable { }
    }

    private class Follower(private val name: String) {
        private val kept = Timeline(ZoneOffset.UTC)
        var told = 0

        fun changed(state: ThreadState, change: ThreadChange) {
            val view = SyncView(state, "thread-gen")
            val a = kept.apply(view, listOf(changeOf(change)))
            val b = Timeline(ZoneOffset.UTC).apply(view, listOf(ViewChange.EVERYTHING))
            assertEquals(b.list.entries.map { it.key }, a.list.entries.map { it.key }, name)
            for (i in 0 until b.list.size) assertTrue(a.list[i].looksLike(b.list[i]), "$name: ${a.list[i]}")
            assertEquals(b.run, a.run, name)
            told++
        }
    }

    private fun replay(file: File): Int {
        val transport = Transport()
        val follower = Follower(file.name)
        // The core catches what a listener throws.
        var problem: Throwable? = null
        val session = ThreadSession("thread-gen", SyncPorts(transport, Http, Store, Clock, SyncProblems { _, e -> problem = problem ?: e })) { state, change -> follower.changed(state, change) }
        session.open()
        for (line in file.readLines()) when {
            line.startsWith("S {") -> session.connected(true)
            line.startsWith("V {") -> transport.sink?.received(listOf(ThreadInput.decode(line.drop(2))))
        }
        problem?.let { throw it }
        return follower.told
    }

    @Test
    fun `the hints of the core keep a timeline up to date`() {
        val told = Goldens.files().filter { it.parentFile.name == "thread" }.sumOf { replay(it) }
        println("changes told by the core: $told")
        assertTrue(told > 500, "$told")
    }
}
