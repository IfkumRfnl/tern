package dev.terncode.protocol

import dev.terncode.protocol.decode.SealedUnionDecoder
import dev.terncode.protocol.decode.TypeFirstDecoder
import dev.terncode.protocol.json.IdTable
import dev.terncode.protocol.json.IdTableException
import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.EventPayload
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.ShellSnapshotItem
import dev.terncode.protocol.model.ShellSnapshotRequired
import dev.terncode.protocol.model.ShellSynchronized
import dev.terncode.protocol.model.ShellThreadRemoved
import dev.terncode.protocol.model.ShellThreadUpdated
import dev.terncode.protocol.model.ShellUnknown
import dev.terncode.protocol.model.ThreadSnapshot
import dev.terncode.protocol.model.ThreadStreamItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToleranceTest {
    private val decoders = listOf(SealedUnionDecoder, TypeFirstDecoder)
    private val recorded = Fixtures.values("stream-tools", Fixtures.THREAD).first()
    private val paged = Fixtures.values("paging", Fixtures.THREAD).last().first()

    private fun snapshots(text: String): List<ThreadSnapshot> = decoders.map { (it.decode(text) as ThreadStreamItem.Snapshot).snapshot }

    @Test
    fun `an unknown item type is skipped and the rest stays`() {
        val before = snapshots(paged)
        val after = snapshots(paged.replaceFirst(""""type":"assistant_message"""", """"type":"tern_future_item""""))
        for (i in decoders.indices) assertEquals(before[i].projection.visibleTurnItems.size - 1, after[i].projection.visibleTurnItems.size)
    }

    @Test
    fun `unknown enum values and unknown keys are accepted`() {
        val text = paged.replaceFirst(""""status":"completed","title"""", """"status":"tern_future_status","future":{"a":[1,{"b":"}"}]},"title"""")
        assertTrue(text != paged)
        for (s in snapshots(text)) assertEquals(1, s.projection.visibleTurnItems.count { it.item.status == ItemStatus.Unknown })
    }

    @Test
    fun `unknown event types and unknown item types in events advance the cursor`() {
        val event = recorded.first { """"type":"turn-item.updated"""" in it }
        val variants = listOf(event.replace("turn-item.updated", "tern.future-event"), event.replace(""""type":"user_message"""", """"type":"tern_future_item""""))
        for (text in variants) for (d in decoders) {
            val item = d.decode(text) as ThreadStreamItem.Event
            assertEquals(Json.parseToJsonElement(event).jsonObject.str("sequence"), item.sequence.toString())
            assertEquals(EventPayload.Other, item.payload)
        }
    }

    @Test
    fun `an unknown stream kind is reported, not thrown`() {
        for (d in decoders) assertEquals("tern-future", (d.decode("""{"kind":"tern-future","x":1}""") as ThreadStreamItem.Unknown).kind)
    }

    @Test
    fun `the type key may come first or last`() {
        val event = recorded.first { """"type":"turn-item.updated"""" in it && """"type":"reasoning"""" in it }
        val tree = Json.parseToJsonElement(event).jsonObject
        val payload = tree.getValue("event").jsonObject.getValue("payload").jsonObject
        for (order in listOf(listOf("type") + (payload.keys - "type"), (payload.keys - "type") + "type")) {
            val moved = order.joinToString(",", "{", "}") { "\"$it\":${payload[it]}" }
            val text = event.replace(payload.toString(), moved)
            assertTrue(moved in text)
            for (d in decoders) assertTrue((d.decode(text) as ThreadStreamItem.Event).payload is EventPayload.OfItem)
        }
    }

    @Test
    fun `an id that was not interned falls back to the tree`() {
        val table = checkNotNull(IdTable.read(ProtocolJson.plain, paged))
        val text = paged.replaceFirst(Regex(""""messages":\[\{"createdBy":"user","creationSource":"mobile","id":\d+"""),
            """"messages":[{"createdBy":"user","creationSource":"mobile","id":"plain-id"""")
        assertTrue(text != paged)
        for (s in snapshots(text)) {
            assertEquals("plain-id", s.projection.messages.first().id)
            assertTrue(s.projection.runs.first().id in table)
        }
    }

    @Test
    fun `an index outside the table is refused`() {
        val text = paged.replaceFirst(Regex(""""runs":\[\{"id":\d+"""), """"runs":[{"id":999999""")
        for (d in decoders) assertThrows(IdTableException::class.java) { d.decode(text) }
    }

    @Test
    fun `the table is found from the tail and matches the tree`() {
        val ids = Json.parseToJsonElement(paged).jsonObject.getValue("ids").jsonArray.map { it.toString().trim('"') }
        assertEquals(ids, IdTable.read(ProtocolJson.plain, paged)!!.toList())
        assertEquals(null, IdTable.read(ProtocolJson.plain, """{"a":{"ids":["x"]},"b":1}"""))
        assertEquals(null, IdTable.read(ProtocolJson.plain, recorded.last { "\"event\"" in it }))
    }

    @Test
    fun `recorded shell items decode to the kinds and rows a JSON tree sees`() {
        val values = Fixtures.values("shell", Fixtures.SHELL).flatten()
        for (text in values) {
            val tree = Json.parseToJsonElement(text).jsonObject
            val item = ProtocolJson.shellItem(text)
            when (tree.str("kind")) {
                "snapshot" -> {
                    item as ShellSnapshotItem
                    val rows = tree.getValue("snapshot").jsonObject.getValue("threads").jsonArray
                    assertEquals(rows.map { it.jsonObject.str("id") to it.jsonObject.str("status") }, item.snapshot.threads.map { it.id to it.status.wire })
                    assertEquals("resolvedRepositoryIdentityRoots" in tree, item.isEnrichment)
                }
                "thread.updated" -> assertEquals(tree.getValue("thread").jsonObject.str("updatedAt"), (item as ShellThreadUpdated).thread.updatedAt)
                "thread.removed" -> assertEquals(tree.str("threadId"), (item as ShellThreadRemoved).threadId)
                "synchronized" -> assertTrue(item is ShellSynchronized)
                else -> throw AssertionError("kind ${tree.str("kind")}")
            }
        }
        // The server always follows the snapshot with an enrichment whose thread list is empty.
        val snapshots = values.map(ProtocolJson::shellItem).filterIsInstance<ShellSnapshotItem>()
        assertEquals(listOf(false, true), snapshots.map { it.isEnrichment })
        assertTrue(snapshots[0].snapshot.threads.isNotEmpty() && snapshots[1].snapshot.threads.isEmpty())
    }

    @Test
    fun `unknown shell kinds and snapshot-required`() {
        assertEquals(ShellSnapshotRequired, ProtocolJson.shellItem("""{"kind":"snapshot-required"}"""))
        assertEquals(7L, (ProtocolJson.shellItem("""{"kind":"tern.future","sequence":7,"x":{}}""") as ShellUnknown).sequence)
    }
}
