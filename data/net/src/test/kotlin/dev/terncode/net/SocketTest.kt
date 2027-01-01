package dev.terncode.net

import dev.terncode.sync.ConfigurationValue
import dev.terncode.sync.ShellSubscription
import dev.terncode.sync.StreamFailure
import dev.terncode.sync.ThreadSubscription
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.RefusalKind
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.thread.ThreadInput
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The socket against a server on loopback that sends the frames S1 recorded. */
class SocketTest {
    private val rig = LinkRig()

    @AfterEach
    fun close() = rig.close()

    private fun event(n: Int) = """{"kind":"event","sequence":$n,"event":{"id":"e$n","threadId":"t","occurredAt":"x","type":"nothing.known","payload":{"text":"é🙂 $n"}}}"""

    private fun chunk(id: String, vararg values: String) = """{"_tag":"Chunk","requestId":"$id","values":[${values.joinToString(",")}]}"""

    private fun subscribe(sink: Collected<ThreadInput> = Collected()) = sink.also { rig.on { rig.link.subscribeThread(ThreadSubscription("t", null, true), it) } }

    private fun idOf(method: String): String {
        rig.until("a request $method") { rig.peer().request(method) != null }
        return rig.peer().idOf(method)!!
    }

    // Requests

    @Test
    fun `the upgrade has the official client's query, and the requests its flags`() {
        rig.open()
        val query = rig.machine.asked.single { it.path == "/ws" }.query
        assertEquals("ticket-1", query["wsTicket"])
        assertEquals("2", query["orchestrationProtocol"])
        assertEquals("settingsSecretReferences,httpUsageLimitSources", query["clientCapabilities"])
        assertEquals("1", query["frameParts"])
        rig.on {
            rig.link.subscribeThread(ThreadSubscription("t", 7, true), Collected())
            rig.link.subscribeThread(ThreadSubscription("u", null, false), Collected())
            rig.link.subscribeShell(ShellSubscription(9, true, "ids", true, true), Collected())
            rig.link.subscribeShell(ShellSubscription(null, false, null, false, false), Collected())
        }
        rig.until("four requests") { rig.peer().count("Request") == 4 }
        val payloads = rig.peer().frames.map { it.getValue("payload") }
        val expected = listOf(
            """{"threadId":"t","afterSequence":7,"requestCompletionMarker":true,"acceptBoundedSnapshot":true,"acceptDeferredWork":true,"acceptCompactTurnItems":true,"acceptCompactIds":true,"acceptDedupedBodies":true}""",
            """{"threadId":"u","requestCompletionMarker":true,"acceptDedupedBodies":true}""",
            """{"afterSequence":9,"httpSnapshotFallback":true,"knownProjectIdentities":"ids","omitIdleSubagents":true,"omitOlderSettled":true,"requestCompletionMarker":true}""",
            """{"requestCompletionMarker":true}""",
        )
        assertEquals(expected.map(Json::parseToJsonElement), payloads)
        assertEquals(listOf("0", "1", "2", "3"), rig.peer().frames.map { it.getValue("id").jsonPrimitive.content })
        assertTrue(rig.peer().frames.all { (it.getValue("id") as JsonPrimitive).isString && it["headers"] == JsonArray(emptyList()) })
    }

    @Test
    fun `the configuration is asked for as the official mobile client does, and read`() {
        val socket = rig.open()
        val sink = Collected<ConfigurationValue>()
        rig.on { socket.configuration(sink) }
        val id = idOf("subscribeServerConfig")
        val flags = rig.peer().request("subscribeServerConfig")!!.getValue("payload").toString()
        assertEquals(
            Json.parseToJsonElement("""{"usageLimitSources":true,"hostPressure":true,"usageLimitsCommand":true,"providerCatalogsOnDemand":true,"providerCatalogDigests":true,"providerStatusDeltas":true,"discoveryDeltas":true,"workspaceSnapshotsOnDemand":true,"omitKeybindings":true}"""),
            Json.parseToJsonElement(flags),
        )
        rig.peer().send(chunk(id, """{"version":1,"type":"providerStatuses","payload":{"config":1}}""",
            """{"version":1,"type":"snapshot","config":{"issues":[{"environmentId":"no"}],"environment":{"environmentId":"env-1","serverVersion":"9.1","databaseMigration":47,"capabilities":{}},"threadSnapshotPagination":true,"shellThreadFamilies":true,"shellOlderSettled":false}}"""))
        rig.until("two values") { sink.values.size == 2 }
        assertNull(sink.values[0].config)
        val config = checkNotNull(sink.values[1].config)
        assertEquals("env-1", config.environmentId)
        assertTrue(config.traits.pagedThreadSnapshots)
        assertEquals(dev.terncode.sync.shell.ShellIdentity("9.1", "47", omitIdleSubagents = true, omitOlderSettled = false), config.traits.shell)
        rig.peer().send(chunk(id, """{"version":1,"type":"snapshot","config":{"environment":{}}}"""))
        rig.until("a configuration that cannot be read") { sink.failures == listOf(StreamFailure.Unreadable) }
    }

