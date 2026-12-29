package dev.terncode.live

import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.Run
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Stop of the background work: `thread.stop` where the machine has it, else `run.interrupt` of the run that holds the work. */
class BackgroundStopTest {
    private fun run(id: String, status: String, ordinal: Int): Run = ProtocolJson.plain.decodeFromString(
        Run.serializer(),
        """{"id":"$id","threadId":"t","ordinal":$ordinal,"status":"$status","requestedAt":"2026-06-20T00:00:00.000Z"}""",
    )

    @Test
    fun `a machine with thread stop gets it, an older one the interrupt of the run at work, else of the latest`() {
        assertEquals(BackgroundStop("thread.stop", null), BackgroundStop.of(threadStop = true, runId = "r2"))
        val working = listOf(run("r1", "completed", 1), run("r2", "running", 2), run("r3", "queued", 3))
        assertEquals(BackgroundStop("run.interrupt", "r2"), BackgroundStop.of(threadStop = false, BackgroundStop.runOf(working)))
        // The turn is over and its commands still run: the work belongs to the latest run.
        val over = listOf(run("r1", "completed", 1), run("r2", "completed", 2))
        assertEquals(BackgroundStop("run.interrupt", "r2"), BackgroundStop.of(threadStop = false, BackgroundStop.runOf(over)))
        assertNull(BackgroundStop.of(threadStop = false, BackgroundStop.runOf(emptyList())), "nothing to name: nothing is sent")
    }
}
