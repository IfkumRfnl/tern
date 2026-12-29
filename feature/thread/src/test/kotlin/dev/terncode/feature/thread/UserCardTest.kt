// The guest case is ported from T3 Code packages/client-runtime/src/userMessage.test.ts at 2fe9f932, MIT, see NOTICE.
package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.protocol.model.CompactionItem
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.AttachmentsBlock
import dev.terncode.feature.thread.model.Dividers
import dev.terncode.feature.thread.model.NoteBlock
import dev.terncode.feature.thread.model.NoteMark
import dev.terncode.feature.thread.model.SenderBlock
import dev.terncode.feature.thread.model.SenderMark
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.model.UserCard
import dev.terncode.feature.thread.model.UserSays
import dev.terncode.protocol.model.UserMessageItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Whose a message of the user's side is, what stands above it, and the rows of compactions. */
class UserCardTest {
    private val all = listOf(dev.terncode.feature.thread.view.ViewChange.EVERYTHING)

    private fun item(text: String, vararg more: Pair<String, Any?>) = Make.user("1", text, *more).item as UserMessageItem
    private fun says(text: String, vararg more: Pair<String, Any?>) = UserSays.of(item(text, *more))

    @Test
    fun `a guest's own words and name show, not the text the agent reads`() {
        val guest = mapOf("guest" to mapOf("guestMessageId" to "guest-message:one", "name" to "Sam", "text" to "Why?"))
        val s = says("Message from guest Sam, sent by the owner:\n\nWhy?", "context" to guest)
        assertEquals(UserSays.From.Guest, s.from)
        assertEquals("Why?", s.text)
        assertEquals("Sam · Guest", (UserCard.head("k", s) as TextBlock).text.text)
    }

    @Test
    fun `an automation's prompt folds behind its line`() {
        val s = says("Nightly triage\n\nLook at the new issues.", "scheduledTaskId" to "task-1")
        assertEquals(UserSays.From.Automation, s.from)
        val closed = UserCard.blocks("k", s, emptyList(), emptyList()).single() as SenderBlock
        assertEquals(listOf("Automation", "Nightly triage"), listOf(closed.name, closed.line))
        val open = UserCard.blocks("k", s, emptyList(), emptyList(), open = true)
        assertTrue((open[0] as SenderBlock).open && open.size > 2)
    }

    @Test
    fun `another agent's message names its thread, T3 Code's says it sent it`() {
        val agent = says("\n## Review the **diff**\n\nAll of it", "createdBy" to "agent", "creationSource" to "client", "senderThreadId" to "t-9")
        assertEquals(UserSays.From.Agent, agent.from)
        val head = UserCard.head("k", agent) as SenderBlock
        assertEquals(listOf("Agent", "Review the diff", "t3-thread://v1/t-9"), listOf(head.name, head.line, head.sender!!.href))
        val linked = mapOf("threadId" to "t-2", "environmentId" to "env", "title" to "Fix tests")
        val far = UserCard.head("k", says("Hi", "createdBy" to "agent", "linkedSender" to linked)) as SenderBlock
        assertEquals(listOf("Fix tests", "t3-thread://v2/env/t-2"), listOf(far.name, far.sender!!.href))
        val server = says("Continue", "createdBy" to "agent", "creationSource" to "server")
        assertEquals("Sent by T3 Code", (UserCard.head("k", server) as TextBlock).text.text)
        assertFalse(server.folds)
    }

    @Test
    fun `another agent's message is one line until it is opened, then has its files, its thread and its time`() {
        val file = mapOf("id" to "a", "type" to "image", "name" to "p.png")
        val rows = listOf(Make.user("1", "Go on\n\nWith all of it", "createdBy" to "agent", "senderThreadId" to "t-9", "attachments" to listOf(file)))
        val list = timeline().apply(TestView(rows), all).list
        val closed = list.entries.single()
        assertEquals(false, (closed.blocks.single() as SenderBlock).open)
        val back = TailCodec.decode(TailCodec.encode(list, 1))!!
        assertTrue(closed.blocks.single().looksLike(back[0]))
        val shown = dev.terncode.feature.thread.model.Shown().also { it.toggleWhole(closed.key) }
        val open = shown.of(list).entries.single().blocks
        assertTrue((open[0] as SenderBlock).open)
        assertEquals("p.png", open.firstNotNullOf { it as? AttachmentsBlock }.files.single().name)
        assertEquals(listOf("Go on", "With all of it"), open.filterIsInstance<TextBlock>().map { it.text.text })
        assertEquals(SenderMark("t-9"), (open.last() as ActsBlock).sender)
        shown.toggleWhole(closed.key)
        assertEquals(1, shown.of(list).size)
        // Before the thread is there, only the tail is.
        val early = dev.terncode.feature.thread.model.Shown().also { it.toggleWhole(closed.key) }.of(back).entries.single().blocks
        assertTrue((early[0] as SenderBlock).open && early.size == 3)
    }

