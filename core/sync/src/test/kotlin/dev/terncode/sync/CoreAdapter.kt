package dev.terncode.sync

import dev.terncode.protocol.decode.direct.DecodeException
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellIdentity
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.shell.ShellSession
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.testing.CoreUnderTest
import dev.terncode.testing.StreamUnderTest
import dev.terncode.testing.WorkPagesUnderTest

/** Nothing happens by itself: time stands still until a test moves it. */
class FakeClock : SyncClock {
    private class Task(val at: Long, val run: () -> Unit) { var isCancelled = false }

    private val tasks = ArrayList<Task>()
    var now = 1_000_000L

    /** By how much the time of day was set. */
    var isSetBy = 0L

    override fun nowMillis() = now + isSetBy

    override fun elapsedMillis() = now

    override fun after(delayMillis: Long, task: () -> Unit): Cancellable {
        val scheduled = Task(now + delayMillis, task).also { tasks += it }
        return Cancellable { scheduled.isCancelled = true }
    }

    fun advance(millis: Long) {
        val end = now + millis
        while (true) {
            val next = tasks.filter { !it.isCancelled && it.at <= end }.minByOrNull { it.at } ?: break
            tasks.remove(next)
            now = maxOf(now, next.at)
            next.run()
        }
        now = end
    }

    val isIdle get() = tasks.none { !it.isCancelled }
}

/** A socket that records what was asked and lets the test answer. */
open class FakeTransport : SyncTransport {
    val threadRequests = ArrayList<ThreadSubscription>()
    val threadSinks = ArrayList<StreamSink<ThreadInput>>()
    val shellRequests = ArrayList<ShellSubscription>()
    val shellSinks = ArrayList<StreamSink<ShellInput>>()
    var turnItem: (String) -> TurnItem? = { null }
    var cancelled = 0

    override fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>): Cancellable {
        threadRequests += request
        threadSinks += sink
        return Cancellable { cancelled++ }
    }

    override fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>): Cancellable {
        shellRequests += request
        shellSinks += sink
        return Cancellable { cancelled++ }
    }

    override fun turnItem(threadId: String, itemId: String, done: (TurnItem?) -> Unit) = done(turnItem(itemId))
}

open class FakeHttp : SyncHttp {
    val pages = ArrayDeque<String>()
    var thread: ThreadLoad = ThreadLoad.Unavailable
    var shell: ShellLoad = ShellLoad.Failed
    val threadCalls = ArrayList<String>()
    val shellCalls = ArrayList<ShellRequest>()
    val historyCalls = ArrayList<HistoryRequest>()

    override fun thread(threadId: String, done: (ThreadLoad) -> Unit) {
        threadCalls += threadId
        done(thread)
    }

    override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) {
        historyCalls += request
        done(pages.removeFirstOrNull()?.let { HistoryLoad.Page(DirectDecoder.historyPage(it)) } ?: HistoryLoad.Failed("no page"))
    }

    override fun shell(request: ShellRequest, done: (ShellLoad) -> Unit): Cancellable {
        shellCalls += request
        done(shell)
        return Cancellable { }
    }
}

open class FakeStore : SyncStore {
    val threads = LinkedHashMap<String, String>()
    val saves = ArrayList<CachedThread>()
    var shell: CachedShell? = null
    var shellSaves = 0
    val threadChanges = ArrayList<ThreadChange>()
    val shellChanges = ArrayList<ShellChange>()

    override fun loadThread(threadId: String, done: (CachedThread?) -> Unit) = done(threads[threadId]?.let(CachedThread::decode))

    override fun saveThread(thread: CachedThread, change: ThreadChange) {
        threadChanges += change
        saves += thread
        threads[thread.threadId] = thread.encode()
    }

    override fun removeThread(threadId: String) {
        threads.remove(threadId)
    }

    override fun loadShell(done: (CachedShell?) -> Unit) = done(shell)

    override fun saveShell(shell: CachedShell, change: ShellChange) {
        shellChanges += change
        this.shell = shell
        shellSaves++
    }
}

/** The sync core behind the seam of `:core:testing`: one socket per subscription, HTTP that has nothing but history pages. */
class CoreAdapter : CoreUnderTest {
    private val threads = HashMap<String, ThreadUnderTest>()
    private var shell: ShellUnderTest? = null

    override fun thread(threadId: String): StreamUnderTest = threads.getOrPut(threadId) { ThreadUnderTest(threadId) }.subscribe()

    override fun shell(): StreamUnderTest = (shell ?: ShellUnderTest().also { shell = it }).subscribe()

    private class ThreadUnderTest(threadId: String) {
        private val transport = FakeTransport()
        private val http = FakeHttp()
        private val session = ThreadSession(threadId, SyncPorts(transport, http, FakeStore(), FakeClock())) { _, _ -> }
        private var newest: Stream? = null

        init { session.open() }

        fun subscribe(): StreamUnderTest {
            val first = transport.threadSinks.size
            newest?.end = first
            session.connected(pagedSnapshots = true)
            return Stream(first).also { newest = it }
        }

        /** A value goes to the stream the session opened last in this subscription, or nowhere if it opened none. */
        private inner class Stream(private val first: Int) : StreamUnderTest, WorkPagesUnderTest {
            var end: Int? = null

            override fun receive(value: String) {
                val last = (end ?: transport.threadSinks.size) - 1
                if (last < first) return
                val sink = transport.threadSinks[last]
                val read = try {
                    ThreadInput.decode(value)
                } catch (_: DecodeException) {
                    return sink.failed(StreamFailure.Unreadable)
                }
                sink.received(listOf(read))
            }

            override fun mergeHistoryPage(page: String) {
                http.pages += page
                session.loadEarlier { }
                http.pages.clear()
            }

            override fun mergeWorkPage(anchorItemId: String, page: String) {
                http.pages += page
                session.loadWork(anchorItemId) { }
                http.pages.clear()
            }

            override fun cursor() = session.cursor

            override fun view() = CanonicalView.thread(session.state)
        }
    }

    private class ShellUnderTest {
        private val transport = FakeTransport()
        private val session = ShellSession(SyncPorts(transport, FakeHttp(), FakeStore(), FakeClock())) { _, _ -> }
        private var newest: Stream? = null

        init { session.open() }

        fun subscribe(): StreamUnderTest {
            val first = transport.shellSinks.size
            newest?.end = first
            session.connected(ShellIdentity("1.0.0", null, omitIdleSubagents = false, omitOlderSettled = false))
            return Stream(first).also { newest = it }
        }

        private inner class Stream(private val first: Int) : StreamUnderTest {
            var end: Int? = null

            override fun receive(value: String) {
                val last = (end ?: transport.shellSinks.size) - 1
                if (last < first) return
                val sink = transport.shellSinks[last]
                val read = try {
                    ShellInput.decode(value)
                } catch (_: DecodeException) {
                    return sink.failed(StreamFailure.Unreadable)
                }
                sink.received(listOf(read))
            }

            override fun mergeHistoryPage(page: String) = throw UnsupportedOperationException()

            override fun cursor() = session.cursor

            override fun view() = CanonicalView.shell(session.state)
        }
    }
}
