package dev.terncode.net

import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.HistoryView
import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.Machine
import dev.terncode.sync.Route
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.ShellLoad
import dev.terncode.sync.ShellRequest
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.shell.ShellIdentity
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The machine's HTTP interface, and its answers to who it is. */
class LinkHttpTest {
    private val rig = LinkRig()

    @AfterEach
    fun close() = rig.close()

    private val window = """{"snapshotSequence":7,"projection":{"thread":{"id":"t","projectId":"p","title":"T","updatedAt":"x"},"runs":[],"messages":[],"turnItems":[],"visibleTurnItems":[],"updatedAt":"x"}}"""

    private fun use() = rig.on { rig.link.use(rig.route) }

    private fun thread(id: String = "t") = rig.answer<ThreadLoad> { rig.link.http.thread(id, it) }

    private fun shell(request: ShellRequest = ShellRequest(true, true, 5)) = rig.answer<ShellLoad> { rig.link.http.shell(request, it) }

    private fun history(request: HistoryRequest) = rig.answer<HistoryLoad> { rig.link.http.history(request, it) }

    @Test
    fun `a window is asked for with all the official flags, signed, and may be compressed`() {
        use()
        rig.handler = { Told(200, window, gzip = true) }
        assertTrue(thread("thread/1?x") is ThreadLoad.Present)
        val asked = rig.machine.asked.last()
        assertEquals("/api/orchestration/threads/thread%2F1%3Fx/bounded", asked.path)
        assertEquals(mapOf("compactTurnItems" to "1", "dedupeBodies" to "1", "compactIds" to "1", "deferWork" to "1"), asked.query)
        assertEquals("2", asked.headers["x-t3-orchestration-protocol"])
        assertEquals("gzip", asked.headers["accept-encoding"])
        assertEquals("DPoP token-1", asked.headers["authorization"])
        assertTrue(FakeMachine.signedBy(asked) != null)
        assertFalse("?" in asked.proof.toString())
    }

    @Test
    fun `missing is the machine's own word, everything else is a window that could not be had`() {
        use()
        val answers = listOf(
            Told(404, """{"_tag":"EnvironmentResourceNotFoundError","code":"not_found","traceId":"0123456789abcdef"}""") to ThreadLoad.Missing,
            Told(404, "<html>not here</html>") to ThreadLoad.Unavailable, Told(404, "{}") to ThreadLoad.Unavailable, Told(500, """{"code":"internal_error"}""") to ThreadLoad.Unavailable,
            Told(401, """{"code":"auth_invalid"}""") to ThreadLoad.Unavailable, Told(200, "{}") to ThreadLoad.Unavailable, Told(200, window.dropLast(9)) to ThreadLoad.Unavailable,
            Told(302, "", mapOf("location" to "https://example.invalid")) to ThreadLoad.Unavailable, Told(200, silent = true) to ThreadLoad.Unavailable,
        )
        for ((told, expected) in answers) {
            rig.handler = { told }
            assertEquals(expected, thread(), "${told.status} ${told.body}")
        }
    }

    @Test
    fun `the shell, whole or resumable`() {
        use()
        rig.handler = { Told(200, """{"schemaVersion":2,"snapshotSequence":40,"threads":[],"archivedThreads":[],"projects":[],"projectIdentities":"abc"}""", gzip = true) }
        val present = shell() as ShellLoad.Present
        assertEquals(40, present.snapshot.snapshotSequence)
        assertEquals("abc", present.snapshot.projectIdentities)
        assertEquals("/api/orchestration/shell", rig.machine.asked.last().path)
        assertEquals(mapOf("omitIdleSubagents" to "1", "omitOlderSettled" to "1", "resumeFrom" to "5"), rig.machine.asked.last().query)
        rig.handler = { Told(200, """{"resumable":true}""") }
        assertEquals(ShellLoad.Resumable, shell())
        shell(ShellRequest(false, false, null))
        assertEquals(emptyMap<String, String>(), rig.machine.asked.last().query)
        for (told in listOf(Told(200, "nothing"), Told(503), Told(200, silent = true))) {
            rig.handler = { told }
            assertEquals(ShellLoad.Failed, shell())
        }
    }

