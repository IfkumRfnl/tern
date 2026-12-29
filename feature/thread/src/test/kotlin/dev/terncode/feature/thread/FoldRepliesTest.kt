// Ported from T3 Code packages/client-runtime/src/turnFoldReplies.test.ts at c89933c0 and 2fe9f932, and the fold cases of
// apps/mobile/src/lib/threadActivity.test.ts at c89933c0 (#47146) (MIT, see NOTICE).
package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.FoldReplies
import dev.terncode.feature.thread.model.FoldReply
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Which replies a folded run keeps in sight, as T3 picks them. */
class FoldRepliesTest {
    private fun reply(id: String, text: String, phase: String? = null) = FoldReply.Assistant(id, text, phase)

    private fun work(tool: String? = null) = FoldReply.Work(tool)

    private fun retained(entries: List<FoldReply>) = FoldReplies.retained(entries).toList()

    @Test
    fun `counts a turn item as work unless it is reasoning or an interactive request`() {
        assertEquals(FoldReply.Reasoning, FoldReplies.of(Make.item("reasoning", "r", "text" to "t")))
        assertEquals(FoldReply.InteractivePause, FoldReplies.of(Make.item("secret_request", "s", "label" to "Token", "reason" to "To deploy", "secretStatus" to "provided")))
        assertEquals(FoldReply.Work("watch_pull_request"), FoldReplies.of(Make.item("dynamic_tool", "d", "toolName" to "watch_pull_request")))
        assertEquals(FoldReply.Work(), FoldReplies.of(Make.item("command_execution", "c", "input" to "ls")))
        assertEquals(FoldReply.Work(), FoldReplies.of(null))
    }

    @Test
    fun `keeps the assistant context immediately before an answered question`() {
        val entries = listOf(
            reply("early", "Checking the codebase."), work(),
            reply("context", "The pin icon is just the hover button on the highlighted row."),
            FoldReply.Reasoning, work("AskUserQuestion"), FoldReply.QuestionAnswer, work(),
            reply("final", "Sol round 2 is running."),
        )
        assertEquals(listOf("context"), retained(entries))
    }

    @Test
    fun `keeps the assistant message right before a steer after an interactive pause or direct reply`() {
        val pauseSteer = listOf(
            reply("m1", "Please create the Cloudflare API token with the link and paste it below."),
            work("mcp__t3-code__request_secret"), FoldReply.InteractivePause, FoldReply.Steer, work(),
            reply("m2", "DNS is live over HTTPS."),
        )
        assertEquals(listOf("m1"), retained(pauseSteer))
        val noisySteer = listOf(reply("m1", "Checking the files now."), FoldReply.Steer, reply("m2", "Updated."))
        assertEquals(emptyList<String>(), retained(noisySteer))
    }

    private val answer = reply(
        "answer",
        "Closed #25391, #24213, and #16016 as fixed, plus #16252 since it no longer occurs, each with a reason comment; #25623 was " +
            "already closed, and #25632 is now updated with main merged in at 0a511f7.",
    )
    private val watch = work("mcp__t3-code__watch_pull_request")

    private fun signedOff(vararg entries: FoldReply) = retained(entries.toList() + reply("final", "Watching #25632."))

    private fun answer(text: String, phase: String? = null) = reply("answer", text, phase)

    @Test
    fun `a short sign-off after an answer keeps the answer when only housekeeping separates them`() {
        assertEquals(listOf("answer"), signedOff(answer, watch))
        assertEquals(listOf("answer"), signedOff(answer, FoldReply.Reasoning))
        assertEquals(listOf("answer"), signedOff(answer, watch, reply("note", "The watch is on.")))
        assertEquals(listOf("answer"), signedOff(answer("Let me know if you want changes. ${answer.text}"), watch))
        assertEquals(listOf("answer"), signedOff(answer("Now I'm confident the fix is right. ${answer.text}"), watch))
        // A long structured reply is an answer even when it opens like a progress note.
        assertEquals(listOf("answer"), signedOff(answer("I'm reviewing the diff. Findings:\n\n- **Finding 1:** ${answer.text}\n- **Finding 2:** ${answer.text}"), watch))
    }

