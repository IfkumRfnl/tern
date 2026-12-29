package dev.terncode.testing.outbox

import dev.terncode.testing.outbox.Fate.AnswerLost
import dev.terncode.testing.outbox.Fate.AppliedThenRefused
import dev.terncode.testing.outbox.Fate.Busy
import dev.terncode.testing.outbox.Fate.NeverArrives
import dev.terncode.testing.outbox.Fate.RefusedEarly
import dev.terncode.testing.outbox.Fate.ThrowsArrived
import dev.terncode.testing.outbox.Fate.ThrowsUnsent
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * Everything of PLAN.md 4.3 and decisions 008 and 011 under a crash and a failing write at every point of [SCRIPTS], and under
 * random faults of every kind. [isFull] false: one scenario per kind of failure, for a store that is slow.
 */
abstract class OutboxFaultSuite(private val factory: OutboxFactory, private val isFull: Boolean = true) {
    private val all = THREADS + C + NEW

    /** A is long and shown in part. */
    private fun world() = OutboxWorld(factory, strict = true, third = true).also {
        it.server.pending[A] = mutableSetOf("request-1", "request-2")
        it.server.pending[B] = mutableSetOf("request-1", "request-2", "request-3")
        it.server.others(A, 60, from = it.serverNow - 7_200_000, step = 60_000)
        it.server.window[A] = 10
        it.server.refuse += "bad"
    }

    @TestFactory
    fun `every crash point leaves a recoverable state`(): List<DynamicTest> {
        val places = SCRIPTS.flatMap { (name, script) ->
            val passed = world().also { it.script() }.crashPoints
            passed.mapIndexed { at, kind -> Triple(name, at, kind) }
        }
        val chosen = if (isFull) places else places.groupBy { it.third }.values.map { it[it.size / 2] }
        return chosen.map { (name, at, kind) -> DynamicTest.dynamicTest("$name, crash at point $at, $kind") { crashes(SCRIPTS.getValue(name), at) } }
    }

    /** What is known right after the crash, before anything else happens, the world checks itself ([Invariants.restarted]). */
    private fun crashes(script: OutboxWorld.() -> Unit, at: Int) {
        val world = world()
        world.crashAt = at
        world.script()
        assertEquals(1, world.crashes)
        world.runClean(all)
    }

    @TestFactory
    fun `every write that fails leaves a whole state`(): List<DynamicTest> = SCRIPTS.filter { isFull || it.key == ONE }.flatMap { (name, script) ->
        val calls = world().also { it.script() }.disk.calls
        val places = if (isFull) 0 until calls else calls / 2..calls / 2
        places.flatMap { at -> LENGTHS.map { DynamicTest.dynamicTest("$name, $it failing from call $at") { fails(script, at, it) } } }
    }

    private fun fails(script: OutboxWorld.() -> Unit, at: Int, length: Int) {
        val world = world()
        world.disk.fails = { it in at until at + length }
        world.script()
        if (length == THEN_CRASH) world.crash()
        world.runClean(all)
    }

    @TestFactory
    fun `random faults`(): List<DynamicTest> = (if (isFull) 1..Integer.getInteger("tern.outbox.seeds", 50) else MIXED..MIXED).map { seed ->
        DynamicTest.dynamicTest("seed $seed") {
            val random = Random(seed * 31 + 11)
            val world = world()
            world.skew = random.nextLong(-600_000, 600_000)
            if (seed % 4 == 0) world.server.window.clear()
            if (seed % 3 == 0) world.crashAt = random.nextInt(80)
            if (seed % 2 == 0) world.server.refusalKind = Refusal.Ambiguous
            if (seed % 5 == 0) world.create(CreateThread(NEW, "A new thread"))
            repeat(120) { step -> randomStep(world, random, step) }
            world.server.unreadable.clear()
            world.disconnect()
            world.runClean(all)
        }
    }

    private fun randomStep(world: OutboxWorld, random: Random, step: Int) {
        val thread = THREADS.random(random)
        when (random.nextInt(25)) {
            0, 1 -> world.submit(SendMessage(thread, if (random.nextInt(6) == 0) "bad $step." else "message $step."))
            2 -> if (step % 3 == 0) submitOther(world, random)
            3, 4 -> world.connect()
            5 -> world.disconnect()
            6, 7, 8 -> world.synchronize((THREADS + NEW).random(random))
            9 -> world.stream()
            10, 11 -> world.answer()
            12 -> world.advance(random.nextLong(1, if (random.nextBoolean()) 2_000 else 90_000))
            13, 14 -> world.fates += Fate.entries.random(random)
            15 -> world.outbox.commands().randomOrNull(random)?.let { if (random.nextInt(3) == 0) world.retry(it) else if (random.nextBoolean()) world.sendAgain(it) }
            16 -> world.outbox.commands().randomOrNull(random)?.let { if (random.nextBoolean()) takeBack(world, it, step) }
            17 -> random.nextInt(world.disk.calls, world.disk.calls + 10).let { at -> world.disk.fails = { it in at until at + 3 } }
            18 -> world.page(thread)
            19 -> world.server.others(A, random.nextInt(40), step = 10)
            20 -> if (random.nextInt(3) == 0) world.answerLate()
            21 -> world.failLookUp(thread)
            22 -> world.serveWanted()
            23 -> rareEvent(world, random)
            24 -> world.listenerThrows = random.nextBoolean()
        }
    }

