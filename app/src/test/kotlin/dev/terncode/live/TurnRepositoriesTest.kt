package dev.terncode.live

import dev.terncode.protocol.decode.direct.DirectDecoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** T3 `deriveTurnRepositoryChanges` (threadRepositories.ts at bd8b92385): what a turn changed beside its thread's folder. */
class TurnRepositoriesTest {
    private fun point(id: String, scope: String, status: String, run: String?, within: Int, files: String = "") =
        """{"id":"$id","scopeId":"$scope","status":"$status","runId":${run?.let { "\"$it\"" }},"ordinalWithinScope":$within,"ref":"r","files":[$files],"capturedAt":"2026-06-20T00:00:00.000Z"}"""

    private val file = """{"path":"src/a.kt","kind":"modified","additions":1,"deletions":0}"""

    private val records = DirectDecoder.threadSnapshot(
        """{"snapshotSequence":1,"projection":{"thread":{"id":"t"},"checkpointScopes":[{"id":"s","kind":"thread","cwd":"/w"},""" +
            """{"id":"api","kind":"repository","cwd":"/w/api","repositoryPath":"/w/api","parentScopeId":"s"},{"id":"web","kind":"repository","cwd":"/web","label":"Site","repositoryPath":"/web","parentScopeId":"s"}],""" +
            """"checkpoints":[${listOf(point("a0", "api", "ready", null, 0), point("a1", "api", "ready", "one", 1, file), point("w0", "web", "missing", null, 0), point("w1", "web", "ready", "one", 1), point("a2", "api", "ready", "two", 2)).joinToString(",")}]}}""",
    ).projection

    @Test
    fun `a turn's repositories, one of them with nothing to compare with`() {
        val all = TurnRepositories.of(records.checkpoints, records.checkpointScopes)
        assertEquals(setOf("one"), all.keys, "a turn that changed none has none")
        assertEquals(listOf(Triple("Site", listOf<String>(), true), Triple("api", listOf("api/src/a.kt"), false)), all.getValue("one").map { Triple(it.name, it.files, it.isUnlisted) })
        assertEquals("../web", all.getValue("one")[0].folder)
        assertEquals(listOf("api" to "/w/api", "Site" to "/web"), TurnRepositories.changed(records.checkpoints, records.checkpointScopes), "the last changed first")
    }
}
