package dev.terncode.feature.settings.tools

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.get
import dev.terncode.calls.list
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class McpToolsTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private class Machine(settings: String, val answer: (String) -> Answer = { Answer.Given(JsonObject(emptyMap())) }) {
        val asked = ArrayList<Pair<String, String>>()
        val said = MutableStateFlow(Json.parseToJsonElement("""{"settings":$settings}""").jsonObject)
        val calls: MachineCalls = object : MachineCalls {
            override val environmentId = "m"
            override val name = "Mole"
            override val online = MutableStateFlow(true)
            override val config = said
            override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer {
                asked += method to payload.toString()
                return answer(method)
            }
            override fun follow(method: String, payload: JsonObject, again: Boolean) = kotlinx.coroutines.flow.emptyFlow<Told>()
            override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer = Answer.None
            override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = Answer.None
            override suspend fun fetch(resource: JsonObject, into: File) = false
        }
    }

    private val http = """{"enabled":false,"transport":{"type":"http","url":"https://a.test/mcp","headers":[{"name":"X-Key","value":"","sensitive":true,"valueRedacted":true}],"oauth":{"clientId":"c","clientSecret":{"value":"","sensitive":true,"valueRedacted":true}}}}"""

    @Test
    fun `a saved secret goes back as kept, and a renamed one says where it was`() {
        val draft = draftOf("a", json(http)["transport"])
        assertEquals(json(http), configOf(draft, enabled = false))
        val renamed = configOf(draft.copy(variables = draft.variables.map { it.copy(name = "X-New") }))
        assertEquals("""{"name":"X-New","value":"","sensitive":true,"valueRedacted":true,"storedAs":{"server":"a","variable":"X-Key"}}""", renamed["transport"].list("headers").single().toString())
    }

    @Test
    fun `arguments that a line cannot hold stay as they were until they are changed`() {
        val saved = json("""{"type":"stdio","command":"npx","args":["","a b","c\nd"],"env":[]}""")
        val draft = draftOf("a", saved)
        assertEquals(saved["args"], configOf(draft).at("transport", "args"))
        assertEquals("""["x","a b"]""", configOf(draft.copy(args = "x\n\na b")).at("transport", "args").toString())
    }

    @Test
    fun `what cannot be saved is said first`() {
        val ok = McpDraft("a", http = true, url = "https://\${HOST}:\${PORT}/mcp")
        assertNull(problemOf(ok, emptySet()))
        assertNull(problemOf(ok.copy(url = "\${BASE}/mcp"), emptySet()))
        assertEquals(McpPart.Server, problemOf(ok, setOf("a"))?.part)
        for (bad in listOf("ftp://a.test", "https://", "a.test/mcp")) assertEquals(McpPart.Server, problemOf(ok.copy(url = bad), emptySet())?.part, bad)
        assertEquals(McpPart.Server, problemOf(ok.copy(name = "t3-code"), emptySet())?.part)
        val twice = listOf(McpVariable(0, "Auth", "1", true), McpVariable(1, "auth", "2", true))
        assertEquals(1, problemOf(ok.copy(variables = twice), emptySet())?.variable)
        assertNull(problemOf(ok.copy(http = false, command = "npx", variables = twice), emptySet()))
    }

    @Test
    fun `a new address signs out first, and nothing is saved when that fails or the server is gone`() = runBlocking {
        val draft = draftOf("a", json(http)["transport"]).copy(url = "https://b.test/mcp")
        val mode = McpMode.Edit("a", json(http))
        val fine = Machine("""{"mcpServers":{"a":$http}}""")
        assertTrue(saveServer(fine.calls, mode, draft) is McpSaved.Done)
        assertEquals(listOf("mcpGateway.signOut", "server.updateSettings"), fine.asked.map { it.first })
        val refused = Machine("""{"mcpServers":{"a":$http}}""") { Answer.Refused("no") }
        assertTrue(saveServer(refused.calls, mode, draft) is McpSaved.Failed)
        assertEquals(listOf("mcpGateway.signOut"), refused.asked.map { it.first })
        val gone = Machine("""{"mcpServers":{}}""")
        assertEquals(McpSaved.Gone, saveServer(gone.calls, mode, draft))
        assertTrue(gone.asked.isEmpty())
    }

    @Test
    fun `a server is removed only after its sign-out, and says from where`() = runBlocking {
        val source = McpSource.T3(json(http)["transport"]!!, "p")
        val refused = Machine("{}") { Answer.Refused("no") }
        assertEquals("no", removeServer(refused.calls, "a", source))
        assertEquals(1, refused.asked.size)
        val fine = Machine("{}")
        assertNull(removeServer(fine.calls, "a", source))
        assertEquals("""{"server":"a","removingFrom":"p"}""", fine.asked[0].second)
        assertEquals("""{"patch":{"removeProjectMcpServer":{"projectId":"p","name":"a"}}}""", fine.asked[1].second)
        assertNull(removeServer(fine.calls, "a", McpSource.T3(json("""{"type":"stdio","command":"x"}"""))))
        assertEquals("""{"patch":{"mcpServers":{"a":null}}}""", fine.asked[2].second)
    }

    @Test
    fun `an agent's own server is told from one of T3's`() {
        val settings = json("""{"disabledAgentMcpServers":["a","b"],"mcpServers":{"b":{"enabled":true,"transport":{"type":"http","url":"https://b.test","headers":[]}}},"projectSettingsOverrides":{"p":{"mcpServers":{"a":{"enabled":false}}}}}""")
        assertTrue(isAgentServerOff(settings, "a"))
        assertFalse(isAgentServerOff(settings, "b"))
        val found = AgentServer(json("""{"name":"B","transport":{"type":"http","url":"https://b.test","headers":[]},"sources":[]}"""))
        assertTrue(isInT3(found, mapOf("b-2" to settings["mcpServers"]["b"]!!)))
        assertFalse(isInT3(found, mapOf("c" to settings["mcpServers"]["b"]!!)))
        assertEquals("b-2", suggestName("B", setOf("b")))
    }
}