    // Values

    @Test
    fun `values arrive in the order of the wire, whatever is read first`() {
        rig.open()
        val sink = subscribe()
        val id = idOf(Flags.THREAD)
        for (n in 0 until 60) rig.peer().send(chunk(id, *(1..3).map { event(n * 3 + it) }.toTypedArray()))
        rig.until("all values") { sink.values.size == 180 }
        rig.until("all acknowledged") { rig.peer().count("Ack") == 60 }
    }

    @Test
    fun `several messages in one frame are taken one by one`() {
        rig.open()
        val sink = subscribe()
        val id = idOf(Flags.THREAD)
        rig.peer().send("""[${chunk(id, event(1))},{"_tag":"Pong"},${chunk(id, event(2), event(3))}]""")
        rig.until("all values") { sink.values.size == 3 }
        rig.until("both acknowledged") { rig.peer().count("Ack") == 2 }
        assertEquals(listOf("opened"), rig.events.toList())
    }

    @Test
    fun `a chunk is acknowledged when it was applied, not when it came`() {
        rig.open()
        val sink = subscribe()
        val id = idOf(Flags.THREAD)
        val busy = CountDownLatch(1)
        rig.sync.execute { busy.await() }
        repeat(8) { rig.peer().send(chunk(id, event(it + 1))) }
        Thread.sleep(150)
        assertEquals(0, rig.peer().count("Ack"), "the sync thread is busy: the server's window of eight is full")
        busy.countDown()
        rig.until("applied") { sink.values.size == 8 }
        rig.until("acknowledged") { rig.peer().count("Ack") == 8 }
        assertTrue(rig.peer().frames.filter { it["_tag"]?.jsonPrimitive?.content == "Ack" }.all { it["requestId"]?.jsonPrimitive?.content == id })
    }

    @Test
    fun `parts of a frame are joined, split anywhere`() {
        rig.open()
        val sink = subscribe()
        val id = idOf(Flags.THREAD)
        val random = Random(5)
        repeat(30) { round ->
            val whole = chunk(id, event(round * 2 + 1), event(round * 2 + 2))
            val cuts = (List(random.nextInt(0, 4)) { random.nextInt(0, whole.length) } + 0 + whole.length).sorted().filter { it == 0 || it == whole.length || !whole[it - 1].isHighSurrogate() }
            val parts = cuts.zipWithNext { a, b -> whole.substring(a, b) }
            for ((n, part) in parts.withIndex()) rig.peer().send(if (n < parts.size - 1) "\u001e$part" else part)
        }
        rig.until("all values") { sink.values.size == 60 }
    }

    @Test
    fun `a value that cannot be read ends its stream and nothing else`() {
        rig.open()
        val bad = subscribe()
        val id = idOf(Flags.THREAD)
        val shell = Collected<ShellInput>()
        rig.on { rig.link.subscribeShell(ShellSubscription(null, false, null, false, false), shell) }
        val other = idOf(Flags.SHELL)
        rig.peer().send(chunk(id, event(1)))
        rig.peer().send(chunk(id, event(2), """{"kind":"event","sequence":"no"}"""))
        rig.peer().send(chunk(id, event(3)))
        rig.until("the failure") { bad.failures.isNotEmpty() }
        assertEquals(listOf("values 1", "failed"), bad.log)
        assertEquals(listOf(StreamFailure.Unreadable), bad.failures)
        rig.peer().send(chunk(other, """{"kind":"synchronized"}"""))
        rig.until("the other stream goes on") { shell.values.size == 1 }
        assertFalse("closed" in rig.events)
    }

