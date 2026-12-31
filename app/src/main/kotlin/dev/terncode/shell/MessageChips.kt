// What a chip in a message does follows T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx (context records: a file opens,
// a thread opens, anything else is shown with "Copy context"; skills: "View instructions" / "Copy skill"),
// components/AssistantCitationSheet.tsx ("Go to message" / "Copy quote"), lib/enrichedLinkPresentation.ts
// (enrichedSkillInstructionsPath) and packages/shared/src/assistantCitations.ts (parseAssistantCitationHref) at 2fe9f932
// (MIT, see NOTICE).
package dev.terncode.shell

import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.feature.composer.model.Skill
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.protocol.model.Message
import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.json.JsonElement

/** A quote of an assistant's message: where it stands and its words. */
internal data class Citation(
    val environmentId: String,
    val threadId: String,
    val messageId: String,
    val text: String,
    val comment: String?,
    val prefix: String = "",
    val suffix: String = "",
)

/** The parts of a chip that can be read without a screen. */
internal object Chips {
    private const val CONTEXT = "t3-context://v1/"
    private const val CITATION = "t3-citation://v1/"

    /** `t3-context://v1/<kind>/<id>`: the id. */
    fun contextId(href: String): String? = href.takeIf { it.startsWith(CONTEXT) }?.substring(CONTEXT.length)?.substringAfter('/', "")?.takeIf { it.isNotEmpty() }

    /** The record of [contextId] among the context the messages were sent with, the newest first. */
    fun record(messages: List<Message>, contextId: String): JsonElement? {
        for (i in messages.indices.reversed()) {
            val context = messages[i].context ?: continue
            if (contextId !in context.text) continue
            runCatching { context.parse() }.getOrNull().list("records").firstOrNull { it.text("contextId") == contextId }?.let { return it }
        }
        return null
    }

    /** As T3's parseAssistantCitationHref, the parts the phone shows. */
    fun citation(href: String): Citation? {
        if (!href.startsWith(CITATION)) return null
        val path = href.substring(CITATION.length).substringBefore('?').split('/')
        if (path.size != 3 || path.any { it.isEmpty() }) return null
        val query = href.substringAfter('?', "").split('&').filter { '=' in it }.associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=')) }
        val text = query["text"]?.takeIf { it.isNotEmpty() } ?: return null
        return Citation(decode(path[0]), decode(path[1]), decode(path[2]), text, query["comment"]?.takeIf { it.isNotBlank() }, query["prefix"].orEmpty(), query["suffix"].orEmpty())
    }

    /** A skill's instructions open only from a path on the machine, not from a link. */
    fun instructionsPath(skill: Skill?): String? = skill?.path?.takeIf { it.isNotEmpty() && !Regex("^[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE).containsMatchIn(it) }

    private fun decode(s: String): String = runCatching { URLDecoder.decode(s.replace("+", "%20"), "UTF-8") }.getOrDefault(s)

    fun isWeb(href: String): Boolean = runCatching { URI(href).scheme in setOf("http", "https") }.getOrDefault(false)
}

/** What a tap on a chip of a message does. [openFile] takes a path of the thread's machine. */
internal class MessageChips(
    private val overlays: Overlays?,
    private val copy: (String) -> Unit,
    private val openFile: (String) -> Unit,
    private val openAttachment: (AttachmentMark) -> Unit,
    private val openThread: (ThreadKey) -> Unit,
) {
    fun context(record: JsonElement?, label: String) {
        val o = overlays ?: return
        val path = record.text("path")
        when {
            record.text("kind") == "mention" && path != null -> openFile(path)
            record.text("kind") == "thread" && record.text("threadId") != null -> openThread(ThreadKey(record.text("environmentId").orEmpty(), record.text("threadId").orEmpty()))
            record == null -> o.toast("Context unavailable")
            record.text("attachmentId") != null -> openAttachment(AttachmentMark(record.text("attachmentId").orEmpty(), record.text("name") ?: label, record.text("kind") == "image"))
            else -> o.context(ContextShown.of(record, label), copy)
        }
    }

    /** T3's AssistantCitationSheet, read only: a quote in a sent message. */
    fun citation(c: Citation, here: String) {
        val o = overlays ?: return
        o.quote(c, QuoteActions(goTo = { goTo(c, here) }, copy = copy))
    }

    /** T3 requestThreadMessageJump: the thread opens at the quoted message. */
    fun goTo(c: Citation, here: String) {
        val environmentId = c.environmentId.ifEmpty { here }
        dev.terncode.feature.thread.view.ThreadJumps.request(environmentId, c.threadId, c.messageId)
        openThread(ThreadKey(environmentId, c.threadId))
    }

    fun skill(name: String, skill: Skill?) {
        val o = overlays ?: return
        val path = Chips.instructionsPath(skill)
        val choices = listOfNotNull(path?.let { Choice(0, "View instructions") }, Choice(1, "Copy skill"))
        o.choose(skill?.shown ?: name, choices) { if (it == 0 && path != null) openFile(path) else copy("$$name") }
    }

    /** A key that was kept out of the chat: there is nothing to open or to copy. */
    fun secret() {
        overlays?.toast(dev.terncode.live.SecretWords.note("file", false))
    }

    fun model(source: String) {
        overlays?.choose(source.removePrefix("model:"), listOf(Choice(0, "Copy model"))) { copy(source) }
    }

    private companion object {
        const val MOST_SUB = 120
    }
}
