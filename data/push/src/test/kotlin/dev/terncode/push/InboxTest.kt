package dev.terncode.push

import dev.terncode.push.PushRejected.Reason
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InboxTest {
    private val rfc = Rfc8291
    private val shown = ArrayList<PushEnvelope>()

    private class MemoryStore(var keys: List<String> = emptyList()) : SeenStore {
        override fun load() = keys
        override fun save(keys: List<String>) { this.keys = keys }
    }

    private fun inbox(store: SeenStore = MemoryStore(), capacity: Int = 512) =
        PushInbox(rfc.receiver, rfc.auth, SeenEvents(store, capacity))

    private fun envelope(n: Int) =
        PushEnvelope(PushEnvelope.eventKey("e", "t", PushKind.TEST, "$n"), "e", "t", PushKind.TEST, n.toLong())

    private fun body(e: PushEnvelope) = WebPush.encrypt(e.encode(), rfc.target)

    @Test fun `two bridges sending one event show it once`() {
        val inbox = inbox()
        assertTrue(inbox.accept(body(envelope(1))) { shown += it } is PushResult.Accepted)
        assertTrue(inbox.accept(body(envelope(1))) { shown += it } is PushResult.Duplicate)
        assertEquals(listOf(envelope(1)), shown)
    }

    @Test fun `a replayed ciphertext shows nothing`() {
        val inbox = inbox()
        val b = body(envelope(1))
        repeat(3) { inbox.accept(b) { e -> shown += e } }
        assertEquals(1, shown.size)
    }

    @Test fun `order and delay do not matter`() {
        val inbox = inbox()
        for (n in listOf(3, 1, 2, 3, 1, 2)) inbox.accept(body(envelope(n))) { shown += it }
        assertEquals(listOf(3L, 1L, 2L), shown.map { it.at })
    }

    @Test fun `still known after a restart`() {
        val store = MemoryStore()
        inbox(store).accept(body(envelope(1))) { shown += it }
        assertTrue(inbox(store).accept(body(envelope(1))) { shown += it } is PushResult.Duplicate)
    }

    @Test fun `a failed notification is not remembered as shown`() {
        val inbox = inbox()
        assertThrows(IllegalStateException::class.java) { inbox.accept(body(envelope(1))) { error("no") } }
        assertTrue(inbox.accept(body(envelope(1))) { shown += it } is PushResult.Accepted)
    }

    @Test fun `refused pushes say why, change nothing and are counted`() {
        val store = MemoryStore()
        val inbox = inbox(store)
        val good = body(envelope(1))
        fun reason(b: ByteArray) = (inbox.accept(b) { shown += it } as PushResult.Refused).reason
        assertEquals(Reason.TAG, reason(good.clone().also { it[200] = (it[200] + 1).toByte() }))
        assertEquals(Reason.SIZE, reason(ByteArray(0)))
        assertEquals(Reason.ENVELOPE, reason(WebPush.encrypt("hello".encodeToByteArray(), rfc.target)))
        assertEquals(3, inbox.refused)
        assertTrue(shown.isEmpty() && store.keys.isEmpty())
        assertTrue(inbox.accept(good) { shown += it } is PushResult.Accepted)
    }

    @Test fun `memory is bounded and drops the oldest`() {
        val store = MemoryStore()
        val inbox = inbox(store, capacity = 3)
        for (n in 1..5) inbox.accept(body(envelope(n))) { shown += it }
        assertEquals((3..5).map { envelope(it).key }, store.keys)
        assertTrue(inbox.accept(body(envelope(3))) { shown += it } is PushResult.Duplicate)
        assertTrue(inbox.accept(body(envelope(1))) { shown += it } is PushResult.Accepted)
    }

    @Test fun `one event on many threads is shown once`() {
        val inbox = inbox()
        val count = AtomicInteger()
        val go = CountDownLatch(1)
        val workers = List(8) {
            thread {
                val b = body(envelope(1))
                go.await()
                inbox.accept(b) { count.incrementAndGet() }
            }
        }
        go.countDown()
        workers.forEach { it.join() }
        assertEquals(1, count.get())
    }
}
