package dev.terncode.sync

import dev.terncode.protocol.model.EventPayload
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadSession
import dev.terncode.testing.session.EnvironmentPorts
import dev.terncode.testing.session.LoneSessionUnderTest
import dev.terncode.testing.session.ThreadWatcher

/** An event of a message without a message: whatever applies it falls over (core/testing/evidence/T-0104c/lone-adapter.txt). */
fun poison(value: String): ThreadInput {
    val sequence = Regex("\"sequence\":(\\d+)").find(value)!!.groupValues[1]
    val message = """{"createdBy":"agent","creationSource":"provider","id":"message-x","threadId":"thread-gen","runId":"run-1","nodeId":null,"role":"assistant","text":"x","attachments":[],""" +
        """"streaming":true,"createdAt":"2026-06-20T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"}"""
    val event = """{"id":"e","threadId":"thread-gen","occurredAt":"2026-06-20T00:00:01.000Z","type":"message.updated","payload":$message}"""
    val input = ThreadInput.decode("""{"kind":"event","sequence":$sequence,"event":$event}""") as ThreadInput.Event
    EventPayload.OfMessage::class.java.getDeclaredField("message").apply { isAccessible = true }.set(input.event.payload, null)
    return input
}

/** A session with nothing around it. */
class LoneAdapter(ports: EnvironmentPorts, threadId: String, watcher: ThreadWatcher) : LoneSessionUnderTest {
    private val session = ThreadSession(threadId, EnvironmentAdapter(ports, false).syncPorts) { _, _ -> watcher.changed() }.also { it.open() }

    override fun connected() = session.connected(true)

    override fun disconnected() = session.disconnected()

    override fun close() { session.close() }

    override fun cursor() = session.cursor

    override fun view() = CanonicalView.thread(session.state)

    override fun error() = session.state.error

    override fun loadEarlier() = session.loadEarlier { }

    override fun reconcilePendingWork() = session.reconcilePendingWork()
}
