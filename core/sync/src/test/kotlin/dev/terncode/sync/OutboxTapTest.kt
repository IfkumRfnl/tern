package dev.terncode.sync

import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.outbox.RefusalKind
import dev.terncode.sync.outbox.ThreadFacts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** "Send the same message again", what is overtaken, and what was said when: what the suites of `:core:testing` leave open. */
class OutboxTapTest {
    private val clock = FakeClock()
    private val rows = Rows()
    private val sent = ArrayList<String>()
    private var ids = 0

    private fun start() = Outbox(
        OutboxPorts(object : OutboxTransport { override fun send(command: OutboxCommand) { sent += command.commandId } }, rows, clock::nowMillis, { "$it-${++ids}" }),
    )

    private var outbox = start()

    /** A window that proves nothing. */
    private object Short : ThreadFacts {
        override val sequence get() = 0L

        override fun hasMessage(messageId: String) = false

        override fun isPending(requestId: String) = false

        override fun showsAllSince(serverMillis: Long?) = false
    }

    private object Whole : ThreadFacts by Short {
        override fun showsAllSince(serverMillis: Long?) = true
    }

    private fun submit() = outbox.submit(NewCommand("t", Effect.Message) { c, _ -> c })

    private fun pass(millis: Long) {
        clock.advance(millis)
        outbox.tick()
    }

    /** Sent, lost, two minutes over. */
    private fun lost(): String {
        outbox.connected()
        return submit().also {
            outbox.disconnected()
            pass(130_000)
        }
    }

    private fun lookUp() {
        outbox.connected()
        outbox.synchronized("t", Short)
    }

    private fun sends(id: String) = sent.count { it == id }

    @Test
    fun `a tap goes out without a look-up where there can be none, also after a restart`() {
        val id = lost()
        outbox.sendAgain(id)
        outbox = start()
        outbox.connected()
        assertEquals(1, sends(id))
        outbox.cannotLookUp("t")
        assertEquals(2, sends(id))
    }

    @Test
    fun `without a tap nothing goes out there`() {
        val id = lost()
        outbox.connected()
        outbox.cannotLookUp("t")
        assertEquals(1, sends(id))
    }

    @Test
    fun `a tap that ran out is over, whatever the clock says then`() {
        val id = lost()
        outbox.sendAgain(id)
        pass(121_000)
        clock.now -= 110_000
        lookUp()
        pass(1_000)
        assertEquals(1, sends(id))
        assertEquals(OutboxStatus.Unknown, outbox.status(id))
    }

    @Test
    fun `what was passed never goes by itself, whatever the clock says, also after a restart`() {
        for (restart in listOf(false, true)) {
            rows.rows.clear()
            sent.clear()
            outbox = start()
            outbox.connected()
            val first = submit()
            val second = submit()
            outbox.disconnected()
            pass(130_000)
            lookUp()
            assertEquals(listOf(1, 1), listOf(first, second).map(::sends))
            outbox.reply(second, OutboxReply.Accepted(1))
            outbox.disconnected()
            if (restart) outbox = start()
            clock.now -= 125_000
            lookUp()
            pass(1_000)
            assertEquals(1, sends(first), "restart $restart")
            clock.now += 125_000
        }
    }

    @Test
    fun `the first reason is kept when the repeat is told that it was rejected before`() {
        outbox.connected()
        outbox.synchronized("t", Short)
        val id = submit()
        outbox.reply(id, OutboxReply.Refused("The run is over.", RefusalKind.Ambiguous))
        assertEquals(null, outbox.refusal(id))
        outbox.synchronized("t", Short)
        assertEquals(2, sends(id))
        outbox.reply(id, OutboxReply.Refused("Command c was previously rejected: Failed.", RefusalKind.PreviouslyRejected))
        assertEquals("The run is over.", outbox.refusal(id))
        assertEquals("The run is over.", start().refusal(id))
    }