    private fun submitOther(world: OutboxWorld, random: Random) {
        val request = "request-${1 + random.nextInt(3)}"
        when {
            random.nextInt(3) == 0 -> world.stop(StopRun(A, "run-1"))
            request in world.server.pending.getValue(B) -> world.submit(AnswerRequest(B, request, "accept"))
        }
    }

    private fun takeBack(world: OutboxWorld, id: String, step: Int) {
        val first = world.submitted[id]
        if (world.discard(id) && first is SendMessage && step % 2 == 0) world.submit(SendMessage(first.threadId, "instead $step.", replaces = id))
    }

    private fun rareEvent(world: OutboxWorld, random: Random) {
        when (random.nextInt(8)) {
            0 -> world.delete(THREADS.random(random))
            1 -> world.server.unreadable += A
            2 -> { world.disconnect(); world.server.unreadable.clear() }
            3 -> world.crash()
            4 -> world.advance(OutboxWorld.DAY)
            else -> world.server.pending.getValue(B).randomOrNull(random)?.let { world.server.answerElsewhere(B, it) }
        }
    }

    private companion object {
        const val NEW = "thread-new"

        /** How many calls of the store fail in a row: one, some (then the process ends), some, and all that are left. */
        val LENGTHS = listOf(1, 3, 5, 1_000)
        const val THEN_CRASH = 3

        /** A seed with a crash at a point, ambiguous refusals and a new thread. */
        const val MIXED = 30

        /** A script with every kind of write. */
        const val ONE = "taken back"

        private fun OutboxWorld.all() { connect(); THREADS.filter { it !in shown }.forEach { synchronize(it) }; answer(); stream(); serveWanted(); page(A); advance(1_000) }

        /** Until what was never found is called not delivered (011.6). */
        private fun OutboxWorld.settled() { all(); advance(OutboxWorld.SETTLING); all() }

        private fun OutboxWorld.flood(count: Int) = server.others(A, count, from = serverNow + 10)

        private fun OutboxWorld.lost(thread: String): String? { fates += NeverArrives; all(); return submit(SendMessage(thread, "one")) }

        /** None of them may depend on a submit that succeeds. */
        val SCRIPTS: Map<String, OutboxWorld.() -> Unit> = mapOf(
            "two messages" to { all(); submit(SendMessage(A, "one")); answer(); submit(SendMessage(A, "two")); all() },
            "lost answers" to { fates += listOf(AnswerLost, NeverArrives); all(); submit(SendMessage(A, "one")); all(); submit(SendMessage(B, "two")); all(); all() },
            "offline queue" to { submit(SendMessage(A, "one")); submit(SendMessage(B, "two")); submit(SendMessage(A, "three")); all(); all(); all() },
            "throwing" to { fates += listOf(ThrowsArrived, ThrowsUnsent); all(); submit(SendMessage(A, "one")); submit(SendMessage(A, "two")); all(); all() },
            "refused" to { all(); submit(SendMessage(A, "bad")); answer(); submit(SendMessage(A, "good")); all() },
            "answered elsewhere" to { submit(AnswerRequest(A, "request-1", "accept")); server.answerElsewhere(A, "request-1"); all(); submit(AnswerRequest(A, "request-2", "accept")); all(); all() },
            "taken back" to {
                val id = lost(A)
                repeat(3) { advance(50_000) }
                settled()
                if (id != null && discard(id)) submit(SendMessage(A, "instead", replaces = id))
                settled()
                if (id != null && outbox.status(id) == Status.NotDelivered && discard(id)) submit(SendMessage(A, "instead", replaces = id))
                all()
            },
            "retried" to {
                val id = lost(A)
                repeat(3) { advance(50_000) }
                settled()
                if (id != null) retry(id)
                all()
            },
            "too old" to { submit(AnswerRequest(A, "request-1", "accept")); stop(StopRun(B, "run-1")); advance(130_000); all(); submit(SendMessage(A, "one")); all() },
            "refusals" to {
                fates += listOf(Busy, AppliedThenRefused, RefusedEarly)
                all()
                for ((thread, text) in listOf(A to "one", B to "two", B to "three")) { submit(SendMessage(thread, text)); all() }
                disconnect()
                all()
            },
            "a refused repeat" to { fates += listOf(NeverArrives, RefusedEarly, Busy); all(); submit(SendMessage(B, "one")); all(); all(); disconnect(); all(); disconnect(); all() },
            "rejected, taken back" to {
                fates += RefusedEarly
                all()
                val id = submit(SendMessage(B, "one"))
                all()
                if (id != null) discard(id)
                disconnect()
                all()
                if (id != null && discard(id)) submit(SendMessage(B, "instead", replaces = id))
                all()
            },
            "unproven, sent again" to {
                val id = lost(A)
                flood(100)
                repeat(3) { advance(50_000) }
                all()
                if (id != null) sendAgain(id)
                all()
            },
            "a new thread" to {
                fates += NeverArrives
                create(CreateThread(NEW, "A new thread"))
                submit(SendMessage(NEW, "one"))
                all()
                repeat(2) { all(); synchronize(NEW) }
                all()
            },
        )
    }
}
