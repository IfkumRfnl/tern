package dev.terncode.push.spike

import com.sun.net.httpserver.HttpServer
import dev.terncode.push.PushAddress
import dev.terncode.push.PushEnvelope
import dev.terncode.push.Rfc8291
import dev.terncode.push.WebPush
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.appendText
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SenderTest {
    @TempDir lateinit var dir: Path

    private val rfc = Rfc8291
    private val address = PushAddress("https://push.example/upSecretTopic?up=1", rfc.target)
    private val start = 1_790_000_000_000

    private class FakeTime(var now: Long) : Time {
        override fun now() = now
        override fun sleepUntil(at: Long) { now = maxOf(now, at) }
    }

    private val time = FakeTime(start)
    private val sent = ArrayList<Pair<Long, ByteArray>>()
    private var reply: (Int) -> Reply = { Reply(200) }

    private fun ledger(cap: Int = 100) = Ledger.open(dir.resolve("ledger.txt"), time, cap)

    private fun send(part: Part, cap: Int = 100): Outcome = ledger(cap).use { ledger ->
        val log = RunLog(dir.resolve("sends.jsonl"))
        Sender(address, "night1", log, ledger, time, { _, body -> sent += time.now to body; reply(sent.size) }) {}.run(part)
    }

    private fun envelope(body: ByteArray) = PushEnvelope.parse(WebPush.decrypt(body, rfc.receiver, rfc.auth))

    @Test fun `the schedule follows the conditions of the plan`() {
        val idle = Schedule.of(Part.IDLE, "night1")
        val doze = Schedule.of(Part.DOZE, "night1")
        assertTrue(idle.first().offsetMs >= 5 * 60_000 - 15_000 + 15_000)
        assertTrue(doze.first().offsetMs >= 60 * 60_000)
        assertTrue(doze.zipWithNext().all { (a, b) -> b.offsetMs - a.offsetMs >= 7 * 60_000 }, "no push keeps the phone out of doze")
        assertTrue(doze.last().offsetMs < 9 * 3_600_000)
        assertTrue(idle.size >= 30 && doze.size >= 20)
        assertEquals(doze, Schedule.of(Part.DOZE, "night1"))
        assertNotEquals(doze, Schedule.of(Part.DOZE, "night2"))
        val night = Part.entries.filter { it != Part.TEST }.sumOf { Schedule.of(it, "x").size }
        assertTrue(night + 5 <= Ledger.MAX_PER_DAY, "a whole night and some tests fit in the cap")
        assertEquals(100, Ledger.MAX_PER_DAY)
    }

    @Test fun `a part sends every planned push once, on time, and only fixed sizes`() {
        assertEquals(Outcome.DONE, send(Part.DOZE))
        val plan = Schedule.of(Part.DOZE, "night1")
        assertEquals(plan.map { start + it.offsetMs }, sent.map { it.first })
        assertEquals(sent.map { it.first }, sent.map { envelope(it.second).at })
        assertEquals(setOf(512, 1024, 2048, 4096), sent.map { it.second.size }.toSet())
        assertEquals(plan.size, sent.map { envelope(it.second).key }.toSet().size)
    }

    @Test fun `resuming continues where it stopped and never sends twice`() {
        reply = { n -> if (n == 5) throw InterruptedException("killed") else Reply(200) }
        assertThrows(InterruptedException::class.java) { send(Part.DOZE) }
        val killedAt = time.now
        time.now = killedAt + 1000
        reply = { Reply(200) }
        assertEquals(Outcome.DONE, send(Part.DOZE))
        assertEquals(Schedule.of(Part.DOZE, "night1").size, sent.size)
        assertEquals(sent.size, sent.map { envelope(it.second).key }.toSet().size)
        assertEquals(Outcome.DONE, send(Part.DOZE), "already done")
        assertEquals(Schedule.of(Part.DOZE, "night1").size, sent.size)
    }

    @Test fun `pushes missed while the PC was off are skipped, not sent in a burst`() {
        reply = { n -> if (n == 2) throw InterruptedException() else Reply(200) }
        assertThrows(InterruptedException::class.java) { send(Part.DOZE) }
        time.now += 3 * 3_600_000
        reply = { Reply(200) }
        val resumed = time.now
        assertEquals(Outcome.DONE, send(Part.DOZE))
        val plan = Schedule.of(Part.DOZE, "night1").map { start + it.offsetMs }
        assertEquals(plan.filter { it > resumed - 60_000 }.size + 2, sent.size)
        assertTrue(sent.drop(2).all { it.first >= resumed })
        assertEquals(plan.size - sent.size, dir.resolve("sends.jsonl").readText().lines().count { "pc-was-not-running" in it })
    }

    @Test fun `the cap counts every attempt, across restarts, and stops`() {
        reply = { Reply(error = "ConnectException") }
        assertEquals(Outcome.CAP, send(Part.IDLE, cap = 7))
        assertEquals(7, sent.size)
        assertEquals(Outcome.CAP, send(Part.IDLE, cap = 7))
        assertEquals(7, sent.size)
        time.now += 25 * 3_600_000
        assertEquals(7, ledger(7).use { it.left() })
    }

    @Test fun `the cap cannot be raised and a damaged ledger refuses to send`() {
        assertThrows(IllegalArgumentException::class.java) { ledger(101) }
        ledger().use { assertTrue(it.spend()) }
        dir.resolve("ledger.txt").appendText("garbage\n")
        assertThrows(IllegalStateException::class.java) { ledger() }
    }

    @Test fun `a ledger from the future still counts`() {
        dir.resolve("ledger.txt").writeText((1..100).joinToString("") { "${start + 3_600_000}\n" })
        assertEquals(Outcome.CAP, send(Part.IDLE))
        assertTrue(sent.isEmpty())
    }

    @Test fun `only one sender at a time`() {
        ledger().use { assertThrows(IllegalStateException::class.java) { ledger() } }
        ledger().close()
    }

    @Test fun `a refusal by the server stops the part, a limit waits`() {
        reply = { Reply(404) }
        assertEquals(Outcome.STOPPED, send(Part.IDLE))
        assertEquals(1, sent.size)
        reply = { n -> if (n == 2) Reply(429, retryAfterSeconds = 600) else Reply(200) }
        assertEquals(Outcome.DONE, send(Part.DOZE))
        val gap = sent[2].first - sent[1].first
        assertTrue(gap >= 600_000, "$gap")
    }

    @Test fun `a redirect counts as a refusal`() {
        reply = { Reply(302) }
        assertEquals(Outcome.STOPPED, send(Part.IDLE))
    }

    @Test fun `the test part sends one push per call`() {
        assertEquals(Outcome.DONE, send(Part.TEST))
        assertEquals(1, sent.size)
        assertEquals(Outcome.DONE, send(Part.TEST))
        assertEquals(2, sent.map { envelope(it.second).key }.toSet().size)
    }

    @Test fun `a torn last line in the log is survived`() {
        send(Part.TEST)
        dir.resolve("sends.jsonl").appendText("{\"type\":\"try\",\"pa")
        send(Part.TEST)
        val records = RunLog(dir.resolve("sends.jsonl")).read()
        assertEquals(2, records.count { it is SendRecord.Try })
    }

    @Test fun `no secret reaches the log or the ledger`() {
        send(Part.IDLE)
        val text = dir.resolve("sends.jsonl").readText() + dir.resolve("ledger.txt").readText()
        assertFalse("upSecretTopic" in text || "push.example" in text)
    }

    @Test fun `no consent, or consent for another host, means nothing is opened`() {
        val file = dir.resolve("consent.txt")
        assertFalse(Consent.given(file, address))
        file.writeText("other.example\n")
        assertFalse(Consent.given(file, address))
        file.writeText("push.example\n")
        assertTrue(Consent.given(file, address))
    }

    /** The real HTTP client against a server on loopback. Nothing else is contacted. */
    @Test fun `over HTTP`() {
        class Seen(val method: String, val query: String?, val headers: Map<String, String?>, val body: ByteArray)
        val seen = CopyOnWriteArrayList<Seen>()
        var status = 200
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { x ->
            val names = listOf("Content-Encoding", "TTL", "Urgency", "Content-Type", "Authorization", "Cookie")
            seen += Seen(x.requestMethod, x.requestURI.query, names.associateWith { x.requestHeaders.getFirst(it) }, x.requestBody.readBytes())
            if (status == 302) x.responseHeaders.add("Location", "/elsewhere")
            if (status == 429) x.responseHeaders.add("Retry-After", "120")
            x.sendResponseHeaders(status, -1)
            x.close()
        }
        server.start()
        try {
            val local = PushAddress("http://127.0.0.1:${server.address.port}/upX?up=1", rfc.target)
            val body = WebPush.encrypt(rfc.plaintext, rfc.target)
            val http = HttpTransport()
            assertEquals(200, http.send(local, body).status)
            val one = seen.single()
            assertEquals("POST", one.method)
            assertEquals("up=1", one.query)
            assertEquals("aes128gcm", one.headers["Content-Encoding"])
            assertEquals("high", one.headers["Urgency"])
            assertEquals("43200", one.headers["TTL"])
            assertNull(one.headers["Authorization"])
            assertNull(one.headers["Cookie"])
            assertTrue(rfc.plaintext.contentEquals(WebPush.decrypt(one.body, rfc.receiver, rfc.auth)))
            status = 302
            assertEquals(302, http.send(local, body).status)
            assertEquals(2, seen.size, "redirects are not followed")
            status = 429
            assertEquals(120L, http.send(local, body).retryAfterSeconds)
        } finally {
            server.stop(0)
        }
        val gone = HttpTransport().send(PushAddress("http://127.0.0.1:${server.address.port}/x", rfc.target), ByteArray(1))
        assertEquals("ConnectException", gone.error)
        assertTrue(Files.exists(dir))
    }
}
