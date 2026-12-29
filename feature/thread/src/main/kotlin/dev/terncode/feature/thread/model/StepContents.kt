package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.StepContent
import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.FileChangeItem
import dev.terncode.protocol.model.FileSearchItem
import dev.terncode.protocol.model.NotificationItem
import dev.terncode.protocol.model.ReasoningItem
import dev.terncode.protocol.model.SubagentItem
import dev.terncode.protocol.model.TodoListItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.ViewedImages
import dev.terncode.protocol.model.WebSearchItem
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What is behind a step, where the thread itself has all of it; null where the machine must be asked. */
internal fun contentOf(step: Step): StepContent? = contentOf(step.item, step.live, step.label)

/** [live]: it goes on, so there is more to come. */
internal fun contentOf(item: TurnItem, live: Boolean, label: String): StepContent? = when (item) {
    is ReasoningItem -> StepContent.Words(item.text.trim().ifEmpty { "Nothing was said" })
    is CommandExecutionItem -> if (item.outputOmitted || live || item.output == null) null else StepContent.Output(item.output.orEmpty(), log = logOf(item))
    is FileChangeItem -> patchOf(item)
    is FileSearchItem -> joined(argsOf(mapOf("pattern" to item.pattern)), ToolDetail.searchFailure(item) ?: ToolDetail.searchText(item.results))
    is WebSearchItem -> joined(argsOf(mapOf("query" to item.patterns.joinToString(", ").ifEmpty { null })), ToolDetail.webText(item.results))
    is TodoListItem -> StepContent.Output(item.steps.joinToString("\n") { (if (it.status == "completed") "✓ " else "  ") + it.text })
    is SubagentItem -> subagent(item)
    is NotificationItem -> StepContent.Words(listOfNotNull(item.summary, item.detail?.ifBlank { null }).joinToString("\n\n"))
    is DynamicToolItem -> withOutputPictures(tool(item), item)
    else -> StepContent.Words(label)
}

/** The call above what came of it, as T3's work log shows an open row. */
private fun joined(call: String?, output: String?): StepContent? {
    val words = listOfNotNull(call, output).filter { it.isNotBlank() }
    return if (words.isEmpty()) null else StepContent.Output(words.joinToString("\n\n"))
}

private fun argsOf(args: Map<String, String?>): String? =
    callText(ToolDetail.call(JsonObject(args.filterValues { it != null }.mapValues { JsonPrimitive(it.value) })))

/** An argument on its line, "key value"; code and JSON of more than a value under its key. */
internal fun callText(call: ToolDetail.Call): String? {
    val args = call.args?.joinToString("\n") { a -> if (isCode(a) && !a.inlineJson) "${a.key}\n${a.text}" else "${a.key} ${a.text}" }
    return listOfNotNull(args, call.argsText).joinToString("\n").ifEmpty { null }
}

/** `toolArgumentLanguage` is not null. */
private fun isCode(a: ToolDetail.Argument): Boolean {
    if (a.inlineJson || a.key == "html") return true
    val text = a.text.trim()
    return (text.startsWith('[') || text.startsWith('{') || '\n' in text) && ToolDetail.isJsonText(text)
}

private fun patchOf(item: FileChangeItem): StepContent? {
    item.diffStr?.takeIf { it.isNotBlank() }?.let { return StepContent.Patch(it) }
    val old = item.oldStr.orEmpty()
    val new = item.newStr.orEmpty()
    if (old.isEmpty() && new.isEmpty()) return null
    val removed = if (old.isEmpty()) emptyList() else old.trimEnd('\n').split('\n').map { "-$it" }
    val added = if (new.isEmpty()) emptyList() else new.trimEnd('\n').split('\n').map { "+$it" }
    return StepContent.Patch((removed + added).joinToString("\n"))
}

private fun subagent(item: SubagentItem): StepContent? {
    if (item.promptOmitted || item.resultOmitted) return null
    return StepContent.Words(listOfNotNull(item.prompt, item.result ?: item.progress).filter { it.isNotBlank() }.joinToString("\n\n"))
}

/**
 * A tool's arguments and what it answered. A read shows the lines it read, numbered where it read a part; a picture it
 * opened stands above by itself, with only the words beside it (T3 `formatToolValue` with an image preview).
 */
private fun tool(item: DynamicToolItem): StepContent? {
    if (item.outputOmitted) return null
    if (ViewedImages.of(item) == null) FileExcerpt.of(item)?.let { return StepContent.Output(it.text()) }
    val input = item.input?.let { raw -> if (raw.text.length > LONGEST_INPUT) null else ToolDetail.parse(raw.text) }
    val call = if (input != null) callText(ToolDetail.call(input)) else item.input?.text
    return joined(call, ToolDetail.outputText(item))
}

private const val LONGEST_INPUT = 1 shl 20

/** Where all of the output is; empty where it is cut and kept nowhere, null where it is whole. */
internal fun logOf(item: CommandExecutionItem): String? = item.savedOutputPath ?: if (item.outputCut) "" else null
