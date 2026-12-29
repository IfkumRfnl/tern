package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.FileChangeItem
import dev.terncode.protocol.model.FileSearchItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.ReasoningItem
import dev.terncode.protocol.model.SubagentItem
import dev.terncode.protocol.model.TodoListItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.WebSearchItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** [Notice]: a command of the group that ran beside the turn is over; it is no step of its own and is not counted. */
enum class StepKind { Run, Read, Edit, Search, Think, Web, Tool, Agent, Plan, Notice }

/** What stands at the end of a step's line. */
data class StepEnd(val text: String = "", val bad: Boolean = false, val added: Int = 0, val removed: Int = 0) {
    val isDiff: Boolean get() = added + removed > 0
}

/** One line of a work group: a command, an edit, a thought. Holds its item for what is behind it. */
class Step(val item: TurnItem, val kind: StepKind, val label: String, val end: StepEnd, val files: List<String>, private val said: Boolean = false) {
    val id: String get() = item.id

    /** For what is shown of a step that was read back from the tail: the same in every process. */
    val live: Boolean get() = isActive(item.status)
    val mono: Boolean get() = (kind == StepKind.Run && !said) || kind == StepKind.Read || kind == StepKind.Edit

    /** A row that stands for [count] steps until they are loaded. */
    val deferred: Boolean get() = item.deferredWork != null
    val count: Int get() = item.deferredWork?.itemCount ?: if (kind == StepKind.Notice) 0 else 1
    val startedAt: Long = millis(item.startedAt) ?: millis(item.updatedAt) ?: 0
    val completedAt: Long? = millis(item.completedAt)
    internal val icons: ToolIcons = ToolIcons.of(item)

    /** In the place of its kind's glyph, once it is here. */
    val icon: ToolIcon? get() = icons.own ?: icons.source

    fun looksLike(other: Step) = icon == other.icon && id == other.id && kind == other.kind && label == other.label && end == other.end && live == other.live
}

/** The line that says what is being done now: in the run strip and on the running work line. */
data class StepLine(val text: String, val command: Boolean = false)

/** `stepLine` of the prototype. */
fun lineOf(step: Step): StepLine {
    val name = step.label.substringAfterLast('/')
    return when (step.kind) {
        StepKind.Run -> StepLine(step.label, command = true)
        StepKind.Read -> StepLine("Reading $name")
        StepKind.Edit -> StepLine(if (FileVerbs.isNew(step.item)) "Creating $name" else "Editing $name")
        StepKind.Search -> StepLine("Searching ${step.label}")
        StepKind.Web -> StepLine("Opening ${step.label}")
        StepKind.Think, StepKind.Tool, StepKind.Agent, StepKind.Plan, StepKind.Notice -> StepLine(step.label)
    }
}

internal fun isActive(status: ItemStatus) = status == ItemStatus.Pending || status == ItemStatus.Running || status == ItemStatus.Waiting

/** Null: the item is not work. */
internal fun stepOf(item: TurnItem): Step? = when (item) {
    is ReasoningItem -> step(item, StepKind.Think, oneLine(item.text).ifEmpty { if (item.streaming) "Thinking" else "Thought" })
    is CommandExecutionItem -> commandStep(item)
    is FileChangeItem -> fileStep(item)
    is FileSearchItem -> step(item, StepKind.Search, oneLine(item.pattern ?: item.title.orEmpty()).ifEmpty { "files" }, found(item, item.results.size))
    is WebSearchItem -> step(item, StepKind.Web, oneLine(item.patterns.joinToString(", ")).ifEmpty { item.title ?: "the web" }, found(item, item.results.size))
    is SubagentItem -> step(item, StepKind.Agent, oneLine(item.title ?: item.prompt).ifEmpty { "Agent" })
    is TodoListItem -> step(item, StepKind.Plan, "Plan updated", StepEnd("${item.steps.count { it.status == "completed" }} of ${item.steps.size}"))
    is DynamicToolItem -> toolStep(item)
    else -> null
}

private fun step(item: TurnItem, kind: StepKind, label: String, end: StepEnd = StepEnd(), files: List<String> = emptyList()): Step {
    val problem = problemOf(item)
    return Step(item, kind, label, if (problem != null && !end.bad) StepEnd(problem, bad = item.status == ItemStatus.Failed) else end, files)
}

/** In the provider's own words where it has some (T3 `workEntryCommandDescription`), else the command itself. */
private fun commandStep(item: CommandExecutionItem): Step {
    val said = item.description?.let(::oneLine).orEmpty()
    val s = step(item, StepKind.Run, said.ifEmpty { commandText(item.input).ifEmpty { "Command" } }, commandEnd(item))
    return if (said.isEmpty()) s else Step(item, s.kind, s.label, s.end, s.files, said = true)
}

private fun problemOf(item: TurnItem): String? = when (item.status) {
    ItemStatus.Failed -> "failed"
    ItemStatus.Cancelled, ItemStatus.Interrupted -> if (item.toolNonExecutionKind == "declined") "declined" else "stopped"
    else -> null
}

private fun commandEnd(item: CommandExecutionItem): StepEnd {
    val code = item.exitCode
    if (code != null && code != 0) return StepEnd("exit $code", bad = true)
    if (item.outputIndicatesFailure) return StepEnd("failed", bad = true)
    return StepEnd(took(item))
}

/** `1.8s`, `41s`, `2m 05s`; nothing under a tenth. */
private fun took(item: TurnItem): String {
    val from = millis(item.startedAt) ?: return ""
    val to = millis(item.completedAt) ?: return ""
    val ms = to - from
    return when {
        ms < 100 -> ""
        ms < 10_000 -> "${ms / 1000}.${ms % 1000 / 100}s"
        else -> elapsed(ms)
    }
}

