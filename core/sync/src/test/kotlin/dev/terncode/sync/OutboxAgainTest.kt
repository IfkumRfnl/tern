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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A message goes again as in T3's app: the same one, until the machine answers, and the ones behind it wait. */
class OutboxAgainTest {
    private val clock = FakeClock()
    private val rows = Rows()
    private val sent = ArrayList<String>()
    private var ids = 0
    private var breaks = false

    private fun start() = Outbox(
        OutboxPorts(
            object : OutboxTransport {
                override fun send(command: OutboxCommand) {
                    sent += command.commandId
                    if (breaks) error("the frame did not go out")
                }
            },
            rows, clock::nowMillis, { "$it-${++ids}" },
        ),
    )

    private var outbox = start()

    private fun submit(effect: Effect = Effect.Message) = outbox.submit(NewCommand("t", effect) { c, _ -> c })

    private fun sends(id: String) = sent.count { it == id }

    private fun can(id: String) = outbox.list("t").single { it.command.commandId == id }

    /** In steps of a second, as the clock of the outbox would wake it. */
    private fun pass(seconds: Int) = repeat(seconds) {
        clock.advance(1_000)
        outbox.tick()
    }

    @Test
    fun `however often and however long the connection is lost, the same message goes until it is answered`() {
        outbox.connected()
        val first = submit()
        val second = submit()
        repeat(20) {
            outbox.disconnected()
            pass(600)
            if (it == 9) outbox = start()
            assertEquals(OutboxStatus.Unknown, outbox.status(first))
            outbox.connected()
            assertEquals(it + 2, sends(first), "at once, and nobody has to look first")
        }
        assertEquals(0, sends(second), "it waits behind the first")
        outbox.reply(first, OutboxReply.Accepted(7))
        assertEquals(1, sends(second))
    }

    @Test
    fun `while it cannot be sent it pauses longer and longer, and another connection ends that`() {
        outbox.connected()
        breaks = true
        val id = submit()
        val at = ArrayList<Int>()
        for (second in 1..64) {
            val before = sends(id)
            pass(1)
            if (sends(id) > before) at += second
        }
        assertEquals(listOf(1, 3, 7, 15, 31, 47, 63), at, "1, 2, 4, 8 and then 16 seconds")
        breaks = false
        outbox.connected()
        assertEquals(9, sends(id))
        assertEquals(OutboxStatus.InFlight, outbox.status(id))
    }

    @Test
    fun `an answer and a Stop do not wait for a message that pauses, but for one on its way`() {
        outbox.connected()
        val message = submit()
        val stop = submit(Effect.Receipt)
        assertEquals(0, sends(stop))
        outbox.reply(message, OutboxReply.Refused("busy", RefusalKind.Ambiguous))
        assertEquals(1, sends(stop))
    }

    @Test
    fun `one in doubt can be taken back, with a warning, and never goes again`() {
        outbox.connected()
        val id = submit()
        assertFalse(outbox.discard(id), "it is being sent")
        outbox.disconnected()
        assertTrue(can(id).canDiscard && can(id).mayHaveArrived)
        assertTrue(outbox.discard(id))
        outbox.connected()
        pass(60)
        assertEquals(1, sends(id))
    }

    @Test
    fun `refused every time is a no, with the reason, and it stays one`() {
        outbox.connected()
        val id = submit()
        outbox.reply(id, OutboxReply.Refused("The run is over.", RefusalKind.Ambiguous))
        assertEquals(OutboxStatus.Unknown, outbox.status(id), "it may have been done all the same")
        repeat(2) {
            pass(4)
            outbox.reply(id, OutboxReply.Refused("The run is over.", RefusalKind.Ambiguous))
        }
        assertEquals(OutboxStatus.Rejected, outbox.status(id))
        for (again in listOf(false, true)) {
            if (again) outbox = start()
            outbox.connected()
            pass(60)
            assertEquals(3, sends(id))
            assertEquals("The run is over.", outbox.refusal(id))
            assertTrue(can(id).canDiscard && !can(id).mayHaveArrived)
        }
    }

    @Test
    fun `the first reason is kept when the repeat is told that it was rejected before`() {
        outbox.connected()
        val id = submit()
        outbox.reply(id, OutboxReply.Refused("The run is over.", RefusalKind.Ambiguous))
        assertEquals(null, outbox.refusal(id))
        pass(1)
        assertEquals(2, sends(id))
        outbox.reply(id, OutboxReply.Refused("Command c was previously rejected: Failed.", RefusalKind.PreviouslyRejected))
        assertEquals("The run is over.", outbox.refusal(id))
        assertEquals("The run is over.", start().refusal(id))
    }

    @Test
    fun `what the server has a receipt for is not opened again by a late answer to an earlier send`() {
        outbox.connected()
        val id = submit()
        outbox.reply(id, OutboxReply.Refused("busy", RefusalKind.Ambiguous))
        pass(1)
        outbox.reply(id, OutboxReply.Refused("rejected before", RefusalKind.PreviouslyRejected))
        assertEquals(OutboxStatus.Rejected, outbox.status(id))
        outbox.reply(id, OutboxReply.Refused("late", RefusalKind.Ambiguous))
        outbox.reply(id, OutboxReply.Refused("late", RefusalKind.BeforeAnything))
        assertEquals(OutboxStatus.Rejected, outbox.status(id))
        assertTrue(outbox.list("t").single().canDiscard)
        outbox.reply(id, OutboxReply.Accepted(7))
        assertEquals(OutboxStatus.Acked, outbox.status(id), "an acceptance ends it all the same")
    }

    /** A version that gave up after two minutes let a later message pass. That one is not sent behind the user's back now. */
    @Test
    fun `what an older version had given up waits for the user`() {
        outbox.connected()
        val id = submit()
        val fields = rows.rows.getValue(id).state.split('\u001f').drop(2).toMutableList()
        fields[7] = "mso"
        store(id, "3", fields)
        outbox = start()
        outbox.connected()
        assertEquals(OutboxStatus.NotDelivered, outbox.status(id))
        assertEquals(1, sends(id))
        outbox.retry(id)
        assertEquals(2, sends(id))
    }

    private fun store(id: String, version: String, fields: List<String>) {
        val row = rows.rows.getValue(id)
        val text = fields.joinToString("\u001f")
        val crc = java.util.zip.CRC32()
        for (part in listOf(row.command.commandId, "t", row.command.messageId.orEmpty(), row.command.payload, text)) {
            crc.update(part.toByteArray())
            crc.update(0xff)
        }
        rows.rows[id] = OutboxRow(row.command, "$version\u001f${crc.value}\u001f$text")
    }

    /** Rows as T-0104b wrote them. */
    @Test
    fun `a row of before decision 011 is read, and taken for one that was sent more than once`() {
        outbox.connected()
        val id = submit()
        val fields = rows.rows.getValue(id).state.split('\u001f')
        // Version, check, then nine fields that stayed, the length of the request, and request and message.
        store(id, "2", fields.drop(2).take(9) + listOf("0", ""))
        outbox = start()
        assertEquals(OutboxStatus.Unknown, outbox.status(id))
        outbox.reply(id, OutboxReply.Refused("no", RefusalKind.BeforeAnything))
        assertEquals(OutboxStatus.Unknown, outbox.status(id), "nobody knows whether that was the first send")
        outbox.reply(id, OutboxReply.Refused("no", RefusalKind.PreviouslyRejected))
        assertEquals(OutboxStatus.Rejected, outbox.status(id))
        assertTrue(rows.rows.getValue(id).state.startsWith("3"))
    }
}
