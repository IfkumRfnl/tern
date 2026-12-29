package dev.terncode.protocol

import dev.terncode.protocol.decode.SealedUnionDecoder
import dev.terncode.protocol.decode.ThreadDecoder
import dev.terncode.protocol.decode.TypeFirstDecoder
import dev.terncode.protocol.model.ThreadSnapshot
import dev.terncode.protocol.model.ThreadStreamItem
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** JVM timings of the 1 MiB fixture, written to build/decode-timing.json. Not a gate: the gate is on the phone. */
class DecodeTimingTest {
    private val text = Fixtures.file("threads/snapshot-1mib.json").readText()

    private fun decode(decoder: ThreadDecoder) = (decoder.decode(text) as ThreadStreamItem.Snapshot).snapshot

    @Test
    fun `both decoders read the 1 MiB fixture the same way`() {
        val json = Json { encodeDefaults = true }
        val a = json.encodeToString(ThreadSnapshot.serializer(), decode(SealedUnionDecoder))
        val b = json.encodeToString(ThreadSnapshot.serializer(), decode(TypeFirstDecoder))
        assertEquals(a, b)
        assertEquals(500, decode(TypeFirstDecoder).projection.visibleTurnItems.size)
    }

    @Test
    fun timings() {
        val results = LinkedHashMap<String, JsonObject>()
        for ((name, decoder) in listOf("sealed" to SealedUnionDecoder, "typeFirst" to TypeFirstDecoder)) results[name] = measure { decode(decoder) }
        results["treeOnly"] = measure { Json.parseToJsonElement(text) }
        val report = JsonObject(results + ("bytes" to JsonPrimitive(text.toByteArray().size)))
        println("TC_EVIDENCE decode $report")
        File("build").mkdirs()
        File("build/decode-timing.json").writeText(report.toString())
    }

    private fun measure(block: () -> Any): JsonObject {
        val all = LongArray(200) { val start = System.nanoTime(); sink = block(); System.nanoTime() - start }
        fun ms(nanos: Long) = JsonPrimitive(Math.round(nanos / 10_000.0) / 100.0)
        val warm = all.copyOfRange(100, 200).apply { sort() }
        return JsonObject(mapOf("first" to ms(all[0]), "tenth" to ms(all[9]), "warmP50" to ms(warm[50]), "warmP90" to ms(warm[90])))
    }

    private companion object { @Volatile var sink: Any? = null }
}