private fun found(item: TurnItem, count: Int): StepEnd = when {
    item.status != ItemStatus.Completed -> StepEnd()
    count == 1 -> StepEnd("1 result")
    count > 0 -> StepEnd("$count results")
    else -> StepEnd()
}

private fun fileStep(item: FileChangeItem): Step {
    val paths = item.changes?.let { pathsIn(it) }.orEmpty().ifEmpty { listOf(item.fileName).filter { it.isNotBlank() } }
    val label = when (paths.size) {
        0 -> "File"
        1 -> paths[0]
        else -> "${paths.size} files"
    }
    val (added, removed) = if (item.additions == null && item.deletions == null) counts(item) else (item.additions ?: 0) to (item.deletions ?: 0)
    return step(item, StepKind.Edit, label, StepEnd(added = added, removed = removed), paths)
}

private fun counts(item: FileChangeItem): Pair<Int, Int> = item.diffStr?.let { diffCounts(it) } ?: (0 to 0)

private fun pathsIn(changes: RawJson): List<String> = objectOrNull(changes) { tree ->
    (tree as? JsonArray)?.mapNotNull { (it as? JsonObject)?.text("path") }?.distinct()
}.orEmpty()

private fun toolStep(item: DynamicToolItem): Step {
    val name = item.toolName.orEmpty()
    val input = item.input?.let { raw -> objectOrNull(raw) { it as? JsonObject } }
    val path = input?.let { o -> PATH_KEYS.firstNotNullOfOrNull { o.text(it) } }
    val t3 = T3Tools.wordsOf(name, input) ?: T3Tools.wordsOf(item.title, input)
    if (t3 != null) return t3Step(item, t3, input)
    val words = name.lowercase()
    return when {
        path != null && READ_WORDS.any { it in words } -> step(item, StepKind.Read, path)
        SEARCH_WORDS.any { it in words } -> {
            val query = input?.let { o -> QUERY_KEYS.firstNotNullOfOrNull { o.text(it) } }
            step(item, StepKind.Search, oneLine(query ?: item.title ?: name).ifEmpty { "files" })
        }
        else -> step(item, StepKind.Tool, oneLine(plainName(item.title?.takeIf { it.isNotBlank() } ?: name)).ifEmpty { "Tool call" })
    }
}

/** A tool of T3's own says in its sentence what became of it: "Failed to link PR #38", so nothing stands at its end. */
private fun t3Step(item: DynamicToolItem, words: T3Tools.Words, input: JsonObject?): Step {
    val failed = item.status == ItemStatus.Completed && item.output?.let { raw -> objectOrNull(raw) { T3Tools.resultOf(it).failed } } == true
    val status = if (failed) T3Tools.Status.Failed else t3Status(item)
    val outcome = if (status == T3Tools.Status.Completed) T3Summaries.outcome(item, words, input) else null
    val bad = status == T3Tools.Status.Failed || status == T3Tools.Status.Declined
    return Step(item, StepKind.Tool, outcome ?: words.line(status, T3Tools.pullOf(input)), StepEnd(bad = bad), emptyList())
}

/** T3's `itemLifecycleStatus` of a call. */
internal fun t3Status(item: TurnItem): T3Tools.Status = when (item.status) {
    ItemStatus.Pending, ItemStatus.Running, ItemStatus.Waiting -> T3Tools.Status.InProgress
    ItemStatus.Failed -> T3Tools.Status.Failed
    ItemStatus.Cancelled, ItemStatus.Interrupted -> if (item.toolNonExecutionKind == "declined") T3Tools.Status.Declined else T3Tools.Status.Stopped
    else -> T3Tools.Status.Completed
}

/** `mcp__claude_ai_Gmail__search_threads` as "Search threads"; a title of words as it is, with a capital. */
internal fun plainName(title: String): String {
    val tool = MCP_NAME.matchEntire(title.trim())?.groupValues?.get(1) ?: return title.trim().replaceFirstChar { it.uppercaseChar() }
    return tool.replace('_', ' ').replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").lowercase().replaceFirstChar { it.uppercaseChar() }
}

private val MCP_NAME = Regex("mcp__.+?__(.+)", RegexOption.IGNORE_CASE)

private fun <T> objectOrNull(raw: RawJson, take: (kotlinx.serialization.json.JsonElement) -> T?): T? =
    if (raw.text.length > LONGEST_PARSED) null else try {
        take(raw.parse())
    } catch (_: IllegalArgumentException) {
        null
    }

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

/** Without the shell that was only there to start it, `bash -lc`, `pwsh -Command` or `cmd /c` ([CommandLabel]). */
internal fun commandText(input: String): String = oneLine(CommandLabel.display(input))

/** White space in one space, and no more than a line could show. */
internal fun oneLine(text: String): String {
    val out = StringBuilder(minOf(text.length, LABEL))
    var space = false
    for (c in text) {
        if (c.isWhitespace()) {
            space = out.isNotEmpty()
            continue
        }
        if (space) out.append(' ')
        space = false
        out.append(c)
        if (out.length >= LABEL && !c.isHighSurrogate()) break
    }
    return out.toString()
}

private val PATH_KEYS = listOf("file_path", "path", "filePath", "file")
private val QUERY_KEYS = listOf("query", "pattern", "q")
private val READ_WORDS = listOf("read", "view", "open")
private val SEARCH_WORDS = listOf("search", "grep", "glob", "find")
private const val LABEL = 200

/** Larger inputs are not looked into for a label. */
private const val LONGEST_PARSED = 16_384
