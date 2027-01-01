// Which requests wait and what they say is ported from T3 Code packages/client-runtime/src/state/threadRequests.ts
// (derivePendingThreadRequests, pushHooksApprovalRows) at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.composer.sync

import dev.terncode.feature.composer.model.AccessOverride
import dev.terncode.feature.composer.model.ApprovalKind
import dev.terncode.feature.composer.model.ApprovalOffer
import dev.terncode.feature.composer.model.ApprovalOption
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.Question
import dev.terncode.feature.composer.model.QuestionChoice
import dev.terncode.feature.composer.model.QuestionOffer
import dev.terncode.feature.composer.model.QuestionRules
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.protocol.model.ApprovalRequestItem
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserInputRequestItem
import kotlinx.serialization.json.JsonElement

/** What a thread asks the user, from its records. Pure; any thread. */
object PendingRequests {
    private val NO_CARD = setOf("auth_refresh", "dynamic_tool_call")

    /** Oldest first: approvals before questions, as T3's composer shows them. [place] is where, for example the project. */
    fun of(requests: List<RuntimeRequest>, items: List<TurnItem>, place: String = ""): List<PendingRequest> {
        val waiting = requests.filter { it.status == RequestStatus.Pending && it.kind !in NO_CARD }
        if (waiting.isEmpty()) return emptyList()
        val approvals = waiting.filter { it.kind != USER_INPUT }.map { approval(it, items, place) }
        return approvals + waiting.filter { it.kind == USER_INPUT }.mapNotNull { questions(it, items) }
    }

    private fun approval(r: RuntimeRequest, items: List<TurnItem>, place: String): ApprovalRequest {
        val item = items.lastOrNull { it is ApprovalRequestItem && it.requestId == r.id } as ApprovalRequestItem?
        val hooks = item?.pushHooks?.let { runCatching { it.parse() }.getOrNull() }
        val text = if (hooks != null) hookLines(item, hooks) else item?.prompt.orEmpty()
        val why = listOfNotNull(item?.appName, item?.reason).filter { it.isNotBlank() }.joinToString(". ")
        return ApprovalRequest(
            r.id, kindOf(r.kind, hooks != null, text), text, why, place,
            offer = ApprovalOffer(options(item), capability(r) == "live", AccessOverride.of(item?.fullAccessOverride), feedback = takesFeedback(r)),
        )
    }

    /**
     * A change of files is shown by the words it comes with: which files it is about is nowhere said for certain, and a
     * card that names the wrong ones would be worse than one that names none. One without words offers a look at the changes.
     */
    private fun kindOf(wire: String, isHooks: Boolean, text: String): ApprovalKind = when {
        isHooks -> ApprovalKind.Other
        (wire == "file-change" || wire == "file_change") && text.isBlank() -> ApprovalKind.FileChange
        wire == "command" -> ApprovalKind.Command
        wire == "file-read" -> ApprovalKind.FileRead
        wire == "permission" -> ApprovalKind.Permission
        else -> ApprovalKind.Other
    }

    /** Everything that the push would run: it is what is allowed, so it is on the card. */
    private fun hookLines(item: ApprovalRequestItem, hooks: JsonElement): String {
        val files = hooks.list("files").map { "Hook file: ${it.words()}" }
        val commands = hooks.list("commands").map { "Configured hook ${it.text("name").orEmpty()}: ${it.text("command").orEmpty()}" }
        return (listOf(item.prompt.orEmpty(), "Branch: ${hooks.text("branch").orEmpty()}") + files + commands).filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun JsonElement.words() = (this as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()

    private fun options(item: ApprovalRequestItem?): List<ApprovalOption>? {
        val given = item?.options?.let { runCatching { it.parse() }.getOrNull() } as? kotlinx.serialization.json.JsonArray ?: return null
        // A decision this version does not know cannot be given.
        return given.mapNotNull { o ->
            val decision = Decision.entries.firstOrNull { it.wire == o.text("decision") } ?: return@mapNotNull null
            // T3 names the one that writes a rule to the project itself.
            val label = if (o.text("scope") == "project") "Always allow in this project" else o.text("label")
            ApprovalOption(decision, label ?: decision.name, o.text("warning"))
        }
    }

    private fun questions(r: RuntimeRequest, items: List<TurnItem>): QuestionsRequest? {
        val item = items.lastOrNull { it is UserInputRequestItem && it.requestId == r.id } as UserInputRequestItem? ?: return null
        if (item.questions.isEmpty()) return null
        val capability = capability(r)
        val byMessage = item.responseMode == "message" || capability == "message"
        return QuestionsRequest(r.id, item.questions.map(::question), offer = QuestionOffer(dismissible = byMessage, live = byMessage || capability == "live"))
    }

    private fun question(q: dev.terncode.protocol.model.Question) = Question(
        q.id, q.question.ifBlank { q.header }, if (q.question.isBlank()) "" else q.header,
        q.options.map { QuestionChoice(it.label, it.description, it.value) },
        QuestionRules(q.multiSelect, q.allowCustomAnswer != false, q.initialAnswer, q.required, q.minSelections),
    )

    /** T3 threadRequests.ts: a live request whose provider reads a reason with the refusal. */
    private fun takesFeedback(r: RuntimeRequest): Boolean = r.responseCapability?.let { runCatching { it.parse() }.getOrNull() }.let { it.text("type") == "live" && it.flag("supportsFeedback") == true }

    private fun capability(r: RuntimeRequest): String? = r.responseCapability?.let { runCatching { it.parse() }.getOrNull() }.text("type")

    private const val USER_INPUT = "user_input"
}