    /** Found by 60,000 seeds (T-0104e): its row said tapped and not delivered, which nobody could read after a restart. */
    @Test
    fun `a tapped one that ends before it could go out is readable after a restart`() {
        for (isOvertaken in listOf(false, true)) {
            rows.rows.clear()
            outbox = start()
            val id = lost()
            outbox.sendAgain(id)
            if (isOvertaken) outbox.submit(NewCommand("t", Effect.Message) { c, _ -> c })
            outbox.connected()
            outbox.gone("t")
            pass(30_001)
            assertEquals(OutboxStatus.NotDelivered, outbox.status(id), "$isOvertaken")
            outbox = start()
            assertEquals(OutboxStatus.NotDelivered, outbox.status(id), "$isOvertaken, after a restart")
        }
    }

    @Test
    fun `what the server has a receipt for is not opened again by a late answer to an earlier send`() {
        outbox.connected()
        val id = submit()
        outbox.reply(id, OutboxReply.Refused("busy", RefusalKind.Ambiguous))
        outbox.synchronized("t", Whole)
        outbox.reply(id, OutboxReply.Refused("rejected before", RefusalKind.PreviouslyRejected))
        assertEquals(OutboxStatus.Rejected, outbox.status(id))
        outbox.reply(id, OutboxReply.Refused("late", RefusalKind.Ambiguous))
        outbox.reply(id, OutboxReply.Refused("late", RefusalKind.BeforeAnything))
        assertEquals(OutboxStatus.Rejected, outbox.status(id))
        assertTrue(outbox.list("t").single().canDiscard)
        outbox.reply(id, OutboxReply.Accepted(7))
        assertEquals(OutboxStatus.Acked, outbox.status(id), "an acceptance ends it all the same")
    }

    @Test
    fun `a refusal after a Retry is one of a repeat`() {
        outbox.connected()
        val id = submit()
        outbox.disconnected()
        pass(130_000)
        outbox.connected()
        outbox.synchronized("t", Whole)
        pass(30_001)
        assertEquals(OutboxStatus.NotDelivered, outbox.status(id))
        outbox.retry(id)
        assertEquals(2, sends(id))
        outbox.reply(id, OutboxReply.Refused("no", RefusalKind.BeforeAnything))
        assertEquals(OutboxStatus.Unknown, outbox.status(id), "it says nothing about the first send")
    }

    @Test
    fun `the first message waits while nobody knows whether its thread was made`() {
        outbox.connected()
        val create = outbox.submit(NewCommand("t", Effect.Create) { c, _ -> c })
        outbox.disconnected()
        val message = submit()
        outbox.connected()
        outbox.gone("t")
        assertEquals(listOf(1, 0), listOf(create, message).map(::sends), "overtaken, and just sent")
        pass(29_000)
        assertEquals(0, sends(message))
        pass(2_000)
        assertEquals(OutboxStatus.NotDelivered, outbox.status(create))
        assertEquals(1, sends(message))
    }

    /** Rows as T-0104b wrote them. */
    @Test
    fun `a row of before decision 011 is read, and taken for one that was sent more than once`() {
        outbox.connected()
        val id = submit()
        val row = rows.rows.getValue(id)
        val fields = row.state.split('\u001f')
        // Version, check, then nine fields that stayed, the length of the request, and request and message.
        val old = fields.drop(2).take(9) + listOf("0", "")
        val text = old.joinToString("\u001f")
        val crc = java.util.zip.CRC32()
        for (part in listOf(row.command.commandId, "t", row.command.messageId.orEmpty(), row.command.payload, text)) {
            crc.update(part.toByteArray())
            crc.update(0xff)
        }
        rows.rows[id] = OutboxRow(row.command, "2\u001f${crc.value}\u001f$text")
        outbox = start()
        assertEquals(OutboxStatus.Unknown, outbox.status(id))
        outbox.reply(id, OutboxReply.Refused("no", RefusalKind.BeforeAnything))
        assertEquals(OutboxStatus.Unknown, outbox.status(id), "nobody knows whether that was the first send")
        outbox.reply(id, OutboxReply.Refused("no", RefusalKind.PreviouslyRejected))
        assertEquals(OutboxStatus.Rejected, outbox.status(id))
        assertTrue(rows.rows.getValue(id).state.startsWith("3"))
    }
}
