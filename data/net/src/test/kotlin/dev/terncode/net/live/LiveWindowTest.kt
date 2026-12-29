package dev.terncode.net.live

import dev.terncode.net.Commands
import dev.terncode.protocol.model.RunStatus
import dev.terncode.sync.SessionState
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus
import java.io.File
import java.nio.file.Path
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import org.junit.jupiter.api.io.TempDir

/**
 * A message whose answer was lost, in a thread that is busy meanwhile: when there is a connection again, the window no longer
 * holds it, or where it would be (docs/decisions/011.1).
 */
@EnabledIfSystemProperty(named = "tern.sandbox", matches = "true")
class LiveWindowTest {
    @TempDir
    lateinit var directory: Path

    private val ended = setOf(RunStatus.Completed, RunStatus.Failed, RunStatus.Interrupted, RunStatus.Cancelled)

    private fun note(text: String) {
        println("TC_EVIDENCE $text")
        File("build/live.txt").apply { parentFile.mkdirs() }.appendText(text + "\n")
    }

    private fun JsonObject.list(key: String) = (this[key] as JsonArray).map { it.jsonObject }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.content.orEmpty()

    /** Messages of the user with [marker], and the runs that answer them. */
    private fun JsonObject.count(marker: String): Pair<Int, Int> {
        val ids = list("messages").filter { it.string("role") == "user" && marker in it.string("text") }.map { it.string("id") }
        return ids.size to list("runs").count { it.string("userMessageId") in ids }
    }

    /** One that sends and loses its connection. */
    private inner class Sender(name: String, val writer: LiveClient, val arrives: Boolean, before: Int = 2) : AutoCloseable {
        private val proxy = CuttingProxy(Sandbox.PORT)
        private val client = LiveClient(File(directory.toFile(), name).apply { mkdirs() }, proxy.port).apply { pair() }.also { it.begin(); it.live() }
        val thread: String = writer.newThread("T-0104d $name")
        var marker = ""
        var command = ""

        init {
            val shown = writer.Shown(thread).live()
            turns(shown, before)
            shown.close()
        }

        /** A window does not hold all runs of a long thread, so its last one is looked at. */
        private fun LiveClient.Shown.lastRun() = state.data!!.records.runs.maxByOrNull { it.ordinal }

        fun turns(shown: LiveClient.Shown, count: Int) = repeat(count) {
            val before = shown.lastRun()?.ordinal ?: 0
            writer.submit(Commands.message(thread, "Please go on. [tern:echo]", Sandbox.model))
            writer.until("a turn of $thread", 60_000) { shown.lastRun()?.let { it.ordinal > before && it.status in ended } == true }
        }

        /** Sent, and cut off before the answer; whether it got there is what the server says. */
        fun lose() {
            val tries = ArrayList<String>()
            for (n in 1..8) {
                client.until("ready", 60_000) { client.session.status.state == SessionState.Ready || retry() }
                val shown = client.Shown(thread).live()
                marker = "lost-$n-${if (arrives) "there" else "not"}."
                // Nothing else may be under way: it would be what is cut.
                Thread.sleep(1_500)
                if (arrives) proxy.cutAfter(bytesToClient = 0) else proxy.cutAfter(bytesToServer = 0)
                command = client.submit(Commands.message(thread, "Please go on. $marker [tern:echo]", Sandbox.model))
                if (!arrives) proxy.refuses = true
                client.until("the socket is gone", 20_000) { client.session.status.state != SessionState.Ready }
                proxy.refuses = true
                shown.close()
                Thread.sleep(1_000)
                val isThere = writer.Witness().thread(thread).count(marker) == 1 to 1
                val isUnknown = client.on { client.session.sync.commands(thread) }.singleOrNull { it.command.commandId == command }?.status == OutboxStatus.Unknown
                if (isUnknown && isThere == arrives) return
                tries += "${status()}, there $isThere, sent ${client.sends[command]}"
                proxy.disarm()
                proxy.refuses = false
                client.until("that one is over", 60_000) { client.session.sync.status(command) == null || retry() }
            }
            error("it was never cut in the right place: $tries")
        }

        private fun retry(): Boolean {
            if (client.session.status.state == SessionState.Backoff) client.session.retryNow()
            return false
        }

        fun flood(count: Int) {
            val shown = writer.Shown(thread).live()
            turns(shown, count)
            shown.close()
        }

        fun comeBack() {
            assertEquals(OutboxStatus.Unknown, status())
            assertEquals(1, client.sends[command])
            proxy.disarm()
            proxy.refuses = false
            client.until("ready again", 30_000) { client.session.status.state == SessionState.Ready || retry() }
        }

        fun status(): OutboxStatus? = client.status(command)

        fun isConfirmed() = client.isConfirmed(command)

        fun item(): OutboxItem = client.on { client.session.sync.commands(thread).single() }

        /** [test] asks the client itself, so it is not run on its thread. */
        fun until(what: String, millis: Long, test: () -> Boolean) {
            val end = System.currentTimeMillis() + millis
            while (!test()) {
                check(System.currentTimeMillis() < end) { "not in $millis ms: $what; ${status()}" }
                Thread.sleep(20)
            }
        }

        fun sendAgain() = client.on { client.session.sync.sendAgain(command) }

        fun discard(): Boolean = client.on { client.session.sync.discard(command) }

        fun sends() = client.sends[command]

        val pages get() = client.pages.toList()

        fun held() = writer.Witness().thread(thread).count(marker)

        override fun close() {
            client.close()
            proxy.close()
        }
    }

