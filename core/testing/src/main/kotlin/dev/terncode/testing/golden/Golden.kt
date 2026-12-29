package dev.terncode.testing.golden

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** One line of a golden file, see tools/oracle/gen/record.mjs for the format. */
sealed interface Step {
    /** [threadId] null means the shell. */
    class Subscribe(val threadId: String?) : Step

    class Value(val raw: String) : Step

    /** Arrives on the subscription before the newest one. */
    class Late(val raw: String) : Step

    class History(val page: String) : Step

    class Work(val anchor: String, val page: String) : Step

    class Check(val cursor: Long, val view: JsonObject, val line: Int) : Step
}

class Golden(val name: String, val steps: List<Step>) {
    val threadId: String? get() = (steps.first() as Step.Subscribe).threadId

    /** The last check: the state after the whole session. */
    val end: Step.Check get() = steps.last { it is Step.Check } as Step.Check

    /** The values of each subscription, in order. */
    val subscriptions: List<List<String>> by lazy {
        val out = ArrayList<MutableList<String>>()
        for (step in steps) when (step) {
            is Step.Subscribe -> out += ArrayList<String>()
            is Step.Value -> out.last() += step.raw
            else -> Unit
        }
        out
    }

    val hasHistory: Boolean get() = steps.any { it is Step.History || it is Step.Work }

    companion object {
        fun load(kind: String, name: String): Golden = parse("$kind/$name", Fixtures.text("core/$kind/$name.txt"))

        fun all(kind: String): List<Golden> = Fixtures.sessions(kind).map { load(kind, it) }

        private fun parse(name: String, text: String): Golden {
            val reader = Reader()
            text.lineSequence().forEachIndexed { index, line -> reader.line(line, index + 1) }
            return Golden(name, reader.steps)
        }
    }

    private class Reader {
        val steps = ArrayList<Step>()
        private var view = JsonObject(emptyMap())
        private var recording: Recording? = null
        private var next: Iterator<String> = emptyList<String>().iterator()

        fun line(line: String, number: Int) {
            if (line.isEmpty() || line.startsWith("#")) return
            val rest = line.drop(2)
            when (line[0]) {
                'S' -> subscribe(RawJson.parse(rest))
                'V' -> steps += Step.Value(rest.ifEmpty { next.next() })
                'L' -> steps += Step.Late(rest)
                'H' -> steps += Step.History(recording?.historyPages?.get(rest.toInt()) ?: rest)
                'W' -> rest.indexOf("\" ").let { steps += Step.Work(rest.substring(1, it), rest.substring(it + 2)) }
                'C' -> check(RawJson.parse(rest), number)
                else -> error("line $number: ${line.take(20)}")
            }
        }

        private fun subscribe(head: JsonObject) {
            steps += Step.Subscribe(head["threadId"]?.jsonPrimitive?.contentOrNull)
            val path = head["recording"]?.jsonPrimitive?.contentOrNull ?: return
            recording = Fixtures.recording(path).also {
                next = it.values(head.getValue("socket").jsonPrimitive.int, head.getValue("request").jsonPrimitive.content).iterator()
            }
        }

        private fun check(body: JsonObject, number: Int) {
            view = applyDelta(view, body.getValue("view").jsonObject)
            steps += Step.Check(body.getValue("cursor").jsonPrimitive.long, view, number)
        }

        private fun applyDelta(previous: JsonObject, delta: JsonObject): JsonObject {
            val out = LinkedHashMap<String, JsonElement>(previous)
            delta["-"]?.jsonArray?.forEach { out.remove(it.jsonPrimitive.content) }
            for ((key, value) in delta) if (key != "-") out[key] = if (value is JsonArray) expand(previous[key] as? JsonArray, value) else value
            return JsonObject(out)
        }

        /** "a-b" stands for that range of the array in the check before. Records are objects, so there is no ambiguity. */
        private fun expand(previous: JsonArray?, delta: JsonArray) = JsonArray(
            delta.flatMap { entry ->
                if (entry !is JsonPrimitive) return@flatMap listOf(entry)
                val (from, to) = entry.content.split('-').map(String::toInt)
                requireNotNull(previous).subList(from, to + 1)
            },
        )
    }
}
