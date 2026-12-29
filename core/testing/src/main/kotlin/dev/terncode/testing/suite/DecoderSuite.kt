package dev.terncode.testing.suite

import dev.terncode.testing.CoreUnderTest
import dev.terncode.testing.golden.Golden
import dev.terncode.testing.golden.Play
import dev.terncode.testing.golden.RawJson
import dev.terncode.testing.golden.Views
import java.time.Duration
import kotlin.random.Random
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * The inputs of [DecoderInputs] through a core (PLAN.md 9.8 "Malformed frames"). Every end is compared with the same values
 * without the strange one; that those are right is what the goldens check. An exception is a core's way to say
 * "resubscribe"; an Error, a hang, a view that cannot be printed or a state that does not recover is a failure. T3's own
 * client is not asked to pass: it refuses a whole shell for one bad row.
 */
abstract class DecoderSuite(private val core: () -> CoreUnderTest) {
    private val threads = SESSIONS.map { PropertySession(Golden.load("thread", it)) }
    private val shells = listOf("sequences", "many").map { PropertySession(Golden.load("shell", it)) }

    private fun tests(inputs: Map<String, String>, body: (PropertySession, String) -> Unit): List<DynamicTest> =
        (threads + shells).flatMap { session -> inputs.map { (name, input) -> DynamicTest.dynamicTest("${session.golden.name}, $name") {
            end(session) // before the core of the test: the oracle has one core at a time
            body(session, input)
        } } }

    private val ends = HashMap<String, Play.State>()

    /** The same values without anything strange in them. */
    private fun end(session: PropertySession): Play.State = ends.getOrPut(session.golden.name) {
        session.open(core()).also { play -> session.live.forEach(play.stream::receive) }.snapshot()
    }

    private fun receive(play: Play, value: String) = assertTimeoutPreemptively(Duration.ofSeconds(10)) {
        try { play.stream.receive(value) } catch (_: Exception) { }
    }

    /** Whatever the core made of a value, it can be looked at, its cursor did not go back, and a new subscription brings everything. */
    private fun checkRecovers(play: Play, session: PropertySession, what: String) {
        assertTimeoutPreemptively(Duration.ofSeconds(10)) { play.snapshot() }
        play.subscribe()
        (session.opening + session.live).forEach(play.stream::receive)
        assertEquals(end(session), play.snapshot(), "after $what")
    }

    private fun name(input: String) = input.take(40)

    @TestFactory
    fun `a field nobody knows changes nothing, whatever is in it`() = tests(DecoderInputs.strangeButValid) { session, input ->
        for (place in 0..2) {
            val play = session.open(core())
            session.live.forEachIndexed { i, value -> play.stream.receive(if (i < 3) inject(value, input, place) else value) }
            assertEquals(end(session), play.snapshot(), "with ${name(input)} at $place")
        }
    }

    @TestFactory
    fun `deep nesting is read or refused and does no harm`() = tests(DecoderInputs.deep) { session, input ->
        for (place in 0..2) {
            val play = session.open(core())
            receive(play, inject(session.live.first(), input, place))
            checkRecovers(play, session, name(input))
        }
    }

    @TestFactory
    fun `what is no JSON is refused or skipped and does no harm later`() =
        tests(DecoderInputs.badScalars.associateBy { it.map { c -> if (c < ' ' || c.isSurrogate()) "U+%04X".format(c.code) else "$c" }.joinToString("") }) { session, input ->
            for (place in 0..2) for (value in listOf(session.live.first(), session.opening.first())) {
                val play = session.open(core())
                receive(play, inject(value, input, place))
                checkRecovers(play, session, name(input))
            }
        }

    @TestFactory
    fun `a scalar that is replaced by something else does no harm`() =
        tests((DecoderInputs.strangeButValid + DecoderInputs.badScalars.associateBy { "bad ${name(it)}" }).filterValues { it.length < 1_000 }) { session, input ->
            val random = Random(input.hashCode())
            repeat(4) {
                val value = if (random.nextBoolean()) session.live.random(random) else session.opening.first()
                val play = session.open(core())
                receive(play, replaceScalar(value, input, random))
                checkRecovers(play, session, name(input))
            }
        }

