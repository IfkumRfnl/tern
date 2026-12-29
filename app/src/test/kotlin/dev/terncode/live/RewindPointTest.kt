package dev.terncode.live

import dev.terncode.protocol.decode.direct.DirectDecoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** T3 `findRevertCheckpoint` (threadCheckpoints.ts at 4fd81eb94, #49762): the point a rewind or an edit goes back to. */
class RewindPointTest {
    private fun point(id: String, scope: String, status: String, app: Int?, within: Int, more: String = "") =
        """{"id":"$id","scopeId":"$scope","status":"$status","appRunOrdinal":${app ?: "null"},"ordinalWithinScope":$within,"ref":"r","capturedAt":"2026-06-20T00:00:00.000Z"$more}"""

    private val points = listOf(
        point("base", "s", "ready", null, 0),
        point("repo-base", "repo", "ready", null, 0),
        point("one", "s", "ready", 1, 1),
        point("one-again", "s", "stale", 1, 2),
        point("handed", "s", "missing", null, 2, ""","conversationOnly":true"""),
        point("odd", "s", "ready", null, 3),
    )

    private val records = DirectDecoder.threadSnapshot(
        """{"snapshotSequence":1,"projection":{"thread":{"id":"t"},"checkpointScopes":[{"id":"s","kind":"thread","cwd":"/w"},{"id":"repo","kind":"repository","cwd":"/w/r","repositoryPath":"/w/r"}],"checkpoints":[${points.joinToString(",")}]}}""",
    ).projection

    private fun find(turn: Long) = RewindPoint.find(records.checkpoints, records.checkpointScopes, turn)

    @Test
    fun `the first prompt goes back to the thread's baseline, never a repository's or a stale point`() {
        assertEquals("base", find(0)?.id)
        assertEquals("one", find(1)?.id, "a stale point is passed over")
        assertEquals("handed", find(2)?.id, "a conversation-only point stands in for a run handed to another provider")
        assertNull(find(3), "a point without a run counts only at 0 or when it keeps the conversation")
    }

    @Test
    fun `a conversation-only point rewinds the thread, never its files`() {
        val handed = checkNotNull(find(2))
        assertNull(RewindPoint.refusal(handed, files = false))
        assertNotNull(RewindPoint.refusal(handed, files = true))
        assertNull(RewindPoint.refusal(find(1), files = true))
        assertNotNull(RewindPoint.refusal(null, files = false))
    }
}
