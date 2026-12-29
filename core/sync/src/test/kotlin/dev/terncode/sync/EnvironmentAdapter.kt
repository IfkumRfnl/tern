package dev.terncode.sync

import dev.terncode.protocol.decode.direct.DecodeException
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.testing.outbox.CreateThread
import dev.terncode.testing.outbox.Intent
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.session.EnvironmentPorts
import dev.terncode.testing.session.EnvironmentUnderTest
import dev.terncode.testing.session.SessionUnderTest
import dev.terncode.testing.session.ThreadAnswer
import dev.terncode.testing.session.ThreadWatcher
import dev.terncode.testing.session.ValueSink

/** [EnvironmentSync] behind the seam of `:core:testing`: values are decoded here, as [DecodeLane] does it. */
class EnvironmentAdapter(private val ports: EnvironmentPorts, starts: Boolean) : EnvironmentUnderTest {
    constructor(ports: EnvironmentPorts) : this(ports, true)

    private val transport = object : SyncTransport {
        override fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>): Cancellable {
            val handle = ports.server.subscribe(request.threadId, request.afterSequence, object : ValueSink {
                override fun received(values: List<String>) = decoded(values, sink)

                override fun failed(message: String) = sink.failed(StreamFailure.Refused(message))

                override fun unauthorized(message: String) = sink.failed(StreamFailure.Refused(message, true))

                override fun receivedWithPoison(values: List<String>, at: Int) = sink.received(values.mapIndexed { i, value -> if (i == at) poison(value) else ThreadInput.decode(value) })
            })
            return Cancellable { handle.cancel() }
        }

        override fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>) = Cancellable { }

        override fun turnItem(threadId: String, itemId: String, done: (TurnItem?) -> Unit) =
            ports.server.turnItem(threadId, itemId) { text -> done(text?.let(DirectDecoder::turnItem)) }
    }

    private fun decoded(values: List<String>, sink: StreamSink<ThreadInput>) {
        val good = ArrayList<ThreadInput>()
        var isBroken = false
        for (value in values) {
            try {
                good += ThreadInput.decode(value)
            } catch (_: DecodeException) {
                isBroken = true
                break
            }
        }
        if (good.isNotEmpty()) sink.received(good)
        if (isBroken) sink.failed(StreamFailure.Unreadable)
    }

    private val http = object : SyncHttp {
        override fun thread(threadId: String, done: (ThreadLoad) -> Unit) = ports.server.thread(threadId) { answer ->
            done(if (answer == ThreadAnswer.Missing) ThreadLoad.Missing else ThreadLoad.Unavailable)
        }

        override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) = ports.server.history(request.threadId, request.cursor) { page ->
            done(if (page == null) HistoryLoad.Failed("no page") else HistoryLoad.Page(DirectDecoder.historyPage(page)))
        }

        override fun shell(request: ShellRequest, done: (ShellLoad) -> Unit) = Cancellable { }.also { done(ShellLoad.Failed) }

        override fun serverMillis() = ports.clock.serverMillis()
    }

    private val cache = object : SyncStore {
        override fun loadThread(threadId: String, done: (CachedThread?) -> Unit) = ports.cache.load(threadId) { text -> done(text?.let(CachedThread::decode)) }

        override fun saveThread(thread: CachedThread, change: ThreadChange) = ports.cache.save(thread.threadId, thread.encode())

        override fun removeThread(threadId: String) = ports.cache.remove(threadId)

        override fun loadShell(done: (CachedShell?) -> Unit) = done(null)

        override fun saveShell(shell: CachedShell, change: ShellChange) = Unit
    }

    private val clock = object : SyncClock {
        override fun nowMillis() = ports.clock.nowMillis()

        override fun after(delayMillis: Long, task: () -> Unit): Cancellable {
            val handle = ports.clock.after(delayMillis, task)
            return Cancellable { handle.cancel() }
        }
    }

    val syncPorts = SyncPorts(transport, http, cache, clock, problems = { _, _ -> })

    private val sync = EnvironmentSync(
        syncPorts,
        OutboxPorts(
            object : OutboxTransport {
                override fun send(command: OutboxCommand) = ports.server.send(Words.out(command))

                override fun replyOverdue(commandId: String) = ports.server.replyOverdue(commandId)
            },
            Words.store(ports.store), ports.clock::nowMillis, ports.ids::next, ports.listener::changed, serverMillis = ports.clock::serverMillis,
        ),
    ) { _, _ -> }

    init { if (starts) sync.start() }

    override fun connected() = sync.connected(ServerTraits(null, pagedThreadSnapshots = true))

    override fun disconnected() = sync.disconnected()

    override fun open(threadId: String, watcher: ThreadWatcher): SessionUnderTest = Session(sync.openThread(threadId) { _, _ -> watcher.changed() })

    private class Session(private val open: OpenThread) : SessionUnderTest {
        override fun close() = open.close()

        override fun cursor() = open.session.cursor

        override fun view() = CanonicalView.thread(open.session.state)

        override fun error() = open.session.state.error

        override fun loadEarlier() = open.session.loadEarlier { }

        override fun reconcilePendingWork() = open.session.reconcilePendingWork()
    }

    override fun submit(intent: Intent) = sync.submit(Words.new(intent))

    override fun create(create: CreateThread) = sync.submit(Words.new(create))

    override fun retry(commandId: String) = sync.retry(commandId)

    override fun sendAgain(commandId: String) = sync.sendAgain(commandId)

    override fun discard(commandId: String) = sync.discard(commandId)

    override fun reply(commandId: String, reply: Reply) = sync.reply(commandId, Words.reply(reply))

    override fun status(commandId: String) = sync.status(commandId)?.let { Status.valueOf(it.name) }
}