    @Test
    fun `the end of a stream comes after its last value`() {
        rig.open()
        val ends = listOf(
            """{"_tag":"Failure","cause":[{"_tag":"Die","defect":"x"}]}""" to StreamFailure.Defect,
            """{"_tag":"Failure","cause":[{"_tag":"Fail","error":{"_tag":"EnvironmentAuthorizationError","message":"no","requiredScope":"x"}}]}""" to "authorization no",
            """{"_tag":"Failure","cause":[{"_tag":"Fail","error":{"_tag":"OrchestrationV2GetThreadProjectionError","message":"gone"}}]}""" to "refused gone",
            """{"_tag":"Failure","cause":[{"_tag":"Interrupt","fiberId":1}]}""" to "refused The server ended the stream.",
            """{"_tag":"Success","value":null}""" to "refused The server ended the stream.",
        )
        for ((exit, expected) in ends) {
            val sink = Collected<ThreadInput>()
            val before = rig.peer().count("Request")
            subscribe(sink)
            rig.until("the request") { rig.peer().count("Request") == before + 1 }
            val id = rig.peer().idOf(Flags.THREAD)!!
            rig.peer().send(chunk(id, *(1..200).map(::event).toTypedArray()))
            rig.peer().send("""{"_tag":"Exit","requestId":"$id","exit":$exit}""")
            rig.until("the end") { sink.failures.isNotEmpty() }
            assertEquals(listOf("values 200", "failed"), sink.log)
            val failure = sink.failures.single()
            assertEquals(expected, if (failure is StreamFailure.Refused) (if (failure.authorization) "authorization " else "refused ") + failure.message else failure)
        }
    }

    @Test
    fun `a stream that is let go is interrupted and delivers nothing more`() {
        rig.open()
        val sink = Collected<ThreadInput>()
        val stream = rig.on { rig.link.subscribeThread(ThreadSubscription("t", null, true), sink) }
        val id = idOf(Flags.THREAD)
        val busy = CountDownLatch(1)
        rig.sync.execute { busy.await(); stream.cancel() }
        rig.peer().send(chunk(id, event(1)))
        Thread.sleep(80)
        busy.countDown()
        rig.until("the interrupt") { rig.peer().count("Interrupt") == 1 }
        rig.peer().send(chunk(id, event(2)))
        rig.peer().send("""{"_tag":"Exit","requestId":"$id","exit":{"_tag":"Failure","cause":[{"_tag":"Interrupt","fiberId":1}]}}""")
        rig.settle()
        assertEquals(emptyList<String>(), sink.log)
        rig.on { stream.cancel() }
        assertEquals(1, rig.peer().count("Interrupt"))
    }

    // Commands

    private fun command(id: String, payload: String = """{"type":"message.dispatch","commandId":"$id","text":"a \"quoted\" é🙂"}""") = OutboxCommand(id, "t", null, payload)

    @Test
    fun `a command goes out as it is stored, and its answer is read`() {
        val socket = rig.open()
        val typed = """{"_tag":"Fail","error":{"_tag":"OrchestrationV2DispatchCommandError","message":"not now"}}"""
        val cases = listOf(
            """{"_tag":"Success","value":{"sequence":41}}""" to OutboxReply.Accepted(41),
            """{"_tag":"Success","value":{}}""" to OutboxReply.Accepted(0),
            """{"_tag":"Failure","cause":[$typed]}""" to OutboxReply.Refused("not now", RefusalKind.Ambiguous),
            """{"_tag":"Failure","cause":[{"_tag":"Fail","error":{"_tag":"X"}}]}""" to OutboxReply.Refused("X", RefusalKind.Ambiguous),
            """{"_tag":"Failure","cause":[{"_tag":"Die","defect":"x"}]}""" to null,
            """{"_tag":"Failure","cause":[{"_tag":"Interrupt","fiberId":1}]}""" to null,
            """{"_tag":"Failure","cause":[$typed,{"_tag":"Interrupt","fiberId":1}]}""" to null,
            """{"_tag":"Failure","cause":[]}""" to null,
        )
        for ((n, case) in cases.withIndex()) {
            val answers = CopyOnWriteArrayList<OutboxReply?>()
            rig.on { socket.dispatch(command("c-$n")) { rig.sync.check(); answers += it } }
            rig.until("sent") { rig.peer().count("Request") == n + 1 }
            val sent = rig.peer().request(Flags.DISPATCH)!!
            assertEquals(Json.parseToJsonElement(command("c-$n").payload), sent["payload"])
            repeat(2) { rig.peer().send("""{"_tag":"Exit","requestId":${sent["id"]},"exit":${case.first}}""") }
            rig.until("answered") { answers.isNotEmpty() }
            rig.settle()
            assertEquals(listOf(case.second), answers.toList(), case.first)
        }
    }

