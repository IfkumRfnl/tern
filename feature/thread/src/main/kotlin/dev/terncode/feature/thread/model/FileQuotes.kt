// Ported from T3 Code packages/client-runtime/src/userMessage.ts (`splitUserMessageFileQuotes`, `fileQuotePreview`) and
// packages/shared/src/reviewCommentFormat.ts (`isFileQuoteReviewComment`) at bd8b92385, MIT, see NOTICE.
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.model.T3Tools.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Lines of a file that a message quotes without a word about them: they stand under the message, as code. */
internal object FileQuotes {
    /** [text] as it is shown: each quote's reference goes from its place, and comes after the words with its first lines. */
    fun shown(text: String, context: JsonObject?): String {
        if (PREFIX !in text) return text
        val quotes = (context?.get("records") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter(::isQuote).associateBy { it.text("contextId") }
        if (quotes.isEmpty()) return text
        val found = ArrayList<Pair<String, JsonObject>>()
        val words = REFERENCE.replace(text) { m ->
            val record = quotes[m.groupValues[1]] ?: return@replace m.value
            found += m.value.trimEnd() to record
            ""
        }
        if (found.isEmpty()) return text
        return (listOf(words.trim()) + found.map { (reference, record) -> "$reference\n\n${codeOf(record)}" }).filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    private fun isQuote(record: JsonObject) =
        record.text("kind") == "review-comment" && record.text("sectionId")?.startsWith("file:") == true && record["pullRequest"] == null && record.text("text") == null

    private fun codeOf(record: JsonObject): String {
        val lines = record.raw("diff").split('\n').take(LINES).joinToString("\n") { it.trimEnd('\r').take(LONGEST) }
        var fence = "```"
        while (fence in lines) fence += "`"
        val language = record.text("fenceLanguage")?.takeIf { l -> l.all { it.isLetterOrDigit() || it in "+-#_." } }.orEmpty()
        return "$fence$language\n$lines\n$fence"
    }

    /** As it was written: the first line may be indented. */
    private fun JsonObject.raw(key: String) = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    private const val PREFIX = "t3-context://v1/review-comment/"
    private const val LINES = 2
    private const val LONGEST = 1_000
    private val REFERENCE = Regex("""\[(?:\\.|[^\]\\])*]\(t3-context://v1/review-comment/([^)\s]+)\) ?""")
}
