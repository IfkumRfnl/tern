package dev.terncode.protocol

import dev.terncode.protocol.decode.SealedUnionDecoder
import dev.terncode.protocol.decode.direct.DecodeException
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.decode.direct.Keys
import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The hand-written readers against the generated serializers, which DecodeGoldenTest checks against T3's own codec. */
class DirectDecoderTest {
    private val json = Json { encodeDefaults = true }

    @Test
    fun `key numbers and names are in the same order`() {
        for (name in Keys.NAMES) assertEquals(Keys.NAMES.indexOf(name), Keys.find("\"$name\"", 1, name.length + 1, name.hashCode()), name)
        assertEquals(Keys.UNKNOWN, Keys.find("idx", 0, 3, "idx".hashCode()))
        for (field in Keys::class.java.declaredFields.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == Int::class.java && it.name !in setOf("UNKNOWN", "SLOTS") }) {
            assertEquals(Keys.NAMES[field.getInt(null)].replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").uppercase(), field.name)
        }
    }

    @Test
    fun `every recorded thread value reads the same`() {
        var count = 0
        for (session in Fixtures.sessions()) for (text in Fixtures.values(session, Fixtures.THREAD).flatten()) {
            compare(session, text)
            count++
        }
        assertTrue(count > 500) { "only $count values" }
    }

    @Test
    fun `the large fixture reads the same`() = compare("1 MiB", Fixtures.file("threads/snapshot-1mib.json").readText())

    private fun compare(where: String, text: String) {
        when (val ours = DirectDecoder.threadItem(text)) {
            is ThreadStreamItem.Snapshot -> assertEquals(snapshotOf((SealedUnionDecoder.decode(text) as ThreadStreamItem.Snapshot).snapshot), snapshotOf(ours.snapshot), where)
            is ThreadStreamItem.Event -> event(where, ours, Json.parseToJsonElement(text).jsonObject)
            is ThreadStreamItem.Synchronized -> assertEquals(ThreadStreamItem.Synchronized, SealedUnionDecoder.decode(text))
            is ThreadStreamItem.Unknown -> throw AssertionError("$where: ${ours.kind}")
        }
    }

    /** Plans are not read by the app's decoder. */
    private fun snapshotOf(s: ThreadSnapshot): JsonElement {
        val tree = json.encodeToJsonElement(ThreadSnapshot.serializer(), s).jsonObject
        return JsonObject(tree + ("projection" to JsonObject(tree.getValue("projection").jsonObject - "plans")))
    }

    private fun event(where: String, ours: ThreadStreamItem.Event, theirs: JsonObject) {
        val event = theirs.getValue("event").jsonObject
        assertEquals(theirs.str("sequence"), ours.sequence.toString(), where)
        assertEquals(listOf(event.str("type"), event.str("threadId"), event.str("occurredAt")), listOf(ours.type, ours.threadId, ours.occurredAt))
        val payload = event.getValue("payload")
        when (val p = ours.payload) {
            is EventPayload.OfThread -> same(where, AppThread.serializer(), p.thread, payload)
            is EventPayload.OfRun -> same(where, Run.serializer(), p.run, payload)
            is EventPayload.OfMessage -> same(where, Message.serializer(), p.message, payload)
            is EventPayload.OfItem -> assertEquals(json.encodeToJsonElement(TurnItem.serializer(), ProtocolJson.turnItems.decodeFromJsonElement(TurnItem.serializer(), payload)), json.encodeToJsonElement(TurnItem.serializer(), p.item), where)
            is EventPayload.OfRequest -> same(where, RuntimeRequest.serializer(), p.request, payload)
            is EventPayload.OfSubagent -> same(where, Subagent.serializer(), p.subagent, payload)
            is EventPayload.OfCheckpoint -> same(where, Checkpoint.serializer(), p.checkpoint, payload)
            is EventPayload.OfAttempt -> same(where, RunAttempt.serializer(), p.attempt, payload)
            is EventPayload.OfNode -> same(where, ExecutionNode.serializer(), p.node, payload)
            is EventPayload.OfProviderSession -> same(where, ProviderSession.serializer(), p.session, payload)
            is EventPayload.OfProviderThread -> same(where, ProviderThread.serializer(), p.thread, payload)
            is EventPayload.OfProviderTurn -> same(where, ProviderTurn.serializer(), p.turn, payload)
            is EventPayload.OfCheckpointScope -> same(where, CheckpointScope.serializer(), p.scope, payload)
            is EventPayload.OfContextTransfer -> same(where, ContextTransfer.serializer(), p.transfer, payload)
            is EventPayload.SessionDetached -> assertEquals(payload.jsonObject.str("providerSessionId"), p.sessionId)
            is EventPayload.Visit -> assertEquals(payload.jsonObject.str("lastVisitedAt"), p.lastVisitedAt)
            else -> assertTrue(p == EventPayload.Activity) { "$where: ${ours.type} was not read" }
        }
    }