    @Test
    fun `files sent without words show no placeholder`() {
        val text = "[User attached one or more files without additional text. Respond using the conversation context and the attached files.]"
        assertEquals("", says(text).text)
        assertEquals("", says("Ultrathink: $text").text)
        assertEquals("Look", says("Look").text)
    }

    @Test
    fun `tokens are counted as T3 counts them`() {
        assertEquals(listOf("999", "1K", "16.8K", "549K", "1.25M", "1M", "-1.50K"), listOf(999L, 1_000L, 16_800L, 549_000L, 1_250_000L, 999_999L, -1_500L).map(UserSays::tokens))
    }

    @Test
    fun `a compaction says what it saved, or why it did not finish`() {
        fun compaction(status: String, vararg more: Pair<String, Any?>) = Make.item("compaction", "c", "status" to status, *more) as CompactionItem
        val done = Dividers.compaction(compaction("completed", "beforeTokenCount" to 549_000, "afterTokenCount" to 16_800), null)
        assertEquals("Context compacted 549K → 16.8K tokens", done.text.replace(' ', ' '))
        assertEquals("Auto-compacted before cache expiry", Dividers.compaction(compaction("completed"), "beforeCacheExpires").text)
        val failed = Dividers.compaction(compaction("failed", "summary" to "too long"), null)
        assertEquals("Context compaction failed · too long", failed.text)
        assertTrue(failed.bad)
        assertEquals("Context compaction stopped", Dividers.compaction(compaction("interrupted"), null).text)
        assertEquals("Compacting context", Dividers.compaction(compaction("running"), null).text)
    }

    @Test
    fun `a new session stands above the message and another model under it`() {
        val switch = mapOf("from" to mapOf("model" to "claude-opus-4-5"), "to" to mapOf("model" to "gpt-5.5"))
        val above = Dividers.above(item("Go on", "freshContext" to true, "modelSwitch" to switch))
        assertEquals(listOf("New session"), above.map { it.text })
        assertEquals("Opus 4.5 → gpt-5.5", Dividers.switchOf(item("Go on", "modelSwitch" to switch)))
        val effort = mapOf("from" to mapOf("model" to "m", "options" to mapOf("effort" to "high")), "to" to mapOf("model" to "m", "options" to mapOf("effort" to "low")))
        assertEquals("high → low", Dividers.switchOf(item("Go on", "modelSwitch" to effort)))
        val rows = listOf(Make.user("1", "Go on", "freshContext" to true, "modelSwitch" to switch))
        val blocks = timeline().apply(TestView(rows), all).list.entries.single().blocks
        assertEquals(NoteMark.Session, (blocks.first() as NoteBlock).mark)
        assertEquals("Opus 4.5 → gpt-5.5", (blocks.last() as dev.terncode.feature.thread.model.ActsBlock).switched)
    }

    @Test
    fun `a kept key shows its name only, and no tag of its message runs`() {
        val path = "/home/ada/.t3/secrets/files/${"0a".repeat(16)}"
        val text = "Use API_KEY (saved in `$path`; read it inside commands and never print it) <script>x</script>\n`Y (saved in ` List<String>"
        val shown = dev.terncode.feature.thread.model.Prose.user("m:1", text, emptyList()).filterIsInstance<dev.terncode.feature.thread.model.TextBlock>().single().text
        assertEquals("Use API_KEY x\nY (saved in  List<String>", shown.text)
        val chip = (0 until shown.runCount).firstNotNullOf { shown.target(it) }
        assertEquals("t3-context://v1/secret/0", chip.href)
        assertEquals(dev.terncode.markdown.TargetKind.CONTEXT, chip.kind)
    }
}
