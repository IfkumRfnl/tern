package dev.terncode.feature.render

import dev.terncode.calls.get
import dev.terncode.calls.text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class McpHostTest {
    private val sent = ArrayList<JsonObject>()
    private val done = ArrayList<String>()
    private var dark = false

    private val services = object : McpServices {
        override suspend fun callTool(name: String, arguments: JsonObject): JsonElement {
            if (name == "no") throw McpRefusal("Declined by the user.")
            done += "call $name $arguments"
            return Json.parseToJsonElement("""{"content":[{"type":"text","text":"ok"},{"type":"image"}],"_meta":null,"isError":false}""")
        }

        override suspend fun readResource(uri: String): JsonElement = Json.parseToJsonElement("""{"contents":[]}""")
        override suspend fun openLink(url: String) { done += "open $url" }
        override suspend fun sendMessage(text: String) { done += "send $text" }
        override suspend fun updateContext(content: JsonArray?, structured: JsonObject?) { done += "context" }
        override suspend fun display(mode: String, touched: Boolean) = if (touched) mode else "inline"
        override suspend fun download(files: List<McpFile>) { done += "save ${files.map { it.name }}" }
        override fun closed() { done += "closed" }
        override fun sized(height: Double) { done += "sized $height" }
    }
    private val host = McpHost(McpApp("i", "a", "weather", "get", "ui://w", null, null), "1", services, CoroutineScope(Dispatchers.Unconfined + Job()), {
        Json.parseToJsonElement("""{"theme":"${if (dark) "dark" else "light"}","displayMode":"inline","availableDisplayModes":["inline","fullscreen"]}""") as JsonObject
    }) { sent += it }

    private fun say(message: String, touched: Boolean = false): JsonObject? {
        val before = sent.size
        host.receive(message, touched)
        return sent.getOrNull(before)
    }

    private fun begin() {
        say("""{"jsonrpc":"2.0","id":1,"method":"ui/initialize","params":{"appCapabilities":{}}}""")
        say("""{"jsonrpc":"2.0","method":"ui/notifications/initialized"}""")
    }

    @Test
    fun `it begins, is given the call, and later the result`() {
        host.tool(Json.parseToJsonElement("""{"city":"x"}"""), null)
        val first = say("""{"jsonrpc":"2.0","id":1,"method":"ui/initialize","params":{}}""")
        assertEquals("light", first["result"]["hostContext"].text("theme"))
        // Nothing before the app has said that it is ready.
        assertEquals(1, sent.size)
        say("""{"jsonrpc":"2.0","method":"ui/notifications/initialized"}""")
        assertEquals("ui/notifications/tool-input", sent[1].text("method"))
        host.tool(null, Json.parseToJsonElement("""{"content":[{"type":"text","text":"sun"}]}"""))
        assertEquals("ui/notifications/tool-result", sent[2].text("method"))
        host.tool(null, Json.parseToJsonElement("""{"content":[]}"""))
        assertEquals(3, sent.size)
        dark = true
        host.changed()
        assertEquals("""{"theme":"dark"}""", sent[3]["params"].toString())
    }

    @Test
    fun `what it asks for`() {
        begin()
        val r = say("""{"jsonrpc":"2.0","id":"a","method":"tools/call","params":{"name":"t","arguments":{"x":1}}}""")
        // What the app's own kit would refuse is taken out.
        assertEquals("""{"content":[{"type":"text","text":"ok"}]}""", r["result"].toString())
        assertEquals("Declined by the user.", say("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"no"}}""")["error"].text("message"))
        assertEquals("-32602", say("""{"jsonrpc":"2.0","id":3,"method":"ui/open-link","params":{"url":"intent://x"}}""")["error"]["code"].toString())
        say("""{"jsonrpc":"2.0","id":4,"method":"ui/message","params":{"role":"user","content":[{"type":"text","text":" hi "}]}}""")
        assertEquals("-32602", say("""{"jsonrpc":"2.0","id":5,"method":"ui/message","params":{"role":"assistant","content":[{"type":"text","text":"hi"}]}}""")["error"]["code"].toString())
        // Only a touch makes it large.
        assertEquals("inline", say("""{"jsonrpc":"2.0","id":6,"method":"ui/request-display-mode","params":{"mode":"fullscreen"}}""")["result"].text("mode"))
        assertEquals("fullscreen", say("""{"jsonrpc":"2.0","id":7,"method":"ui/request-display-mode","params":{"mode":"fullscreen"}}""", touched = true)["result"].text("mode"))
        assertEquals("inline", say("""{"jsonrpc":"2.0","id":8,"method":"ui/request-display-mode","params":{"mode":"pip"}}""", touched = true)["result"].text("mode"))
        say("""{"jsonrpc":"2.0","id":9,"method":"ui/download-file","params":{"contents":[{"type":"resource","resource":{"uri":"ui://a/b:c.txt","text":"x"}}]}}""")
        assertEquals("-32601", say("""{"jsonrpc":"2.0","id":10,"method":"nope"}""")["error"]["code"].toString())
        assertEquals(listOf("""call t {"x":1}""", "send hi", "save [b-c.txt]"), done)
    }

    @Test
    fun `garbage and the end`() = runBlocking {
        begin()
        val n = sent.size
        for (m in listOf("", "[]", "1", """{"jsonrpc":"1.0","id":1,"method":"ping"}""", """{"jsonrpc":"2.0"}""", """{"jsonrpc":"2.0","method":7}""")) assertNull(say(m), m)
        assertEquals("-32600", say("""{"jsonrpc":"2.0","id":1,"method":"ping","x":"${"y".repeat(300_000)}"}""")["error"]["code"].toString())
        assertEquals(n + 1, sent.size)
        host.end()
        assertNull(say("""{"jsonrpc":"2.0","id":1,"method":"ping"}"""))
        host.tearDown()
        assertEquals(n + 1, sent.size)
    }

    @Test
    fun `the page around it`() {
        val page = McpWeb.relay("https://a/x?b=\"</script>", "camera\"<", "s")
        assertFalse("camera\"<" in page)
        assertTrue("sandbox=\"allow-scripts allow-forms\"" in page)
    }
}