    @Test
    fun `a short sign-off after an answer leaves the answer folded when the sign-off is not what hid it`() {
        val cases = mapOf(
            "real work ran in between" to listOf(answer, work()),
            "more than one real tool ran after a long answer" to listOf(answer(answer.text.repeat(3)), work(), work()),
            "a delegation ran in between" to listOf(answer, work("mcp__t3-code__delegate_task")),
            "too many housekeeping tools ran in between" to listOf(answer, watch, watch, watch, watch, watch),
            "the provider tagged it as commentary" to listOf(answer(answer.text, "commentary"), watch),
            "it is a progress note" to listOf(answer("Let me check the changed files, run the unit tests, and read the logs. ${answer.text}"), watch),
            "it is not much longer than the sign-off" to listOf(answer("Pushed the fix."), watch),
        )
        for ((name, entries) in cases) assertEquals(emptyList<String>(), signedOff(*entries.toTypedArray()), name)
    }

    @Test
    fun `a long answer stays across one real tool, an answer stays before a wake, and an async note always`() {
        assertEquals(listOf("answer"), signedOff(answer(answer.text.repeat(3)), work()))
        assertEquals(listOf("answer"), retained(listOf(answer, FoldReply.Wake, work(), work(), reply("final", answer.text))))
        val note = FoldReply.Assistant("note", "Still on it.", async = true)
        assertEquals(listOf("note"), retained(listOf(work(), reply("final", answer.text), note)))
    }

    @Test
    fun `a short sign-off after an answer keeps nothing extra when the last reply is a full answer`() {
        assertEquals(emptyList<String>(), retained(listOf(answer, watch, reply("final", "### Final review\n\n${answer.text}"))))
    }

    // In the feed

    private val all = listOf(ViewChange.EVERYTHING)
    private val over = Make.run("run-1", "completed", "userMessageId" to "msg-u", "completedAt" to "2026-06-20T10:00:46.000Z")

    private fun keys(rows: List<dev.terncode.protocol.model.TimelineRow>) =
        timeline(folds = true).apply(TestView(rows, runs = listOf(over)), all).list.entries.map { it.key }

    private fun said(id: String, text: String) = Make.row(Make.item("assistant_message", id, "messageId" to "msg-$id", "text" to text))

    @Test
    fun `keeps a substantive reply visible before a trailing watch_pull_request wrap-up`() {
        val rows = listOf(
            Make.user("u", "Close the fixed issues"), Make.command("c", "gh issue list"), said("summary", answer.text),
            Make.row(Make.item("dynamic_tool", "watch", "toolName" to "mcp__t3-code__watch_pull_request")),
            said("final", "Watching #25632. I'll continue when checks arrive."),
        )
        assertEquals(listOf("m:msg-u", "f:run-1", "m:msg-summary", "m:msg-final"), keys(rows))
    }

    @Test
    fun `drops blank replies and treats subagent items as real work`() {
        val plan = said(
            "plan",
            "Round 2 scope covers the fold guard in client-runtime, the web and mobile timeline mappers, and the ACP closing-segment " +
                "narration filter. Both reviewers get the same brief before we open the pull request.",
        )
        fun presented(vararg work: dev.terncode.protocol.model.TimelineRow) =
            keys(listOf(Make.user("u", "Review it"), plan) + work + said("final", "Both reviewers approved.") + said("blank", "   "))
        assertEquals(listOf("m:msg-u", "m:msg-plan", "m:msg-final"), presented())
        val subagent = Make.row(Make.item("subagent", "sub", "subagentId" to "child", "prompt" to "Review the diff", "result" to "Approved"))
        assertEquals(listOf("m:msg-u", "f:run-1", "m:msg-final"), presented(subagent))
    }

    @Test
    fun `keeps the reply before an answered question in sight inside a folded run`() {
        val question = Make.row(
            Make.item(
                "user_input_request", "q", "requestId" to "r", "questions" to listOf(mapOf("id" to "q1", "question" to "Which?")),
                "questionAnswer" to mapOf("answers" to mapOf("q1" to "That")),
            ),
        )
        val rows = listOf(
            Make.user("u", "Go"), said("early", "Checking the codebase."), Make.command("c", "ls"),
            said("context", "The pin icon is just the hover button on the highlighted row."), question, Make.command("d", "cat a"),
            said("final", "Sol round 2 is running."),
        )
        val list = timeline(folds = true).apply(TestView(rows, runs = listOf(over)), all).list
        assertEquals(listOf(EntryKind.User, EntryKind.Fold, EntryKind.Prose, EntryKind.Answers, EntryKind.Prose), list.entries.map { it.kind })
        assertEquals("m:msg-context", list.entries[2].key)
    }
}