    @Test
    fun `older pages, by view`() {
        use()
        rig.handler = { Told(200, """{"snapshotSequence":1,"items":[],"nextCursor":"c-2","hasMoreHistory":true}""") }
        val page = history(HistoryRequest("t", "c 1", null, HistoryView.Full)) as HistoryLoad.Page
        assertEquals("c-2", page.page.nextCursor)
        assertEquals("/api/orchestration/threads/t/history", rig.machine.asked.last().path)
        assertEquals(mapOf("cursor" to "c 1", "compactIds" to "1", "deferWork" to "1"), rig.machine.asked.last().query)
        history(HistoryRequest("t", "c", "entry", HistoryView.Conversation))
        assertEquals(mapOf("cursor" to "c", "compactIds" to "1", "throughEntryId" to "entry", "view" to "conversation"), rig.machine.asked.last().query)
        history(HistoryRequest("t", "c", "entry", HistoryView.Work))
        assertEquals("work", rig.machine.asked.last().query["view"])
        rig.handler = { Told(500) }
        assertTrue(history(HistoryRequest("t", "c", null, HistoryView.Full)) is HistoryLoad.Failed)
    }

    @Test
    fun `without a route nothing is asked`() {
        assertEquals(ThreadLoad.Unavailable, thread())
        rig.on { rig.link.use(Route("x", "http://example.com/")) }
        assertEquals(ThreadLoad.Unavailable, thread(), "a plain address on the open network")
        assertEquals(0, rig.machine.asked.size)
    }

    @Test
    fun `an answer nobody waits for any more is not told`() {
        use()
        rig.handler = { Thread.sleep(300); Told(200, """{"resumable":true}""") }
        var told = false
        val request = rig.on { rig.link.http.shell(ShellRequest(true, true, null)) { told = true } }
        Thread.sleep(50)
        rig.on { request.cancel() }
        Thread.sleep(500)
        rig.settle()
        assertFalse(told)
    }

    // Who is there

    private fun describe(body: Told): LinkAnswer<Machine> {
        rig.handler = { body }
        return rig.answer { rig.link.describe(rig.route, it) }
    }

    @Test
    fun `a descriptor says which machine, which protocol and which shell`() {
        val full = describe(Told(200, """{"environmentId":"env-1","label":"Desk","serverVersion":"1.2","databaseMigration":7,"orchestrationProtocolVersion":2,"capabilities":{"shellThreadFamilies":true,"shellOlderSettled":true}}"""))
        val machine = (full as LinkAnswer.Given).value
        assertEquals("env-1" to 2, machine.environmentId to machine.protocol)
        assertEquals(ShellIdentity("1.2", "7", omitIdleSubagents = true, omitOlderSettled = true), machine.shell)
        assertNull(rig.machine.asked.last().headers["authorization"], "who is there is asked without a credential")
        val old = (describe(Told(200, """{"environmentId":"env-1"}""")) as LinkAnswer.Given).value
        assertEquals(1, old.protocol)
        assertNull(old.shell)
        val half = (describe(Told(200, """{"environmentId":"env-1","serverVersion":"1","capabilities":{"shellThreadFamilies":false,"shellOlderSettled":true}}""")) as LinkAnswer.Given).value
        assertEquals(ShellIdentity("1", null, omitIdleSubagents = false, omitOlderSettled = false), half.shell)
    }

    @Test
    fun `an answer of something else is nobody`() {
        for (told in listOf(Told(200, "<html></html>"), Told(200, "{}"), Told(200, """{"environmentId":""}"""), Told(404), Told(302), Told(200, silent = true), Told(200, "x".repeat(1_100_000)))) {
            assertEquals(SessionProblem.Unreachable, (describe(told) as LinkAnswer.Failed).problem)
        }
        val plain = rig.answer<LinkAnswer<Machine>> { rig.link.describe(Route("x", "http://example.com/"), it) }
        assertTrue(plain is LinkAnswer.Failed)
        assertTrue(rig.answer<LinkAnswer<Machine>> { rig.link.describe(Route("x", "no address"), it) } is LinkAnswer.Failed)
    }

