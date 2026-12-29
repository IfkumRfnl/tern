package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.Grants
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionGrantsTest {
    private fun session(text: String) = Grants.of(Json.parseToJsonElement(text))

    @Test
    fun `a limited pairing may only what its permissions name, and an old server's scopes reach their legacy children`() {
        val limited = session("""{"authenticated":true,"auth":{},"scopes":["orchestration:read","orchestration:operate"],"permissions":["orchestration:read","orchestration:operate"]}""")
        assertFalse(limited.may("pullRequests.runAction"), "source-control:write is not granted")
        assertFalse(limited.may("guestShare.create"), "access:write is not granted")
        assertTrue(limited.may("threads.moveWorkspace"))
        assertTrue(limited.may("thread.turn.start"), "an unguarded method is always shown")
        // A worktree thread from a pull request also needs to operate threads: both scopes, not one.
        assertEquals(listOf("source-control:write", "orchestration:operate"), Grants.required("git.preparePullRequestThread", Json.parseToJsonElement("""{"mode":"worktree","threadId":"t"}""")))

        val legacy = session("""{"authenticated":true,"auth":{},"scopes":["orchestration:read","orchestration:operate"]}""")
        assertTrue(legacy.may("pullRequests.runAction"), "an old server's orchestration:operate covers source-control:write")
        val newer = session("""{"authenticated":true,"auth":{"serverUpdateScope":"environment:maintain"},"scopes":["orchestration:read","orchestration:operate"]}""")
        assertFalse(newer.may("pullRequests.runAction"), "a server that knows the new scopes is not expanded")
        assertFalse(session("""{"authenticated":false,"auth":{},"permissions":["source-control:write"]}""").may("pullRequests.runAction"))
        assertFalse(Grants.UNKNOWN.may("pullRequests.runAction"))
    }

    @Test
    fun `only a pairing from before the permissions were split up is told to be paired again`() {
        fun isLegacy(vararg permissions: String) = session("""{"authenticated":true,"scopes":["orchestration:read"],"permissions":[${permissions.joinToString { "\"$it\"" }}]}""").isLegacy
        assertTrue(isLegacy("orchestration:read", "orchestration:operate", "terminal:operate"))
        assertFalse(isLegacy("orchestration:read", "orchestration:operate", "filesystem:read"), "it was paired with the new ones")
        assertFalse(isLegacy("access:read"), "it has nothing that was split up")
        assertFalse(session("""{"authenticated":true,"scopes":["orchestration:read"]}""").isLegacy, "an old machine does not tell them apart")
    }

    @Test
    fun `a command the session may not do is refused before it is sent, and the rest go`() = runBlocking {
        val m = Box("""{"authenticated":true,"auth":{"serverUpdateScope":"environment:maintain"},"scopes":["orchestration:read"],"permissions":["orchestration:read","orchestration:operate"]}""")
        val grants = SessionGrants(m, CoroutineScope(Dispatchers.Default))
        grants.online(true)
        withTimeout(5_000) { grants.grants.first { it.known } }
        val refused = grants.refusal("issues.create", JsonObject(emptyMap()))
        assertTrue(refused is Answer.Refused && "source-control:write" in refused.words, "refused in T3's words: $refused")
        assertNull(grants.refusal("threadHandoff.start", null))
        assertNull(grants.refusal("thread.turn.start", null))
        assertEquals(listOf("api/auth/session"), m.http)
    }

    @Test
    fun `the missing folder is read from the failure, also in the older wording`() {
        val prefix = "This thread's workspace folder no longer exists or is not a directory: "
        assertEquals("/srv/harbour", MissingWorkspace.pathOf("$prefix/srv/harbour"))
        assertEquals("C:\\work\\reef", MissingWorkspace.pathOf("${prefix}C:\\work\\reef. Restore the folder at this path before retrying."))
        assertNull(MissingWorkspace.pathOf("Provider crashed: /srv/harbour"))
        assertNull(MissingWorkspace.pathOf(null))
    }

    private class Box(private val session: String) : MachineCalls {
        val http = mutableListOf<String>()
        override val environmentId = "e"
        override val name = "Box"
        override val online = MutableStateFlow(true)
        override val config = MutableStateFlow(JsonObject(emptyMap()))
        override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer = Answer.None
        override fun follow(method: String, payload: JsonObject, again: Boolean) = emptyFlow<Told>()
        override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer {
            http += path
            return Answer.Given(Json.parseToJsonElement(session))
        }
        override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = Answer.None
        override suspend fun fetch(resource: JsonObject, into: File): Boolean = false
    }
}
