package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.Answered
import dev.terncode.feature.thread.model.AnswersBlock
import dev.terncode.feature.thread.model.CodexQuestions
import dev.terncode.feature.thread.model.FileQuotes
import dev.terncode.feature.thread.model.ProviderRetry
import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.model.UserSays
import dev.terncode.feature.thread.model.WorkWords
import dev.terncode.feature.thread.model.stepOf
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.UserMessageItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Words of T3 at bd8b92385 that say what became of a message, an edit, a question. */
class SmallWordsTest {
    @Test
    fun `a message says when it was not sent or was cancelled`() {
        fun badge(vararg f: Pair<String, Any?>) = UserSays.steerBadge(Make.user("1", "Go", *f).item as UserMessageItem)
        assertEquals("Steer · Cancelled", badge("inputIntent" to "steer", "status" to "cancelled"))
        assertEquals("Not sent", badge("inputIntent" to "queued_turn", "status" to "failed"))
        assertEquals(null, badge("inputIntent" to "queued_turn", "status" to "cancelled"))
    }

    @Test
    fun `one edit names its file and tells a new one from a changed one`() {
        fun words(vararg f: Pair<String, Any?>) = WorkWords.of(listOf(stepOf(Make.item("file_change", "1", "fileName" to "src/A.kt", *f))!!))
        fun change(operation: String, vararg more: Pair<String, Any?>) = "changes" to listOf(mapOf("operation" to operation, "path" to "src/A.kt", *more))
        assertEquals("Created A.kt", words(change("add")))
        assertEquals("Edited A.kt", words("operation" to "edit"))
        assertEquals("Failed to create A.kt", words(change("add"), "status" to "failed"))
        assertEquals("Changed 1 file", words(change("update", "oldPath" to "src/B.kt")))
        assertEquals("Changed 1 file", words())
    }

    @Test
    fun `the lines around a question of Codex are blanked only where they end the reply`() {
        val open = ":::question_for_user{recommend=1}"
        assertEquals("Hi\n${" ".repeat(open.length)}\n\nHow often?\n   \n", CodexQuestions.blank("Hi\n$open\n\nHow often?\n:::\n"))
        for (text in listOf("$open\n\nHow?", "$open\nHow?\n:::\nLet me know.", "```\n$open\nHow?\n:::", "$open\nHow?\n:::\n:::note\nMore\n:::", ":::", "")) assertEquals(text, CodexQuestions.blank(text))
    }

    @Test
    fun `answers keep their files, and an optional choice of nothing is an answer`() {
        val row = Make.row(
            Make.item(
                "user_input_request", "1", "requestId" to "r",
                "questions" to listOf(mapOf("id" to "a", "question" to "Which?", "multiSelect" to true), mapOf("id" to "b", "question" to "Shown where?")),
                "questionAnswer" to mapOf("answers" to mapOf("a" to emptyList<String>()), "attachmentsByQuestionId" to mapOf("b" to listOf(mapOf("id" to "f", "type" to "image", "name" to "p.png")))),
            ),
        )
        val list = timeline().apply(TestView(listOf(row)), listOf(ViewChange.EVERYTHING)).list
        val all = (list[0] as AnswersBlock).all
        assertEquals(listOf(Answered("Which?", "None selected"), Answered("Shown where?", "", listOf(AttachmentMark("f", "p.png", true)))), all)
        assertEquals("Which? · Shown where?" to "None selected", Answered.heading(all) to Answered.preview(all))
        assertEquals("Which?\nNone selected\n\nShown where?\np.png", Answered.copy(all))
        assertEquals(all, (TailCodec.decode(TailCodec.encode(list, 1))!![0] as AnswersBlock).all)
    }

    @Test
    fun `quoted lines of a file stand under the words as code`() {
        val reference = "[a.kt L1-3](t3-context://v1/review-comment/c1)"
        fun context(vararg more: Pair<String, String>) = JsonObject(mapOf("records" to JsonArray(listOf(JsonObject(
            (mapOf("kind" to "review-comment", "contextId" to "c1", "sectionId" to "file:a.kt", "diff" to "  one\ntwo\nthree", "fenceLanguage" to "kotlin") + more).mapValues { JsonPrimitive(it.value) },
        )))))
        assertEquals("Look at this\n\n$reference\n\n```kotlin\n  one\ntwo\n```", FileQuotes.shown("Look at $reference this", context()))
        // With a comment of its own it is a review comment and stays in its place.
        for (c in listOf(context("text" to "Why?"), null)) assertEquals("Look at $reference this", FileQuotes.shown("Look at $reference this", c))
    }

    @Test
    fun `an answer goes without the lines that tell the agent where its files lie`() {
        val file = listOf(AttachmentMark("id-1", "p.png", true))
        val line = "Attached image \"p.png\": \"/data/id-1.png\""
        assertEquals("Here", Answered.withoutPaths("Here\n\n$line", file))
        assertEquals("", Answered.withoutPaths(line, file))
        for (typed in listOf("Here\n\nAttached image \"p.png\": \"/data/other.png\"", "Here")) assertEquals(typed, Answered.withoutPaths(typed, file))
        assertEquals("Here\n\n$line", Answered.withoutPaths("Here\n\n$line", emptyList()))
    }

    @Test
    fun `a provider tried again says how often and what came of it`() {
        fun retry(json: String) = ProviderRetry.of(RawJson(json))!!
        val more = retry("""{"attempt":2,"maxAttempts":5,"retryDelayMs":1500}""")
        assertEquals("Retrying provider (2/5): Overloaded. Retrying in 1.5s.", more.words(ItemStatus.Running, false, "Overloaded."))
        assertEquals("Provider recovered (2/5 retries): Overloaded.", more.words(ItemStatus.Completed, false, "Overloaded."))
        assertEquals("Usage limit reached after 1 retry", retry("""{"attempt":1,"maxAttempts":null,"retryDelayMs":null}""").words(ItemStatus.Failed, true, ""))
    }
}