    @Test
    @Timeout(900)
    fun `a message that the window of a busy thread no longer holds`() {
        LiveClient(File(directory.toFile(), "writer").apply { mkdirs() }).apply { pair() }.use { writer ->
            writer.begin()
            writer.live()
            val all = listOf(Sender("there", writer, true), Sender("not there", writer, false), Sender("far away", writer, false), Sender("middle", writer, false, LONG))
            val (there, not, far, middle) = all
            try {
                all.forEach { it.lose() }
                val from = System.currentTimeMillis()
                there.flood(FEW)
                not.flood(FEW)
                far.flood(MANY)
                middle.flood(FEW)
                // After that nothing goes out by itself any more.
                Thread.sleep(maxOf(0L, 125_000 - (System.currentTimeMillis() - from)))
                all.forEach { it.comeBack() }
                there.until("it is found in a page", 20_000) { there.isConfirmed() }
                for (one in listOf(not, middle)) {
                    one.until("it is proven not to be there", 60_000) { one.status() == OutboxStatus.NotDelivered }
                    assertTrue(one.item().canDiscard && !one.item().mayHaveArrived)
                }
                // Its proof is a row of a page that is neither the window nor the beginning of the history.
                assertEquals(listOf(true), middle.pages, "pages of the thread with $LONG turns before the message")
                Thread.sleep(5_000)
                assertEquals(OutboxStatus.Unknown, far.status(), "five pages do not reach so far back")
                assertFalse(far.item().canDiscard)
                assertFalse(far.discard())
                assertEquals(listOf(1, 1, 1), listOf(not, far, middle).map { it.sends() })
                far.sendAgain()
                far.until("the same message again", 30_000) { far.isConfirmed() || far.status() == OutboxStatus.Acked }
                assertEquals(2, far.sends())
                assertTrue(not.discard())
                assertTrue(middle.discard())
                Thread.sleep(2_000)
                assertEquals(listOf(1 to 1, 0 to 0, 1 to 1, 0 to 0), all.map { it.held() })
                note("a busy thread: $FEW turns after a lost message that arrived: confirmed by a page; after one that did not: not delivered, by a page; the same with $LONG turns before it: not delivered, by a row of the one page that was read, which is in the middle of the history; $MANY turns: unknown after five pages, sent again by the user: one message, one run")
            } finally {
                all.forEach { it.close() }
            }
        }
    }

    private companion object {
        const val FEW = 22
        const val MANY = 130
        const val LONG = 40
    }
}
