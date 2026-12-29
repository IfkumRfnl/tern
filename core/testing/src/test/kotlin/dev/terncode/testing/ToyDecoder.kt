package dev.terncode.testing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Not a core: it counts and hashes values, and reads JSON as carefully or carelessly as [fault] says. */
internal class ToyDecoderCore(private val fault: Fault? = null) : CoreUnderTest {
    enum class Fault { OverflowsStack, RoundsSequences, WrapsSequences, TakesTextSequences, LosesShell, FailsWhenLookedAt, KeepsUnknownFields, HalfApplied }

    private val states = HashMap<String, State>()

    override fun thread(threadId: String): StreamUnderTest = states.getOrPut(threadId) { State() }.subscribe()

    override fun shell(): StreamUnderTest = states.getOrPut("") { State() }.subscribe()

    private inner class State {
        var cursor = 0L
        var hash = 0L
        var rows: List<String> = emptyList()
        var hasBadScalar = false
        private var newest = 0

        fun subscribe(): StreamUnderTest = Stream(this, ++newest)

        fun isNewest(stream: Int) = stream == newest

        fun apply(text: String) {
            if (fault == Fault.OverflowsStack) depth(text, 0)
            if (fault == Fault.FailsWhenLookedAt && "\"zzUnknown\":tru" in text) hasBadScalar = true
            val value = Json.parseToJsonElement(text) as? JsonObject ?: return
            val body = value["snapshot"] as? JsonObject ?: value
            when (text(value["kind"])) {
                "snapshot" -> snapshot(value, body)
                "synchronized" -> Unit
                else -> sequence(value["sequence"])?.takeIf { it > cursor }?.let { cursor = it; add(value) }
            }
        }

        private fun snapshot(value: JsonObject, body: JsonObject) {
            if (value["resolvedRepositoryIdentityRoots"] != null) return
            if (fault == Fault.HalfApplied) hash = 0
            val sequence = sequence(body["snapshotSequence"]) ?: return
            val all = (body["threads"] as? JsonArray).orEmpty().map { (it as? JsonObject)?.get("id")?.let(::text) }
            if (fault == Fault.LosesShell && null in all) return
            cursor = sequence
            hash = 0
            hasBadScalar = false
            rows = all.filterNotNull()
            add(value)
        }

        private fun add(value: JsonObject) {
            hash = hash * 31 + (if (fault == Fault.KeepsUnknownFields) value.toString() else known(value).toString()).hashCode()
        }
    }

    private inner class Stream(private val state: State, private val id: Int) : StreamUnderTest {
        override fun receive(value: String) { if (state.isNewest(id)) state.apply(value) }

        override fun mergeHistoryPage(page: String) = Unit

        override fun cursor() = state.cursor

        override fun view(): String {
            check(!state.hasBadScalar) { "a raw value that is no JSON" }
            return JsonObject(mapOf("hash" to JsonPrimitive(state.hash), "threads" to JsonArray(state.rows.sorted().map { JsonObject(mapOf("id" to JsonPrimitive(it))) }))).toString()
        }
    }

    private fun text(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun sequence(element: JsonElement?): Long? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive.isString && fault != Fault.TakesTextSequences) return null
        return when (fault) {
            Fault.RoundsSequences -> primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
            Fault.WrapsSequences -> primitive.content.toBigIntegerOrNull()?.toLong()?.let { it and Long.MAX_VALUE }
            else -> primitive.content.takeIf { text -> text.all { it in '0'..'9' } }?.toLongOrNull()?.takeIf { it <= MAX_SAFE }
        }
    }

    /** A careless reader goes down one call per bracket. */
    private fun depth(text: String, at: Int): Int {
        var i = at
        while (i < text.length) when (text[i++]) {
            '[', '{' -> i = depth(text, i)
            ']', '}' -> return i
        }
        return i
    }

    /** Only the top and one part below it are cleaned: that is where the suite puts unknown fields. */
    private fun known(value: JsonObject): JsonObject = JsonObject(value.filterKeys { it != "zzUnknown" }.mapValues { (_, part) -> clean(part, 3) })

    private fun clean(part: JsonElement, levels: Int): JsonElement =
        if (part is JsonObject && levels > 0) JsonObject(part.filterKeys { it != "zzUnknown" }.mapValues { clean(it.value, levels - 1) }) else part

    private companion object {
        const val MAX_SAFE = 9_007_199_254_740_991L
    }
}