    @Test
    fun `the configuration's identity is the descriptor's, so that an early load can be used`() {
        val shell = """"shellThreadFamilies":true,"shellOlderSettled":true"""
        val described = (describe(Told(200, """{"environmentId":"e","serverVersion":"1.2","databaseMigration":7,"capabilities":{$shell}}""")) as LinkAnswer.Given).value.shell
        val configured = checkNotNull(Configuration.read("""{"type":"snapshot","config":{"environment":{"environmentId":"e","serverVersion":"1.2","databaseMigration":7},$shell}}""").config)
        assertEquals(described, configured.traits.shell)
    }

    // Small things

    @Test
    fun `routes are tried nearest first, and those that tokens must not travel are left out`() {
        val known = listOf("https://desk.example.com/", "http://100.64.1.2:9/", "http://192.168.1.2:9/", "http://8.8.8.8/", "nonsense").map { KnownRoute(it) } + KnownRoute("https://tunnel.example.com/", "connect:acc")
        assertEquals(listOf("http://192.168.1.2:9/", "http://100.64.1.2:9/", "https://desk.example.com/", "https://tunnel.example.com/"), Routes.inOrder(known).map { it.address })
        assertEquals(Routes.inOrder(known), Routes.inOrder(Routes.decode(Routes.encode(known))))
        assertEquals(emptyList<KnownRoute>(), Routes.decode("no"))
    }

    @Test
    fun `addresses a machine tells of are ways in only in its own networks, and with a token that may go there`() {
        val told = listOf("http://192.168.1.2:9/", "http://100.64.1.2:9", "http://127.0.0.1:9/", "https://evil.example.com/", "http://8.8.8.8/", "nonsense")
        val tunnel = KnownRoute("https://tunnel.example.com/", "connect:acc")
        fun learned(vararg stored: KnownRoute) = Routes.learned(stored.toList(), told).map { it.route.id }
        assertEquals(listOf("connect:acc:http://192.168.1.2:9/", "connect:acc:http://100.64.1.2:9/"), learned(tunnel))
        assertEquals(listOf("direct:http://100.64.1.2:9/"), learned(KnownRoute("https://desk.example.com/")), "a pairing over TLS never goes in the clear")
        assertEquals(listOf("direct:http://192.168.1.2:9/", "direct:http://100.64.1.2:9/"), learned(KnownRoute("http://192.168.1.7:9/")))
        assertEquals(emptyList<String>(), learned())
        val all = Routes.inOrder(listOf(tunnel) + Routes.learned(listOf(tunnel), told))
        assertEquals(listOf(RouteKind.Lan, RouteKind.Tailnet, RouteKind.Connect).map { it.ordinal }, all.map { it.rank })
    }

    @Test
    fun `every command carries the ids the outbox gives`() {
        val model = ModelChoice("i", "m")
        for (command in listOf(Commands.message("t", "a \"b\"", model), Commands.approval("t", "r", "accept"), Commands.answers("t", "r", mapOf("q" to "a")), Commands.interrupt("t", "run"), Commands.createThread("t", "p", "T", model))) {
            val json = kotlinx.serialization.json.Json.parseToJsonElement(command.payload("command-1", "message-1")) as kotlinx.serialization.json.JsonObject
            assertEquals("command-1", json.text("commandId"))
            assertEquals("t", json.text("threadId"))
            if (command.effect == dev.terncode.sync.outbox.Effect.Message) assertEquals("message-1", json.text("messageId"))
            assertEquals(json.text("type") in setOf("runtime-request.respond", "run.interrupt"), command.isUrgent, "what is not sent any more after two minutes")
        }
    }
}
