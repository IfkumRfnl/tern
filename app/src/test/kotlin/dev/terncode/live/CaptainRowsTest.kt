package dev.terncode.live

import dev.terncode.feature.cards.CaptainGroup
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.sync.CaptainMachine
import dev.terncode.feature.inbox.sync.CaptainWatch
import dev.terncode.protocol.decode.direct.DirectDecoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** T3's orderCaptainRows and sharedCaptainModel (packages/client-runtime/src/state/captain.ts at b8e36dc67). */
class CaptainRowsTest {
    private val at = "2026-06-01T00:00:00.000Z"

    private fun thread(id: String, more: String) = DirectDecoder.shellPage(
        """{"snapshotSequence":1,"threads":[{"id":"$id","projectId":"p","title":"$id","providerInstanceId":"codex","modelSelection":{"instanceId":"codex","model":"m"},"createdAt":"$at","updatedAt":"$at",$more}],"counts":[]}""",
    ).single()

    private fun worker(id: String, parent: String, status: String, more: String = "") =
        thread(id, """"status":"$status","lineage":{"rootThreadId":"captain","parentThreadId":"$parent","relationshipToParent":"subagent"}$more""")

    @Test
    fun `the user's threads come first, each above its own, and a model they share is named once`() {
        val key = ThreadKey("home", "captain")
        val all = listOf(
            thread("captain", """"status":"completed","captain":{"promotedAt":"$at"}"""),
            worker("done", "captain", "completed"), worker("failed", "captain", "failed"), worker("busy", "captain", "running"), worker("calm", "captain", "completed"),
            worker("asks", "calm", "running", ""","pendingRuntimeRequest":{"id":"r","kind":"command","createdAt":"$at"}"""),
        )
        val state = CaptainWatch { Long.MAX_VALUE }.update(listOf(CaptainMachine("home", true, all))).captains.getValue(key)
        val rows = LiveCaptain.rowsOf(key, state, emptyList(), all, emptyList(), { null }) { _, m -> m.model.uppercase() }
        assertEquals(listOf("calm" to 0, "asks" to 1, "busy" to 0, "failed" to 0, "done" to 0), rows.threads.map { it.id to it.depth })
        assertEquals(CaptainGroup.NeedsYou, rows.threads[1].group)
        assertEquals("1 thread needs you · M", rows.about)
        assertEquals(setOf(""), rows.threads.mapTo(HashSet()) { it.model })
        assertEquals(listOf(true, false), rows.threads.take(2).map { it.canLeave }, "the captain's own can be taken back, not theirs")
        assertEquals(false, rows.threads[0].canDelete, "one below it is at work")
    }
}
