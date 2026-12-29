// Ported from T3 Code packages/shared/src/toolActivity.ts (`fileChangeOperation`) and
// packages/client-runtime/src/work-log/presentation.ts (`workEntryFileLabel`, `workEntryCommandDescription`) at bd8b92385,
// and threadFeed.ts (`singleToolCallLabel`) at cc4b68b98, MIT, see NOTICE.
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.FileChangeItem
import dev.terncode.protocol.model.TurnItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The words of a group with one step in it, where the step says more than a count: "Created Foo.kt", "Run the tests". */
internal object FileVerbs {
    fun isNew(item: TurnItem): Boolean = operation(item) == "create"

    /**
     * Of a group with nothing else in it, not even a thought. T3's `singleToolCallLabel`, where that reads well: a file or
     * a tool has a name. A command, a pattern or a thought does not, cut off in the middle; the count says those (the user:
     * "our one was much better"). Null: the count says it.
     */
    fun alone(steps: List<Step>): WorkWords.Said? {
        val step = steps.filter { it.kind != StepKind.Notice && it.kind != StepKind.Plan }.singleOrNull() ?: return null
        if (step.deferred) return null
        val item = step.item
        val text = when (step.kind) {
            StepKind.Read -> nameOf(step.label).let { said(step, it, "Read $it") }
            StepKind.Tool -> if (T3Tools.wordsOf((item as? DynamicToolItem)?.toolName ?: item.title, null) != null) step.label else said(step, step.label, step.label)
            else -> null
        }
        return text?.let { WorkWords.Said(it, step.end.bad) }
    }

    /** The step whose inside opens right under the group's line: a line of its own would add nothing. What was searched for is only in its line. */
    fun direct(steps: List<Step>): Step? = steps.singleOrNull()?.takeIf {
        !it.deferred && (it.kind == StepKind.Run || it.kind == StepKind.Think || alone(steps) != null || only(it) != null)
    }

    private fun nameOf(path: String) = path.trimEnd('/', '\\').let { it.substring(maxOf(it.lastIndexOf('/'), it.lastIndexOf('\\')) + 1) }

    /** Null: the count says it. */
    fun only(step: Step): String? {
        val item = step.item
        if (step.deferred) return null
        if (item is CommandExecutionItem) return if (item.description.isNullOrBlank()) null else said(step, step.label, step.label)
        val path = step.files.singleOrNull() ?: return null
        val name = nameOf(path)
        return when (operation(item)) {
            "create" -> said(step, name, "Created $name", "Failed to create $name")
            "edit" -> said(step, name, "Edited $name", "Failed to edit $name")
            else -> null
        }
    }

    private fun said(step: Step, what: String, done: String, failed: String = "Failed · $what") = when {
        t3Status(step.item) == T3Tools.Status.Declined -> "Declined · $what"
        t3Status(step.item) == T3Tools.Status.Stopped -> "Stopped · $what"
        step.end.bad -> failed
        else -> done
    }

    /** `create`, `edit` or another, of a change of one file; null where nobody says. */
    private fun operation(item: TurnItem): String? {
        if (item !is FileChangeItem) return null
        val raw = item.changes?.takeIf { it.text.length <= LONGEST } ?: return if (item.changes == null) item.operation else null
        val changes = runCatching { raw.parse() }.getOrNull() as? JsonArray
        if (changes.isNullOrEmpty()) return item.operation
        val one = changes.singleOrNull() as? JsonObject ?: return null
        fun of(key: String) = (one[key] as? JsonPrimitive)?.contentOrNull
        return when (val operation = of("operation")) {
            "add", "create" -> "create"
            "modify", "update", "edit" -> if (of("oldPath").let { it.isNullOrEmpty() || it == of("path") }) "edit" else "move"
            else -> operation
        }
    }

    /** Larger changes are not looked into for a word. */
    private const val LONGEST = 16_384
}
