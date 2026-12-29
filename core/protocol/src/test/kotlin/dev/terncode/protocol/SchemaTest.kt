package dev.terncode.protocol

import dev.terncode.protocol.decode.TypeFirstDecoder
import dev.terncode.protocol.json.JsonScan
import dev.terncode.protocol.json.JsonScanException
import dev.terncode.protocol.model.AppThread
import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Plan
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.ShellProject
import dev.terncode.protocol.model.ShellSnapshot
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.ThreadProjection
import dev.terncode.protocol.model.TimelineRow
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Our field names against T3's schemas (fixtures/golden/fields.json), and the scanner against a JSON tree. */
class SchemaTest {
    private val fields = Fixtures.golden("fields").jsonObject

    private fun names(key: String) = fields.getValue(key).jsonArray.map { it.jsonPrimitive.content }.toSet()

    private fun check(what: String, ours: SerialDescriptor, theirs: Set<String>) {
        val unknown = ours.elementNames.toSet() - theirs
        assertTrue(unknown.isEmpty()) { "$what has fields T3 does not: $unknown" }
    }

    @Test
    fun `every entity field exists in T3's schema`() {
        check("AppThread", AppThread.serializer().descriptor, names("thread"))
        check("Run", Run.serializer().descriptor, names("run"))
        check("Message", Message.serializer().descriptor, names("message"))
        check("RuntimeRequest", RuntimeRequest.serializer().descriptor, names("runtimeRequest"))
        check("Plan", Plan.serializer().descriptor, names("plan"))
        check("Subagent", Subagent.serializer().descriptor, names("subagent"))
        check("Checkpoint", Checkpoint.serializer().descriptor, names("checkpoint"))
        check("TimelineRow", TimelineRow.serializer().descriptor, names("row"))
        check("ThreadProjection", ThreadProjection.serializer().descriptor, names("projection"))
        check("ShellThread", ShellThread.serializer().descriptor, names("shellThread"))
        check("ShellProject", ShellProject.serializer().descriptor, names("shellProject"))
        check("ShellSnapshot", ShellSnapshot.serializer().descriptor, names("shellSnapshot"))
    }

    @Test
    fun `every item type is T3's and every item field exists there`() {
        val theirs = fields.getValue("items").jsonObject
        assertEquals(theirs.keys, TypeFirstDecoder.itemTypes.keys)
        for ((type, serializer) in TypeFirstDecoder.itemTypes) {
            assertEquals(type, serializer.descriptor.serialName)
            check(type, serializer.descriptor, theirs.getValue(type).jsonArray.map { it.jsonPrimitive.content }.toSet())
        }
    }

    @Test
    fun `the scanner finds the same members as a JSON tree in hostile text`() {
        val texts = listOf(
            """{"a":"one \" quote","b":1}""", """{"a":"brace } and ] in text","b":[{"c":"}"}]}""",
            """{"a":"ends with backslash \\","b":"x"}""", """{"a":"\\\"","b":{"c":"\\\\\""}}""", """{"a":"","b":[],"c":{},"d":null}""",
            """ { "a" : "\u0022" , "b" : -1.5e3 , "c" : [ 1 , "2" , { "x" : "]" } ] } """, """{"a":"three \" \" \" quotes {[","b":true}""",
        )
        for (text in texts) {
            val seen = LinkedHashMap<String, Any>()
            JsonScan.forEachField(text, 0) { ks, ke, vs, ve -> seen[text.substring(ks, ke)] = Json.parseToJsonElement(text.substring(vs, ve)); true }
            assertEquals(Json.parseToJsonElement(text).jsonObject.toMap(), seen.toMap(), text)
        }
    }

    @Test
    fun `cut text throws and never hangs`() {
        val text = """{"a":"x\"y","b":[{"c":"}"},2],"d":{"e":null}}"""
        for (n in 0 until text.length) {
            val cut = text.substring(0, n)
            assertThrows(JsonScanException::class.java, { JsonScan.walkFields(cut, 0) { _, _, vs -> JsonScan.endOfValue(cut, vs) } }, cut)
        }
    }
}
