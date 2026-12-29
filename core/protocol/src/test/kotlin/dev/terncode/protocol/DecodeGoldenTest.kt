package dev.terncode.protocol

import dev.terncode.protocol.decode.SealedUnionDecoder
import dev.terncode.protocol.decode.ThreadDecoder
import dev.terncode.protocol.decode.TypeFirstDecoder
import dev.terncode.protocol.model.AppThread
import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.EventPayload
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Plan
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.ThreadSnapshot
import dev.terncode.protocol.model.ThreadStreamItem
import dev.terncode.protocol.model.TurnItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Both decoders against what T3's own codec makes of the same recorded items (fixtures/golden, tools/oracle). */
class DecodeGoldenTest {
    private val sessions = listOf("stream-tools", "approval", "question", "failed", "interrupt", "queue-steer", "fork", "rollback", "paging", "reopen")

    @Test
    fun `sealed union decoder agrees with T3`() = sessions.forEach { compare(it, SealedUnionDecoder) }

    @Test
    fun `type first decoder agrees with T3`() = sessions.forEach { compare(it, TypeFirstDecoder) }

    private fun compare(session: String, decoder: ThreadDecoder) {
        val golden = Fixtures.golden("$session.items").jsonArray
        val recorded = Fixtures.values(session, Fixtures.THREAD)
        assertEquals(golden.size, recorded.size)
        for ((sub, values) in recorded.withIndex()) {
            val expected = golden[sub].jsonObject.getValue("items").jsonArray
            assertEquals(expected.size, values.size)
            values.forEachIndexed { i, text -> item("$session/$sub/$i", decoder.decode(text), expected[i].jsonObject) }
        }
    }

    private fun item(where: String, ours: ThreadStreamItem, theirs: JsonObject) {
        when (ours) {
            is ThreadStreamItem.Synchronized -> assertEquals("synchronized", theirs.str("kind"), where)
            is ThreadStreamItem.Snapshot -> same(where, JSON.encodeToJsonElement(ThreadSnapshot.serializer(), ours.snapshot), theirs)
            is ThreadStreamItem.Event -> event(where, ours, theirs)
            is ThreadStreamItem.Unknown -> throw AssertionError("$where: unknown kind ${ours.kind}")
        }
    }

    private fun event(where: String, ours: ThreadStreamItem.Event, theirs: JsonObject) {
        assertEquals(theirs.str("sequence"), ours.sequence.toString(), where)
        val event = theirs.getValue("event").jsonObject
        assertEquals(event.str("type"), ours.type, where)
        val payload = encode(ours.payload)
        if (payload == null) assertTrue(ours.type in NOT_MODELLED) { "$where: ${ours.type} was not decoded" }
        else same("$where ${ours.type}", payload, event.getValue("payload"))
    }

    private fun encode(payload: EventPayload): JsonElement? = when (payload) {
        is EventPayload.OfThread -> JSON.encodeToJsonElement(AppThread.serializer(), payload.thread)
        is EventPayload.OfRun -> JSON.encodeToJsonElement(Run.serializer(), payload.run)
        is EventPayload.OfMessage -> JSON.encodeToJsonElement(Message.serializer(), payload.message)
        is EventPayload.OfItem -> JSON.encodeToJsonElement(TurnItem.serializer(), payload.item)
        is EventPayload.OfRequest -> JSON.encodeToJsonElement(RuntimeRequest.serializer(), payload.request)
        is EventPayload.OfPlan -> JSON.encodeToJsonElement(Plan.serializer(), payload.plan)
        is EventPayload.OfSubagent -> JSON.encodeToJsonElement(Subagent.serializer(), payload.subagent)
        is EventPayload.OfCheckpoint -> JSON.encodeToJsonElement(Checkpoint.serializer(), payload.checkpoint)
        else -> null
    }

    private fun same(where: String, ours: JsonElement, theirs: JsonElement) {
        val found = differences(ours, theirs)
        assertTrue(found.isEmpty()) { "$where\n${found.take(10).joinToString("\n")}" }
    }

    @Test
    fun `the paged window was restored to real ids and its deferred work kept`() {
        val values = Fixtures.values("paging", Fixtures.THREAD).last()
        val snapshot = (TypeFirstDecoder.decode(values.first()) as ThreadStreamItem.Snapshot).snapshot
        val raw = Json.parseToJsonElement(values.first()).jsonObject
        assertEquals(raw.getValue("projection").jsonObject.getValue("visibleTurnItems").jsonArray.size, snapshot.projection.visibleTurnItems.size)
        assertEquals(true, snapshot.hasMoreHistory)
        assertEquals((raw["historyCursor"] as JsonPrimitive).content, snapshot.historyCursor)
        assertEquals(listOf(168), snapshot.projection.visibleTurnItems.mapNotNull { it.item.deferredWork?.itemCount })
    }

    private companion object {
        val JSON = Json { encodeDefaults = true }

        /** Entity kinds the app does not read. Listed so that a decoder which drops something else fails. */
        val NOT_MODELLED = setOf(
            "provider-thread.updated", "run-attempt.created", "run-attempt.updated", "node.updated", "checkpoint-scope.created",
            "provider-session.attached", "provider-session.updated", "provider-session.detached", "provider-turn.updated",
            "checkpoint.rollback-requested", "context-transfer.updated",
        )
    }
}