    private fun <T> same(where: String, serializer: KSerializer<T>, ours: T, theirs: JsonElement) =
        assertEquals(json.encodeToJsonElement(serializer, ProtocolJson.plain.decodeFromJsonElement(serializer, theirs)), json.encodeToJsonElement(serializer, ours), where)

    @Test
    fun `recorded shell values read the same`() {
        for (session in listOf("shell", "resume-small", "resume-large", "reopen")) for (text in Fixtures.values(session, Fixtures.SHELL).flatten()) {
            val ours = DirectDecoder.shellItem(text)
            val theirs = ProtocolJson.shellItem(text)
            assertEquals(theirs::class, ours::class)
            when (ours) {
                is ShellSnapshotItem -> {
                    theirs as ShellSnapshotItem
                    assertEquals(theirs.resolvedRepositoryIdentityRoots, ours.resolvedRepositoryIdentityRoots)
                    val both = listOf(ours, theirs).map { (json.encodeToJsonElement(ShellSnapshot.serializer(), it.snapshot).jsonObject - "archivedThreads").toString() }
                    assertEquals(both[1], both[0])
                }
                is ShellThreadUpdated -> {
                    assertEquals(json.encodeToJsonElement(ShellThread.serializer(), (theirs as ShellThreadUpdated).thread), json.encodeToJsonElement(ShellThread.serializer(), ours.thread))
                    assertTrue(ours.thread.sameContent((DirectDecoder.shellItem(text) as ShellThreadUpdated).thread))
                }
                else -> Unit
            }
        }
    }

    @Test
    fun `cut or damaged text is refused, whatever is cut`() {
        val texts = Fixtures.values("stream-tools", Fixtures.THREAD).first().filter { it.length < 3_000 }.distinctBy { it.take(200) }.take(12)
        for (text in texts) {
            for (n in 0 until text.length) assertThrows(DecodeException::class.java, { DirectDecoder.threadItem(text.substring(0, n)) }, text.substring(0, n))
            for (i in text.indices.filter { text[it] in "{}[]" }) {
                val broken = text.removeRange(i, i + 1)
                if (runCatching { Json.parseToJsonElement(broken) }.isFailure) assertThrows(DecodeException::class.java, { DirectDecoder.threadItem(broken) }, "without the character at $i of $text")
            }
        }
    }

    @Test
    fun `an unknown type of item is nothing, an unknown event or kind too`() {
        assertEquals(EventPayload.Other, (DirectDecoder.threadItem("""{"kind":"event","sequence":3,"event":{"type":"cosmic.ray"}}""") as ThreadStreamItem.Event).payload)
        val item = """{"kind":"event","sequence":3,"event":{"type":"turn-item.updated","payload":{"type":"telepathy","id":"x","deep":[{"a":"]"}]}}}"""
        assertEquals(EventPayload.Other, (DirectDecoder.threadItem(item) as ThreadStreamItem.Event).payload)
        assertEquals("tern-future", (DirectDecoder.threadItem("""{"kind":"tern-future","x":[1]}""") as ThreadStreamItem.Unknown).kind)
        assertThrows(DecodeException::class.java) { DirectDecoder.threadItem("""{"kind":"event","sequence":3,"event":{"type":"run.updated"}}""") }
        assertThrows(DecodeException::class.java) { DirectDecoder.threadItem("""{"kind":"event","sequence":3,"event":{"type":"run.updated","payload":{"status":"running"}}}""") }
        assertNull(DirectDecoder.shellSnapshot("""{"resumable":true}"""))
    }

    @Test
    fun `escapes and id tables`() {
        val text = """{"kind":"event","sequence":1,"event":{"type":"message.updated","payload":{"id":"m\n1","text":"a\\\"\u00e9\ud83c\udf0a\/\b\f\r\t{}","x":"\\","role":"user"}}}"""
        val message = ((DirectDecoder.threadItem(text) as ThreadStreamItem.Event).payload as EventPayload.OfMessage).message
        assertEquals("m\n1", message.id)
        assertEquals("a\\\"é🌊/\b\u000C\r\t{}", message.text)
        val page = """{"snapshotSequence":1,"items":[{"position":0,"visibility":"local","sourceThreadId":1,"sourceItemId":0,"item":{"id":0,"threadId":1,"type":"reasoning","text":"t","title":"\\"}}],"nextCursor":null,"hasMoreHistory":true,"ids":["a\"b","t"]}"""
        val row = DirectDecoder.historyPage(page).items.single()
        assertEquals(listOf("a\"b", "t", "a\"b", "\\"), listOf(row.sourceItemId, row.sourceThreadId, row.item.id, row.item.title))
        assertThrows(DecodeException::class.java) { DirectDecoder.historyPage(page.replace("\"sourceItemId\":0", "\"sourceItemId\":9")) }
    }
}
