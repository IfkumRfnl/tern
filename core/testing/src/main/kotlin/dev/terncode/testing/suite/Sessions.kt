package dev.terncode.testing.suite

import dev.terncode.testing.CoreUnderTest
import dev.terncode.testing.golden.Golden
import dev.terncode.testing.golden.Play
import dev.terncode.testing.golden.RawJson
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest

internal const val SYNCHRONIZED = """{"kind":"synchronized"}"""

/**
 * A golden session reduced to what the property tests need: the opening values up to the first `synchronized`, then the
 * live values. Its end state is the oracle's, whatever way the values are delivered.
 */
internal class PropertySession(val golden: Golden) {
    val values: List<String> = golden.subscriptions.single()
    private val first = values.indexOf(SYNCHRONIZED)
    val opening: List<String> = values.take(first + 1)
    val live: List<String> = values.drop(first + 1)

    fun open(core: CoreUnderTest): Play = Play(core, golden.threadId).also { play ->
        play.subscribe()
        opening.forEach(play.stream::receive)
    }

    /** Also right when the session was played another way: same cursor, same view. */
    fun checkEnd(play: Play, how: String) = Play.check(play.stream, golden.end, "${golden.name}, $how")

    companion object {
        /**
         * Sessions with one subscription that open with a snapshot and stay live. A second full snapshot may lower the
         * cursor, so repeated values would count again: those sessions are for the goldens only.
         */
        fun usable(golden: Golden): Boolean {
            if (golden.hasHistory || golden.subscriptions.size != 1) return false
            val kinds = golden.subscriptions.single().map(RawJson::kind)
            val opening = kinds.takeWhile { it != "synchronized" }
            if (opening.size == kinds.size || opening.firstOrNull() != "snapshot") return false
            val live = golden.subscriptions.single().drop(opening.size + 1)
            return live.none { RawJson.kind(it) == "snapshot" && !RawJson.isEnrichment(it) } && "snapshot-required" !in kinds
        }

        fun all(kind: String): List<PropertySession> = Golden.all(kind).filter(::usable).map(::PropertySession)
    }
}

/** One test per session and seed. The seed is in the name, so a failure can be repeated. */
internal fun seeded(sessions: List<PropertySession>, body: (PropertySession, Random) -> Unit): List<DynamicTest> =
    sessions.flatMap { session ->
        (1..SEEDS).map { seed ->
            DynamicTest.dynamicTest("${session.golden.name}, seed $seed") { body(session, Random(seed * 7919 + session.golden.name.hashCode())) }
        }
    }

private val SEEDS = Integer.getInteger("tern.seeds", 3)

internal fun assertUnchanged(before: Play.State, play: Play, what: String) = assertEquals(before, play.snapshot(), what)

/** Values that no server sends and a broken connection or a hostile peer might. None may change anything. */
internal object Malformed {
    fun of(value: String, random: Random): List<String> = listOf(
        "", " ", "null", "[]", "3", "\"event\"", "{", "{}", value.dropLast(1), value.take(value.length / 2), value + "}",
        """{"kind":7}""", """{"kind":"event"}""", """{"kind":"event","sequence":"9"}""", """{"kind":"snapshot","snapshotSequence":1}""",
        value.replaceFirst("\"kind\":", "\"kind\":["), "[".repeat(20_000), "{\"a\":".repeat(20_000),
    ) + List(3) { mutate(value, random) }

    /** Wrong JSON for sure: a structural character is gone. */
    private fun mutate(value: String, random: Random): String {
        val structural = value.indices.filter { value[it] in "{}[]" }
        val at = structural[random.nextInt(structural.size)]
        return value.removeRange(at, at + 1).let { if (parses(it)) value.dropLast(2) else it }
    }

    private fun parses(text: String) = runCatching { RawJson.parse(text) }.isSuccess
}
