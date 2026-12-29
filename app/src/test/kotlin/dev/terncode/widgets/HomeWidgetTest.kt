package dev.terncode.widgets

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.live.PlayedMachine
import dev.terncode.live.Rig
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HomeWidgetTest {
    @TempDir
    lateinit var directory: Path
    private val scope = CoroutineScope(Dispatchers.Default)

    @AfterEach
    fun end() = scope.cancel()

    private fun json(s: String): JsonElement = Json.parseToJsonElement(s)

    @Test
    fun `whatever an agent writes is read, and a button only does one of three things`() {
        val bad = listOf(
            "null", "3", "[]", "{}", """{"id":"a","title":{}}""", """{"id":"a/b","title":"T"}""", """{"id":"a","title":"\u202E\u200B "}""",
            """{"id":"a","title":"T","junk":"${"x".repeat(300_000)}"}""",
        ).map(::json)
        assertEquals(emptyList<HomeWidget>(), HomeWidget.all("env", "Desk", bad))

        val odd = """{"id":"a","title":"${"t".repeat(5_000)}","threadId":7,"updatedAt":"soon","elements":[null,7,{"type":"script","text":"x"},{"type":"text"},
            {"type":"gauge","label":[],"value":1e999},{"type":"gauge","value":"NaN"},{"type":"list","items":"no"},{"type":"list","items":[{"text":"ok","done":"yes"},{}],"toggleable":true},
            {"type":"row","items":[{"type":"row","items":[{"type":"text","text":"deep"}]},{"type":"counter","label":"c"}]},{"type":"counter","label":"n","value":9e99,"step":-4}
            ${""",{"type":"text","text":"more"}""".repeat(500)}]}"""
        val w = HomeWidget.all("env", "Desk", listOf(json(odd))).single()
        assertEquals(200, w.title.length)
        assertNull(w.threadId)
        assertNull(w.written)
        assertTrue(w.parts.size <= 12)
        assertTrue(w.parts.filterIsInstance<WidgetPart.Gauge>().all { it.value in 0f..1f })
        val counter = w.parts.filterIsInstance<WidgetPart.Counter>().single()
        assertEquals(1L, counter.step)
        assertEquals(HomeWidget.SAFE, WidgetTaps.NONE.counted(counter.at, counter.name, counter.value, Long.MAX_VALUE).value(counter))
        w.summary

        val closed = listOf(
            "http://a.example/", "intent://a.example/#Intent;scheme=https;end", "javascript:alert(1)", "file:///data", "content://dev.terncode.files/x", "tern://thread/env/t", "tel:1",
            "https://user:pw@a.example/", "https://a.example/ b", "https://", "HTTPS:x", "https://a.example/" + "a".repeat(3_000),
        )
        for (url in closed) assertNull(WidgetAct.of(JsonObject(mapOf("type" to JsonPrimitive("url"), "url" to JsonPrimitive(url)))), url)
        for (o in listOf("null", """{"type":"intent","url":"https://a.example/"}""", """{"type":"prompt","text":"\u200B"}""", """{"type":"runTask"}""")) assertNull(WidgetAct.of(json(o)), o)
        assertEquals(WidgetAct.Web("https://a.example/b?c=1"), WidgetAct.of(json("""{"type":"url","url":"https://a.example/b?c=1"}""")))
        assertEquals(WidgetAct.Prompt("run it"), WidgetAct.of(json("""{"type":"prompt","text":"run\u202E it"}""")))
    }

    /** A machine that knows of widgets. */
    private class Calls(override val environmentId: String = "env") : MachineCalls {
        override val name = "Desk"
        override val online = MutableStateFlow(true)
        override val config = MutableStateFlow(JsonObject(emptyMap()))
        val told = Channel<Told>(Channel.UNLIMITED)
        val asked = CopyOnWriteArrayList<Pair<JsonObject, CompletableDeferred<Answer>>>()

        override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer = CompletableDeferred<Answer>().also { asked += payload to it }.await()
        @Volatile
        var processed: Told? = null
            private set

        override fun follow(method: String, payload: JsonObject, again: Boolean): Flow<Told> = told.receiveAsFlow().transform { message ->
            emit(message)
            processed = message
        }.onCompletion { isLeft = true }

        /** Nobody listens any more. */
        @Volatile
        var isLeft = false
        override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer = Answer.None
        override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = Answer.None
        override suspend fun fetch(resource: JsonObject, into: File): Boolean = false

        fun widget(count: Int, at: String) = Told.Value(Json.parseToJsonElement("""{"widgets":[{"id":"w","title":"Secret plan","threadId":"t","updatedAt":"$at","elements":[{"type":"counter","label":"n","value":$count}]}]}""")).also { told.trySend(it).getOrThrow() }
    }

    @Test
    fun `nothing of a machine's widgets stays when it is taken off or signed out, and what comes late is not kept`() {
        for (isSignOut in listOf(true, false)) {
            val folder = directory.resolve("kept-$isSignOut").toFile()
            Rig(directory.resolve("rig-$isSignOut").toFile().also { it.mkdirs() }, keepsRows = true).live(PlayedMachine.row("t1")).use { rig ->
                val calls = Calls()
                val store = HomeWidgetStore(folder)
                val desk = HomeWidgetDesk(store, scope, { calls }) { }
                desk.follow(rig.backend)
                calls.told.trySend(Told.Began)
                calls.widget(1, "2026-12-01T00:00:00Z")
                rig.until("the widget") { desk.widgets.value.size == 1 }
                store.tap("env/w") { it.counted(0, "n", 1, 1) }
                assertTrue(kept(folder).contains("Secret plan"))

                if (isSignOut) rig.backend.paired(rig.machine.record.copy(routesJson = "[]", isEnabled = false))
                else assertNull(runBlocking { rig.backend.removeMachine("env", anyway = true) })
                assertFalse(kept(folder).contains("Secret plan"))
                val late = calls.widget(2, "2026-12-01T00:00:01Z")
                // Or nobody is there to read it, when the machine left the list first.
                rig.until("the late one is handled") { calls.processed === late || calls.isLeft }
                assertEquals(emptyList<HomeWidget>(), HomeWidgetStore(folder).all())
                assertTrue(HomeWidgetStore(folder).taps("env/w").isEmpty)
                assertFalse(kept(folder).contains("Secret plan"))
            }
        }
    }

    private fun kept(folder: File) = folder.listFiles().orEmpty().joinToString { it.readText() }

    /** The agent counts on while a tap is on its way: neither is it lost nor told twice. */
    @Test
    fun `a tap stays until a list from after its answer`() {
        val calls = Calls()
        val store = HomeWidgetStore(directory.toFile())
        val desk = HomeWidgetDesk(store, scope, { calls }) { }
        scope.launch { desk.follow(flowOf(setOf("env"))) }
        calls.told.trySend(Told.Began)
        calls.widget(1, "2026-12-01T00:00:00Z")
        wait { store.of("env").size == 1 && desk.states.value["env"] == WidgetsState.Here }
        // Both at once: the desk may still be busy with the list, and would take the first alone.
        store.tap("env/w") { it.counted(0, "n", 1, 1).counted(0, "n", 1, 1) }
        desk.tapped()
        wait { calls.asked.size == 1 }
        assertTrue(""""value":3""" in calls.asked[0].first.toString())
        // Still the old one.
        calls.widget(0, "2026-12-01T00:00:01Z")
        wait { (store.of("env")[0].parts[0] as WidgetPart.Counter).value == 0L }
        assertFalse(store.taps("env/w").isEmpty)
        calls.asked[0].second.complete(Answer.Given(json("""{"applied":true,"updatedAt":"2026-12-01T00:00:05Z"}""")))
        calls.widget(9, "2026-12-01T00:00:06Z")
        wait { store.taps("env/w").isEmpty }
        assertEquals(1, calls.asked.size)
    }

    @Test
    fun `a button's words go into the turn or after it, as the user set it`() {
        fun sent(steers: Boolean) = with(HomeWidgetAct) { buildJsonObject { followUp(steers) } }
        assertEquals(json("""{"deliveryIntent":"auto","dispatchMode":{"type":"start_immediately"}}"""), sent(true))
        assertEquals(json("""{"dispatchMode":{"type":"queue_after_active"}}"""), sent(false))
    }

    private fun wait(test: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!test()) {
            check(System.nanoTime() < end) { "too long" }
            Thread.sleep(5)
        }
    }
}