    @TestFactory
    fun `a sequence that is no sequence is refused`() = tests(DecoderInputs.badSequences.associateBy { it }) { session, input ->
        val event = session.live.first { RawJson.sequence(it) != null }
        val snapshot = session.opening.first()
        val bad = listOf(event.replaceFirst(SEQUENCE, "\"sequence\":$input"), snapshot.replaceFirst(SNAPSHOT_SEQUENCE, "\"snapshotSequence\":$input"))
        for (value in bad) {
            val play = session.open(core())
            val before = play.snapshot()
            receive(play, value)
            assertEquals(before.withoutSync(), play.snapshot().withoutSync(), "with the sequence $input")
            checkRecovers(play, session, "the sequence $input")
        }
    }

    @TestFactory
    fun `one bad row does not lose the shell`(): List<DynamicTest> = shellSnapshots().flatMap { (name, snapshot) ->
        DecoderInputs.badShellRows.map { bad ->
            DynamicTest.dynamicTest("$name, $bad") {
                val start = snapshot.indexOf("\"threads\":") + "\"threads\":".length
                val rows = RawJson.elements(snapshot, start)
                for (at in listOf(0, rows.size / 2, rows.size - 1)) {
                    val id = RawJson.parse(rows[at]).getValue("id").jsonPrimitive.content
                    val changed = rows.mapIndexed { i, row -> if (i == at) bad.replace("ID", id) else row }
                    val play = Play(core(), null).also { it.subscribe() }
                    play.stream.receive(snapshot.substring(0, start) + changed.joinToString(",", "[", "]") + snapshot.substring(start + rows.joinToString(",").length + 2))
                    val good = rows.filterIndexed { i, _ -> i != at }.map { RawJson.parse(it).getValue("id").jsonPrimitive.content }.toSet()
                    assertEquals(good, ids(play) - id, "row $at is bad")
                    assertEquals(RawJson.snapshotSequence(snapshot), play.stream.cursor())
                }
            }
        }
    }

    /** Snapshots whose rows all have an id of their own. */
    private fun shellSnapshots(): List<Pair<String, String>> = Golden.all("shell")
        .map { it.name to it.subscriptions.first().first() }
        .filter { (_, value) -> RawJson.kind(value) == "snapshot" && !RawJson.isEnrichment(value) && RawJson.elements(value, value.indexOf("\"threads\":") + 10).size > 2 }

    private fun ids(play: Play): Set<String> =
        (Views.normalize(play.stream.view())["threads"] as? JsonArray).orEmpty().mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }.toSet()

    /** [input] as a field nobody knows: first in the value, first in its largest part, and last in the value. */
    private fun inject(value: String, input: String, place: Int): String = when (place) {
        0 -> "{\"zzUnknown\":$input," + value.drop(1)
        1 -> PART.find(value)?.let { value.replaceRange(it.range, it.value + "\"zzUnknown\":$input,") } ?: ("{\"zzUnknown\":$input," + value.drop(1))
        else -> value.dropLast(1) + ",\"zzUnknown\":$input}"
    }

    private fun replaceScalar(value: String, input: String, random: Random): String {
        val scalars = SCALAR.findAll(value).toList()
        val hit = scalars[random.nextInt(scalars.size)]
        return value.replaceRange(hit.groups[1]!!.range, input)
    }

    private companion object {
        val SESSIONS = listOf("resume-nothing-new", "streaming", "every-item-event").filter { PropertySession.usable(Golden.load("thread", it)) }.ifEmpty { listOf("populated") }
        val SEQUENCE = Regex("\"sequence\":\\d+")
        val SNAPSHOT_SEQUENCE = Regex("\"snapshotSequence\":\\d+")
        val PART = Regex("\"(?:payload|thread|project|projection|snapshot)\":\\{")
        val SCALAR = Regex("\":(\"[^\"\\\\]{0,40}\"|-?\\d+(?:\\.\\d+)?|true|false|null)[,}]")
    }
}
