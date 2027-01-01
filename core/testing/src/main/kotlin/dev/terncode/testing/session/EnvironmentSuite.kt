package dev.terncode.testing.session

import dev.terncode.testing.outbox.AnswerRequest
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.SendMessage
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.StoreFailed
import dev.terncode.testing.outbox.StoredCommand
import dev.terncode.testing.session.SessionWorld.Companion.shown
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Decision 008.6, 008.7 and 008.9: the outbox together with the threads it is about. */
abstract class EnvironmentSuite(private val factory: EnvironmentFactory) {
    private fun world() = SessionWorld(factory).also { it.threads[T] = ServerThread(BASE) }

    private fun SessionWorld.send(text: String): String? = try {
        environment.submit(SendMessage(T, text))
    } catch (_: StoreFailed) {
        null
    }

    private fun SessionWorld.accept(): String = environment.submit(AnswerRequest(T, "request-1", "accept"))

    private fun SessionWorld.status(id: String) = environment.status(id)

    /** The command arrives: the thread shows its message. */
    private fun SessionWorld.arrives(command: OutgoingCommand) = append(T) { message(it, command.messageId!!, "user") }

    private fun SessionWorld.reconnect() { disconnect(); connect() }

    // The streams do not notice (008.6, 008.7)

    private class Trouble(val start: (SessionWorld) -> Unit = {}, val watcher: () -> Unit = {})

    private val troubles = mapOf(
        "none" to Trouble(),
        "a store that always fails" to Trouble({ it.storeFails = { true } }),
        "a store that fails every second time" to Trouble({ world -> var calls = 0; world.storeFails = { ++calls % 2 == 0 } }),
        "a store that fails every third time" to Trouble({ world -> var calls = 0; world.storeFails = { ++calls % 3 == 0 } }),
        "a transport that throws" to Trouble({ it.sendFails = true }),
        "a listener of the outbox that throws" to Trouble({ it.listenerFails = true }),
        "a watcher that throws" to Trouble(watcher = { error("the screen fails") }),
        "everything at once" to Trouble({ it.storeFails = { true }; it.sendFails = true; it.listenerFails = true }, { error("the screen fails") }),
    ) + listOf("", "garbage", "{", "\u0000", "x".repeat(100_000)).mapIndexed { i, state ->
        "an unreadable row, $i" to Trouble({ it.rows["cmd-old"] = StoredCommand(OutgoingCommand("cmd-old", T, "msg-old", "old text"), state); it.start() })
    }

    @TestFactory
    fun `trouble of the outbox, the store or a listener is not seen by the streams`(): List<DynamicTest> = troubles.map { (name, trouble) ->
        DynamicTest.dynamicTest(name) {
            val world = world()
            trouble.start(world)
            val open = world.open(T) { trouble.watcher() }
            world.connect()
            world.append(T) { message(it, "message-1", "assistant") }
            val id = world.send("hello")
            world.append(T) { message(it, "msg-old", "user") }
            world.pass(5)
            world.reconnect()
            world.append(T) { request(it, "pending") }
            if (id != null) world.environment.reply(id, Reply.Accepted(105))
            world.append(T) { message(it, "message-2", "assistant") }
            world.pass(5)
            assertEquals(alone(world), shown(open))
            assertNull(open.error())
            assertEquals(2, world.streams.size, "one subscription for each connection")
        }
    }

    private fun alone(world: SessionWorld): Pair<Long, String> {
        val thread = world.threads.getValue(T)
        val other = SessionWorld(factory)
        other.threads[T] = ServerThread(thread.snapshot, thread.log).apply { position = thread.position }
        val open = other.open(T)
        other.connect()
        return shown(open)
    }

    // The clock runs (008.9)

    @Test
    fun `an answer that nobody could send grows old by itself`() {
        val world = world()
        val id = world.accept()
        world.pass(130)
        assertEquals(Status.NotSent, world.status(id))
    }

    @Test
    fun `a reply that does not come is noticed by itself, after the first send and after a repeat`() {
        val world = world()
        world.connect()
        val id = requireNotNull(world.send("hello"))
        world.pass(90)
        assertEquals(listOf(id), world.overdue.map { it.first }.distinct())
        world.overdue.clear()
        world.reconnect()
        assertEquals(2, world.sent.size, "sent again at once")
        val sentAt = world.clock.nowMillis()
        world.pass(8)
        assertTrue(world.overdue.isEmpty(), "${world.overdue} after the repeat at $sentAt")
        world.pass(82)
        assertEquals(listOf(id), world.overdue.map { it.first }.distinct())
    }

    // It looks by itself and closes what it opened (008.9)

    @Test
    fun `an uncertain message opens its thread and closes it when it was sent again and arrived`() {
        val world = world()
        world.connect()
        val id = requireNotNull(world.send("hello"))
        world.reconnect()
        world.pass(1)
        assertEquals(2, world.sent.size)
        world.arrives(world.sent.last())
        world.environment.reply(id, Reply.Accepted(101))
        world.pass(5)
        assertTrue(world.openStreams.isEmpty(), "it left the thread open")
    }

    @Test
    fun `a thread that is not there any more is not asked for again and again`() {
        for (isRetried in listOf(false, true)) {
            val world = world()
            world.connect()
            val id = requireNotNull(world.send("hello"))
            world.disconnect()
            if (isRetried) {
                world.pass(130)
                world.connect()
                world.pass(5)
                world.disconnect()
                world.environment.retry(id)
            }
            world.threads.getValue(T).isGone = true
            world.connect()
            for (round in 1..40) {
                world.pass(5)
                if (world.sent.size > 1) world.environment.reply(id, Reply.Refused("Thread was not found"))
            }
            assertTrue(world.status(id) in setOf(Status.NotDelivered, Status.Rejected), "retried $isRetried: ${world.status(id)}")
            assertTrue(world.openStreams.isEmpty())
            val streams = world.streams.size
            world.pass(120)
            assertEquals(streams, world.streams.size, "it still asks")
        }
    }

    @Test
    fun `an unreadable row opens nothing`() {
        val world = world()
        world.rows["cmd-old"] = StoredCommand(OutgoingCommand("cmd-old", T, "msg-old", "old text"), "garbage")
        world.start()
        world.connect()
        world.pass(130)
        assertTrue(world.streams.isEmpty())
        assertEquals(Status.Unreadable, world.status("cmd-old"))
    }

    private companion object {
        val BASE = ServerSession.load("requests").snapshot
        val T = ServerSession.load("requests").id

        fun event(sequence: Long, type: String, payload: String) =
            """{"kind":"event","sequence":$sequence,"event":{"id":"event-$sequence","threadId":"$T","occurredAt":"2026-06-20T03:03:00.000Z","type":"$type","payload":$payload}}"""

        fun message(sequence: Long, id: String, role: String) = event(
            sequence, "message.updated",
            """{"createdBy":"user","creationSource":"mobile","id":"$id","threadId":"$T","runId":"run-1","nodeId":null,"role":"$role","text":"Text of $id","attachments":[],"streaming":false,"createdAt":"2026-06-20T03:00:00.000Z","updatedAt":"2026-06-20T03:00:00.000Z"}""",
        )

        fun request(sequence: Long, status: String) = event(
            sequence, "runtime-request.updated",
            """{"id":"request-1","nodeId":"node-1","providerTurnId":null,"nativeRequestRef":null,"kind":"command","status":"$status","responseCapability":{"type":"live","providerSessionId":"ps-1","supportsFeedback":false},"createdAt":"2026-06-20T00:03:00.000Z","resolvedAt":null}""",
        )
    }
}
