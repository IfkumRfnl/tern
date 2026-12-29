package dev.terncode.testing.golden

import java.math.BigDecimal
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Brings a view into the form of the goldens and finds the first differences. The rules are in VIEW.md. */
object Views {
    private val threeState: Set<String> by lazy {
        Json.parseToJsonElement(Fixtures.text("core/view.json")).jsonObject.getValue("threeState").jsonArray.map { it.jsonPrimitive.content }.toSet()
    }

    /** Leaves out empty values and shortens long strings, so a core may print either form. Key order must already be right. */
    fun normalize(view: String): JsonObject = shorten(prune(Json.parseToJsonElement(view))).jsonObject

    /** The keys of every object of [view], in the order printed. Null when all of them are sorted, else the first bad path. */
    fun firstUnsortedPath(view: String): String? = unsorted(Json.parseToJsonElement(view), "$")

    private fun unsorted(element: JsonElement, path: String): String? = when (element) {
        is JsonObject -> {
            val keys = element.keys.toList()
            val bad = (1 until keys.size).firstOrNull { keys[it - 1] > keys[it] }
            if (bad != null) "$path.${keys[bad]}" else element.entries.firstNotNullOfOrNull { (k, v) -> unsorted(v, "$path.$k") }
        }
        is JsonArray -> element.withIndex().firstNotNullOfOrNull { (i, v) -> unsorted(v, "$path[$i]") }
        else -> null
    }

    private fun prune(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { prune(it.value) }.filterNot { (key, value) -> isEmpty(key, value) })
        is JsonArray -> JsonArray(element.map(::prune))
        else -> element
    }

    private fun isEmpty(key: String, value: JsonElement): Boolean = when (value) {
        is JsonNull -> true
        is JsonObject -> value.isEmpty()
        is JsonArray -> value.isEmpty()
        is JsonPrimitive -> if (value.isString) value.content.isEmpty() else value.booleanOrNull == false && key !in threeState
    }

    private fun shorten(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { shorten(it.value) })
        is JsonArray -> JsonArray(element.map(::shorten))
        is JsonPrimitive -> if (element.isString && element.content.length > LONG) JsonPrimitive(digest(element.content)) else element
    }

    private fun digest(text: String): String {
        val cut = if (text[PREFIX - 1].isHighSurrogate()) PREFIX - 1 else PREFIX
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        return "${text.take(cut)}…${text.length}#${hash.take(16)}"
    }

    /** Where [actual] differs from [expected], at most [limit] places. */
    fun differences(expected: JsonElement, actual: JsonElement, limit: Int = 12): List<String> =
        ArrayList<String>().also { compare(expected, actual, "$", it, limit) }

    private fun compare(expected: JsonElement?, actual: JsonElement?, path: String, out: MutableList<String>, limit: Int) {
        if (out.size >= limit || same(expected, actual)) return
        when {
            expected is JsonObject && actual is JsonObject ->
                (expected.keys + actual.keys).sorted().forEach { compare(expected[it], actual[it], "$path.$it", out, limit) }
            expected is JsonArray && actual is JsonArray -> {
                if (expected.size != actual.size) out += "$path: expected ${expected.size} elements ${ids(expected)}, got ${actual.size} ${ids(actual)}"
                for (i in 0 until minOf(expected.size, actual.size)) compare(expected[i], actual[i], "$path[$i]", out, limit)
            }
            else -> out += "$path: expected ${brief(expected)}, got ${brief(actual)}"
        }
    }

    private fun same(a: JsonElement?, b: JsonElement?): Boolean {
        if (a is JsonPrimitive && b is JsonPrimitive && !a.isString && !b.isString) {
            val x = a.content.toBigDecimalOrNull()
            val y = b.content.toBigDecimalOrNull()
            if (x != null && y != null) return sameNumber(x, y)
        }
        return a == b
    }

    private fun sameNumber(x: BigDecimal, y: BigDecimal) = x.compareTo(y) == 0 || x.toDouble() == y.toDouble()

    private fun ids(list: JsonArray): List<String> = list.map { e ->
        val o = e as? JsonObject
        (o?.get("id") ?: o?.get("sourceItemId"))?.jsonPrimitive?.content ?: brief(e)
    }.takeLast(8)

    private fun brief(element: JsonElement?): String = element?.toString()?.let { if (it.length > 200) it.take(200) + "…" else it } ?: "nothing"

    private const val LONG = 160
    private const val PREFIX = 48
}
