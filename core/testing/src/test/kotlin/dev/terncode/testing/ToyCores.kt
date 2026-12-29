package dev.terncode.testing

import dev.terncode.testing.golden.RawJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Cores that are wrong on purpose. None of them reduces events. They need no Node, so every test run proves the suites can fail. */
internal enum class Toy {
    /** Shows nothing, ever. */
    Empty,

    /** Has no sequence guard: the cursor is whatever came last. */
    LastSequenceWins,

    /** Shows a snapshot at once and counts held values. */
    HoldsNothing,

    /** Takes every shell snapshot for the whole inbox. */
    EnrichmentReplaces;

    fun core(): CoreUnderTest = if (this == Empty) EmptyCore else ToyCore(this)
}

private object EmptyCore : CoreUnderTest {
    override fun thread(threadId: String): StreamUnderTest = EmptyStream

    override fun shell(): StreamUnderTest = EmptyStream

    private object EmptyStream : StreamUnderTest, WorkPagesUnderTest {
        override fun receive(value: String) = Unit

        override fun mergeHistoryPage(page: String) = Unit

        override fun mergeWorkPage(anchorItemId: String, page: String) = Unit

        override fun cursor() = 0L

        override fun view() = "{}"
    }
}

private class ToyCore(private val toy: Toy) : CoreUnderTest {
    private val states = HashMap<String, ToyState>()

    override fun thread(threadId: String): StreamUnderTest = states.getOrPut(threadId) { ToyState(toy, shell = false) }.also { it.open() }

    override fun shell(): StreamUnderTest = states.getOrPut("") { ToyState(toy, shell = true) }.also { it.open() }
}

/** The cursor, the number of the snapshot it has seen, and the thread ids of a shell. */
private class ToyState(private val toy: Toy, private val shell: Boolean) : StreamUnderTest, WorkPagesUnderTest {
    private var cursor = 0L
    private var live = false
    private var threads: List<JsonObject> = emptyList()
    private val held = ArrayList<String>()

    fun open() { live = shell || toy == Toy.HoldsNothing; held.clear() }

    override fun receive(value: String) {
        val kind = RawJson.kind(value)
        if (!live && kind != "synchronized") { held += value; return }
        if (kind == "synchronized") { live = true; held.forEach(::apply); held.clear() } else apply(value)
    }

    private fun apply(value: String) {
        val snapshot = RawJson.snapshotSequence(value)
        val sequence = RawJson.sequence(value)
        val enrichment = RawJson.isEnrichment(value) && toy != Toy.EnrichmentReplaces
        when {
            snapshot != null && !enrichment -> {
                cursor = snapshot
                threads = (RawJson.parse(value)["snapshot"]?.jsonObject?.get("threads") as? JsonArray).orEmpty().map { it.jsonObject }
            }
            sequence != null && (sequence > cursor || toy == Toy.LastSequenceWins) -> cursor = sequence
        }
    }

    override fun mergeHistoryPage(page: String) = Unit

    override fun mergeWorkPage(anchorItemId: String, page: String) = Unit

    override fun cursor() = cursor

    override fun view(): String {
        val ids = threads.map { JsonObject(mapOf("id" to JsonPrimitive(it.getValue("id").jsonPrimitive.content))) }
        return JsonObject(mapOf("sync" to JsonPrimitive(if (live) "live" else "synchronizing"), "threads" to JsonArray(ids.sortedBy { it.toString() }))).toString()
    }
}
