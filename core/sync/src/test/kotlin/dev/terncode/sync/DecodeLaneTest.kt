package dev.terncode.sync

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** Order, failure and acknowledgement of values that are read on other threads. */
@Timeout(30)
class DecodeLaneTest {
    private class Sink : StreamSink<Int> {
        val batches = ArrayList<List<Int>>()
        val failures = ArrayList<StreamFailure>()

        override fun received(values: List<Int>) {
            batches += values
        }

        override fun failed(failure: StreamFailure) {
            failures += failure
        }
    }

    /** Runs tasks when and in the order the test says. */
    private class Steps : Executor {
        val tasks = ArrayList<Runnable>()

        override fun execute(task: Runnable) {
            tasks += task
        }

        fun run(at: Int = 0) = tasks.removeAt(at).run()
    }

    private val pool = Steps()
    private val sync = Steps()
    private val sink = Sink()
    private val applied = ArrayList<Int>()
    private val lane = DecodeLane(pool, sync, String::toInt, sink)

    @Test
    fun `values that are read out of order arrive in order, as one batch`() {
        for (i in 0..3) lane.received(listOf("$i", "${i}0")) { applied += i }
        pool.run(3)
        pool.run(1)
        assertTrue(sync.tasks.isEmpty())
        pool.run(0)
        sync.run()
        assertEquals(listOf(listOf(0, 0, 1, 10)), sink.batches)
        assertEquals(listOf(0, 1), applied)
        pool.run(0)
        sync.run()
        assertEquals(listOf(2, 20, 3, 30), sink.batches.last())
        assertTrue(sync.tasks.isEmpty())
    }

    @Test
    fun `what comes before an unreadable value is applied, nothing after it`() {
        for (text in listOf("1", "x", "3")) lane.received(listOf(text)) { applied += 1 }
        repeat(3) { pool.run() }
        sync.run()
        assertEquals(listOf(listOf(1)), sink.batches)
        assertEquals(listOf<StreamFailure>(StreamFailure.Unreadable), sink.failures)
        assertEquals(1, applied.size)
        lane.received(listOf("4")) { }
        assertTrue(pool.tasks.isEmpty())
    }

    @Test
    fun `a closed lane delivers nothing`() {
        lane.received(listOf("1")) { applied += 1 }
        pool.run()
        lane.close()
        sync.run()
        assertTrue(sink.batches.isEmpty() && applied.isEmpty())
    }

    @Test
    fun `on real threads nothing is lost or swapped`() {
        val decoders = Executors.newFixedThreadPool(2)
        val thread = SyncThread({ Thread(it, "sync") })
        val random = Random(3)
        val busy = random.nextInt(1, 2000)
        val done = CountDownLatch(1)
        val total = 5_000
        val lane = DecodeLane(decoders, thread, { text -> repeat(text.hashCode() and busy) { }; text.toInt() }, object : StreamSink<Int> {
            override fun received(values: List<Int>) {
                thread.check()
                sink.received(values)
                if (values.last() == total) done.countDown()
            }

            override fun failed(failure: StreamFailure) = sink.failed(failure)
        })
        for (i in 1..total) lane.received(listOf("$i")) { }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertEquals((1..total).toList(), sink.batches.flatten())
        thread.shutdown()
        decoders.shutdown()
    }
}
