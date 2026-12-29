package dev.terncode.live

import dev.terncode.feature.cards.ThreadCard
import dev.terncode.feature.inbox.model.ThreadKey
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant

/** A usage limit ends a run: what the card says and offers until the machine goes on by itself. */
class LimitRecoveryTest {
    @TempDir
    lateinit var directory: Path
    private val rigs = ArrayList<Rig>()

    @AfterEach
    fun close() = rigs.forEach { runCatching { it.close() } }

    private fun iso(fromNow: Long) = Instant.ofEpochMilli(System.currentTimeMillis() + fromNow).toString()
    private val stopped = iso(-60_000)

    private fun limited(reset: String?, recovery: String? = null, snoozed: String? = null) = PlayedMachine.row(
        "t",
        listOfNotNull(
            """"lastError":"You've hit your limit","lastErrorClass":"usage_limit","latestRunCompletedAt":"$stopped"""",
            reset?.let { """"usageLimitResetAt":"$it"""" }, recovery?.let { """"limitRecovery":$it""" }, snoozed?.let { """"snoozedUntil":"$it"""" },
        ).joinToString(","),
    ).replace(""""status":"completed"""", """"status":"failed"""")

    private fun armed(reset: String, auto: Boolean = true, snooze: Boolean = false, run: String = "r1") = """{"runId":"$run","resetAt":"$reset","autoResume":$auto,"snooze":$snooze}"""

    private fun open(row: String): Pair<Rig, LiveCards> {
        val rig = Rig(directory.toFile()).also { rigs += it }.live(row)
        return rig to rig.onMain { LiveCards(rig.backend, ThreadKey("env", "t")) }
    }

    private fun Rig.update(sequence: Int, row: String) = played.shell("""{"kind":"thread.updated","sequence":$sequence,"location":"active","thread":$row}""")
    private fun LiveCards.limit() = cards.value.filterIsInstance<ThreadCard.Limit>().singleOrNull()

    @Test
    fun `an armed limit counts down by the clock alone, and the card goes when the machine goes on`() {
        val reset = iso(4_000)
        val (rig, cards) = open(limited(reset))
        rig.until("the limit") { cards.limit() != null }
        val card = cards.limit()!!
        assertTrue(card.canSchedule && !card.resumes && !card.passed && card.resets.startsWith("Resets "), "$card")

        rig.update(2, limited(reset, armed(reset)))
        rig.until("armed") { cards.limit()?.resumes == true }
        assertTrue(cards.limit()!!.resets.startsWith("Goes on by itself "), "${cards.limit()}")
        // Nothing comes from the machine: the clock alone changes the card.
        rig.until("the reset is behind") { cards.limit()?.passed == true }
        assertEquals("Goes on by itself in a moment.", cards.limit()!!.resets)

        rig.update(3, PlayedMachine.row("t").replace(""""status":"completed","latestRunId":"r1"""", """"status":"running","latestRunId":"r2""""))
        rig.until("it goes on") { cards.limit() == null }
        cards.close()
    }

    @Test
    fun `the machine's own retry stands in for a reset that the provider did not give`() {
        val retry = iso(600_000)
        val (rig, cards) = open(limited(null))
        rig.until("the limit") { cards.limit() != null }
        assertFalse(cards.limit()!!.canSchedule)
        assertTrue(cards.limit()!!.resets.startsWith("No reset time"))
        rig.update(2, limited(null, armed(retry)))
        rig.until("armed") { cards.limit()?.resumes == true }
        // Called off, the retry is no reset; and one of another run never was.
        rig.update(3, limited(null, armed(retry, auto = false)))
        rig.until("called off") { cards.limit()?.canSchedule == false }
        rig.update(4, limited(null, armed(retry, run = "r0")))
        rig.settle()
        assertFalse(cards.limit()!!.canSchedule)
        // A snooze until then keeps it.
        rig.update(5, limited(null, armed(retry, auto = false, snooze = true), snoozed = retry))
        rig.until("snoozed") { cards.limit()?.snoozed == true }
        assertTrue(cards.limit()!!.canSchedule)
        cards.close()
    }
}