    @Test
    fun `a socket that ends answers no command, and the session hears of it once`() {
        val socket = rig.open()
        val answers = CopyOnWriteArrayList<OutboxReply?>()
        val sink = subscribe()
        rig.on { socket.dispatch(command("c-1")) { answers += it } }
        idOf(Flags.DISPATCH)
        rig.peer().drop()
        rig.until("closed") { "closed" in rig.events }
        rig.settle()
        assertEquals(listOf("opened", "closed"), rig.events.toList())
        assertEquals(emptyList<Any>(), answers.toList())
        assertEquals(emptyList<String>(), sink.log, "the session tells the streams")
    }

    @Test
    fun `a command on a socket that takes nothing any more has no answer, and nothing after close is told`() {
        val socket = rig.open()
        rig.on { socket.close() }
        rig.until("the server sees it") { rig.peer().isClosed }
        val answers = CopyOnWriteArrayList<OutboxReply?>()
        rig.on { socket.dispatch(command("c-1")) { answers += it } }
        rig.settle()
        assertEquals(listOf("opened"), rig.events.toList())
        assertEquals(emptyList<Any>(), answers.toList())
        assertEquals(0, rig.peer().count("Request"))
    }

    // The socket itself

    @Test
    fun `what is no frame ends the socket, what is unknown does not`() {
        for (bad in listOf("no json", "{", """{"_tag":"Chunk","requestId":"0","values":[""", """{"_tag":"Defect","defect":"x"}""", "\u001e{\"a\"", "[]")) {
            LinkRig().use { r ->
                r.open()
                r.peer().send("""{"_tag":"Pong"}""")
                r.peer().send("""{"_tag":"SomethingNew","requestId":"9"}""")
                r.peer().send("""{"_tag":"Chunk","requestId":"99","values":[1]}""")
                r.peer().send("""{"_tag":"Exit","requestId":"99","exit":{"_tag":"Success","value":1}}""")
                r.settle()
                assertEquals(listOf("opened"), r.events.toList())
                r.peer().send(bad)
                if (bad.startsWith("\u001e")) r.peer().send("\"")
                r.until("$bad ends it") { "closed" in r.events }
            }
        }
    }

    @Test
    fun `every frame counts as a sign of life, parts too`() {
        val socket = rig.open()
        val before = socket.frames
        rig.on { socket.ping() }
        rig.until("the ping") { rig.peer().received.lastOrNull() == """{"_tag":"Ping"}""" }
        rig.peer().send("""{"_tag":"Pong"}""")
        rig.until("a frame") { socket.frames == before + 1 }
        rig.peer().send("\u001e{\"_tag\":")
        rig.until("a part") { socket.frames == before + 2 }
    }

    @Test
    fun `an upgrade that is refused is a closed socket`() {
        for (status in listOf(401, 426, 503)) LinkRig().use { r ->
            r.machine.refuseSocket = status
            r.open()
            assertEquals(listOf("closed"), r.events.toList())
            assertEquals(1, r.machine.count("/ws"), "asked once")
        }
    }

    @Test
    fun `an item is asked for and read, and no answer is none after ten seconds`() {
        rig.open()
        val item = """{"id":"item-1","threadId":"t","ordinal":1,"status":"completed","type":"assistant_message","messageId":"m","text":"x","streaming":false,"updatedAt":"x"}"""
        for ((exit, id) in listOf("""{"_tag":"Success","value":{"item":$item}}""" to "item-1", """{"_tag":"Success","value":{"item":null}}""" to null, """{"_tag":"Failure","cause":[]}""" to null)) {
            rig.machine.onText = { peer, text ->
                val frame = Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
                if (frame["tag"]?.jsonPrimitive?.content == Flags.TURN_ITEM) peer.send("""{"_tag":"Exit","requestId":${frame["id"]},"exit":$exit}""")
            }
            assertEquals(id, rig.answer<dev.terncode.protocol.model.TurnItem?> { rig.link.turnItem("t", "item-1", it) }?.id)
        }
        assertEquals("""{"threadId":"t","itemId":"item-1"}""", rig.peer().request(Flags.TURN_ITEM)!!.getValue("payload").toString())
        rig.machine.onText = { _, _ -> }
        assertNull(rig.answer<dev.terncode.protocol.model.TurnItem?> { rig.link.turnItem("t", "item-1", it) })
    }

    @Test
    fun `without a socket nothing is subscribed and nothing fails`() {
        rig.on { rig.link.subscribeThread(ThreadSubscription("t", null, true), Collected()).cancel() }
        assertNull(rig.answer<dev.terncode.protocol.model.TurnItem?> { rig.link.turnItem("t", "i", it) })
    }
}
