package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.sync.CaptainFleet
import dev.terncode.feature.inbox.sync.CaptainMachine
import dev.terncode.feature.inbox.sync.CaptainWatch
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.ShellThread
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** T3's captainRequestThreadsAtom and createRunningCaptainAtom (packages/client-runtime/src/state at b8e36dc67). */
class CaptainWatchTest {
    private var now = 0L
    private val watch = CaptainWatch { now }
    private val captain = ThreadKey("home", "captain")

    private fun at(second: Int): String = Instant.ofEpochSecond(1_790_000_000L + second).toString()

    private fun thread(id: String, more: String): ShellThread = DirectDecoder.shellPage(
        """{"snapshotSequence":1,"threads":[{"id":"$id","projectId":"p","title":"$id","providerInstanceId":"codex","createdAt":"${at(0)}","updatedAt":"${at(0)}",$more}],"counts":[]}""",
    ).single()

    private fun captainThat(run: String) = thread("captain", """"captain":{"promotedAt":"${at(0)}"},"runningSubagentCount":2,$run""")

    private fun worker(id: String, parent: String = "captain", asks: String? = null, kind: String = "user_input") = thread(
        id, """"status":"running","lineage":{"rootThreadId":"captain","parentThreadId":"$parent","relationshipToParent":"subagent"}""" +
            asks?.let { ""","pendingRuntimeRequest":{"id":"r-$id","kind":"$kind","createdAt":"$it"}""" }.orEmpty(),
    )

    private fun update(vararg threads: ShellThread, second: Int): CaptainFleet {
        now = Instant.parse(at(second)).toEpochMilli()
        return watch.update(listOf(CaptainMachine("home", true, threads.toList())))
    }

    private fun CaptainFleet.asking() = captains.getValue(captain).asking.map { it.key.threadId }

    @Test
    fun `a captain at work gets half a minute for a question, an approval is the user's at once`() {
        val busy = captainThat(""""status":"running","latestRunId":"run","activeRunId":"run"""")
        val first = worker("first", asks = at(10))
        assertEquals(emptyList<String>(), update(busy, first, second = 20).asking())
        assertEquals(Instant.parse(at(40)).toEpochMilli(), watch.wakeAt, "looked at again when its time is over")

        val second = worker("second", asks = at(20), kind = "command")
        assertEquals(listOf("second"), update(busy, first, second, second = 21).asking())
        assertEquals(listOf("second", "first"), update(busy, first, second, second = 41).asking(), "what joins goes last, though it asked first")
        assertEquals(listOf("first"), update(busy, first, worker("second"), second = 42).asking())
    }

    @Test
    fun `a captain answers for the threads below its own, and for those it took over on another machine`() {
        val there = thread("remote", """"status":"running","delegatedFrom":{"environmentId":"home","threadId":"captain","claimId":"c"},"pendingRuntimeRequest":{"id":"r","kind":"command","createdAt":"${at(1)}"}""")
        now = Instant.parse(at(2)).toEpochMilli()
        val fleet = watch.update(listOf(
            CaptainMachine("home", true, listOf(captainThat(""""status":"completed""""), worker("child"), worker("grandchild", parent = "child", asks = at(1), kind = "command"))),
            CaptainMachine("away", true, listOf(there)),
        ))
        assertEquals(setOf("grandchild", "remote"), fleet.asking().toSet())
        assertEquals(2, fleet.captains.getValue(captain).work.counts.needsYou)
        for (key in listOf(ThreadKey("home", "child"), ThreadKey("home", "grandchild"), ThreadKey("away", "remote"))) assertEquals(captain, fleet.above[key], "$key")
    }
}
