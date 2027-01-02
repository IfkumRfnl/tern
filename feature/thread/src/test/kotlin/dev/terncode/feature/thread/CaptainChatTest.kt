package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.CaptainChat
import dev.terncode.feature.thread.model.millis
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.CaptainCounts
import dev.terncode.protocol.model.TurnItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** T3's captain.ts (isShownByCaptain, captainStatus) at 74f824eee; the items are shaped like those of its server. */
class CaptainChatTest {
    private val since = millis("2027-01-02T08:00:00.000Z")!!

    private fun item(id: String, type: String, more: String, minute: Int = 5): TurnItem =
        DirectDecoder.turnItem("""{"type":"$type","id":"$id","threadId":"t","runId":"r","status":"completed","startedAt":"2027-01-02T08:0$minute:00.000Z","updatedAt":"2027-01-02T08:0$minute:00.000Z",$more}""")!!

    private fun user(id: String, by: String = "user", more: String = "") = item(id, "user_message", """"messageId":"$id","text":"Ship it","createdBy":"$by"$more""")
    private fun says(id: String) = item(id, "dynamic_tool", """"toolName":"t3-code.message_user","input":{"message":"On it"},"output":{"sentMessage":"On it"}""")
    private fun delegates(id: String) = item(id, "dynamic_tool", """"toolName":"t3-code.delegate_task","input":{"task":"Build"},"output":{"taskId":"x"}""")
    private fun writes(id: String, minute: Int = 5) = item(id, "assistant_message", """"messageId":"$id","text":"Private"""", minute)

    @Test
    fun `only the conversation is shown, and all of what was there before`() {
        val early = DirectDecoder.turnItem("""{"type":"assistant_message","id":"before","threadId":"t","messageId":"b","text":"Hello","startedAt":"2027-01-02T07:59:00.000Z"}""")!!
        val role = item("turn-item:captain-role:c", "system_notice", """"message":"Became a captain"""")
        val said = item("turn-item:captain-said:m", "system_notice", """"message":"You wrote to Build","captainThread":{"threadId":"w"}""")
        val all = listOf(early, role, user("ask"), says("reply"), delegates("work"), writes("private"), said, user("report", by = "agent"))
        assertEquals(listOf("before", "turn-item:captain-role:c", "ask", "reply"), all.filter { CaptainChat.shows(it, since, emptyList()) }.map { it.id })
    }

    @Test
    fun `the line says what the captain does, that it left without an answer, or how its threads stand`() {
        fun label(items: List<TurnItem>, counts: CaptainCounts = CaptainCounts()) = CaptainChat.line(items, since, emptyList(), counts)?.label
        assertEquals("The captain stopped without answering.", label(listOf(user("ask"), writes("private"))))
        // A schedule writes in the user's name, and nobody waits for an answer.
        assertNull(label(listOf(user("ask"), says("reply"), user("nightly", more = ""","scheduledTaskId":"s""""))))
        assertEquals("1 thread needs you · 2 working", label(listOf(user("ask"), says("reply")), CaptainCounts(needsYou = 1, working = 2)))
        assertEquals("Starting a thread", CaptainChat.activity(listOf(user("ask"), says("reply"), delegates("work"))))
        assertNull(CaptainChat.activity(listOf(user("ask"), says("reply"))))
    }
}
