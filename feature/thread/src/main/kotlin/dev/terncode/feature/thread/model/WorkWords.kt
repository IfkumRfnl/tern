// Ported from T3 Code packages/client-runtime/src/work-log/presentation.ts at 2fe9f932 (`summarizeToolGroup`,
// `toolGroupAction`, `toolGroupActionLabel`, `summaryActionPriority`, `toolGroupActionCount`), and at cc4b68b98
// (`summarizeToolGroupAction`, `toolGroupStepDidNotHappen`), MIT, see NOTICE.
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.model.T3Summaries.plural
import dev.terncode.feature.thread.model.T3Tools.text
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.FileSearchItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.TurnItem
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * What a work group did, in a sentence: "Ran 3 commands and changed 2 files". Thoughts are left out unless there is
 * nothing else; the two kinds that matter most are named, commands, edits and T3's acting tools before reads and
 * searches, those before the rest; what is left is "performed N other actions". Reads and edits count their files;
 * T3's tools say what they did ("Delegated 2 tasks"); tools of an integration or a browser name it ("Used Gmail
 * integration"). A file or a tool that was alone is named ([FileVerbs.alone]). The plan is left out, as T3's feed
 * leaves it out.
 */
internal object WorkWords {
    class Said(val text: String, val failed: Boolean)

    fun of(steps: List<Step>): String = said(steps).text

    fun said(steps: List<Step>): Said {
        if (steps.isEmpty()) return Said("", false)
        FileVerbs.alone(steps)?.let { return it }
        val tools = steps.filter { it.kind != StepKind.Think && it.kind != StepKind.Notice && it.kind != StepKind.Plan }
        if (tools.isEmpty() && steps.none { it.kind == StepKind.Think }) return Said("Plan updated", false)
        if (tools.isEmpty()) return Said(steps.count { it.kind == StepKind.Think }.let { if (it <= 1) "Thought" else "Thought (×$it)" }, false)
        tools.singleOrNull()?.let { one -> FileVerbs.only(one)?.let { return Said(it, one.end.bad) } }
        val groups = LinkedHashMap<String, MutableList<Step>>()
        val sources = LinkedHashMap<String, Source>()
        var sourced = 0
        for (s in tools) {
            val t3 = t3Action(s)
            val source = if (t3 == null) sourceOf(s.item) else null
            if (source != null) {
                sources[source.key] = source
                sourced += s.count
                continue
            }
            groups.getOrPut(t3?.let { "t3:$it" } ?: actionOf(s)) { ArrayList() } += s
        }
        val summaries = groups.entries.mapIndexed { index, (key, group) -> summary(key, group, index) }
        val selected = summaries.sortedWith(compareBy({ it.priority }, { it.index })).take(2).sortedBy { it.index }
        val labels = selected.mapTo(ArrayList()) { it.label }
        if (sources.isNotEmpty()) labels.add(0, sourceLabel(sources.values))
        val rest = tools.sumOf { it.count } - sourced - selected.sumOf { it.count }
        if (rest > 0) labels += plural(rest, "Performed %d other action", "Performed %d other actions")
        val sentence = labels.mapIndexed { i, l -> if (i == 0) l else l.replaceFirstChar { it.lowercaseChar() } }
        return Said(join(sentence), summaries.any { it.failed > 0 })
    }

    private class Group(val index: Int, val count: Int, val priority: Int, val label: String, val failed: Int)

    private class Source(val key: String, val name: String, val integration: Boolean)

    private fun summary(key: String, group: List<Step>, index: Int): Group {
        val count = group.sumOf { it.count }
        if (key.startsWith("t3:")) {
            val action = key.removePrefix("t3:")
            val said = T3Summaries.summarize(action, group.map(::callOf))
            return Group(index, count, priorityOf(action), said.label, said.failed)
        }
        val happened = if (key == "edit" || key == "command") group.filterNot { didNotHappen(key, it) } else group
        val said = happened.ifEmpty { group }
        val n = if (key == "edit" || key == "read") files(key, said) else said.sumOf { it.count }
        return Group(index, count, priorityOf(key), if (happened.isEmpty()) tried(key, n) else label(key, n), group.count { it.end.bad })
    }

    /** `toolGroupStepDidNotHappen`: Claude reports a call that was declined as failed, and marks it as never executed. */
    private fun didNotHappen(key: String, s: Step): Boolean = when (t3Status(s.item)) {
        T3Tools.Status.Declined -> true
        T3Tools.Status.Failed -> key == "edit" || s.item.toolNonExecutionKind != null
        else -> false
    }

    private fun tried(key: String, n: Int) =
        if (key == "edit") plural(n, "Tried to change %d file", "Tried to change %d files") else plural(n, "Tried to run %d command", "Tried to run %d commands")

    private fun files(key: String, group: List<Step>): Int {
        val files = HashSet<String>()
        var fileless = 0
        for (s in group) {
            val of = if (key == "edit") s.files else if (s.kind == StepKind.Read) listOf(s.label) else emptyList()
            if (of.isEmpty()) fileless += s.count else files += of
        }
        return files.size + fileless
    }

    /** `toolGroupAction`, of what Tern knows of a step. */
    private fun actionOf(s: Step): String {
        val item = s.item
        if (s.deferred) return "other"
        T3Tools.wordsOf((item as? DynamicToolItem)?.toolName ?: item.title, inputOf(item))?.let { w ->
            if (w.summary in PULL_ACTIONS) return w.summary
            if (w.icon == "browser" || w.icon == "device") return w.icon
        }
        if (item is DynamicToolItem && item.viewedImagePath != null) return "read"
        if (item is FileSearchItem && isFileGlob(item)) return "file-search"
        return when (s.kind) {
            StepKind.Run -> "command"
            StepKind.Edit -> "edit"
            StepKind.Read -> "read"
            StepKind.Search -> "code-search"
            StepKind.Web -> if (GREP.containsMatchIn(item.title.orEmpty())) "code-search" else "search"
            StepKind.Think, StepKind.Tool, StepKind.Agent, StepKind.Plan, StepKind.Notice -> "other"
        }
    }

    /** Glob and content searches share an item; a glob's title is "Searched files {glob}". */
    private fun isFileGlob(item: FileSearchItem): Boolean {
        val pattern = item.pattern ?: return false
        val title = item.title ?: return false
        val label = "Searched files $pattern"
        return title == label || title.startsWith("$label in ")
    }

    private fun t3Action(s: Step): String? {
        val item = s.item as? DynamicToolItem ?: return null
        val input = inputOf(item)
        return T3Tools.summaryOf(item.toolName, input) ?: T3Tools.summaryOf(item.title, input)
    }

    private fun callOf(s: Step): T3Summaries.Call {
        val item = s.item
        val outcome = when {
            s.end.bad || item.status == ItemStatus.Failed -> T3Summaries.Outcome.Failed
            item.status == ItemStatus.Completed -> T3Summaries.Outcome.Completed
            else -> T3Summaries.Outcome.Unfinished
        }
        return T3Summaries.Call(inputOf(item), (item as? DynamicToolItem)?.output?.let(::parsed), outcome)
    }

    private fun inputOf(item: TurnItem): JsonObject? = (item as? DynamicToolItem)?.input?.let(::parsed) as? JsonObject

    private fun parsed(raw: RawJson): JsonElement? = if (raw.text.length > LONGEST) null else runCatching { raw.parse() }.getOrNull()

    private fun sourceOf(item: TurnItem): Source? {
        val o = item.toolSource?.let(::parsed) as? JsonObject ?: return null
        val key = o.text("key") ?: return null
        val name = o.text("name") ?: return null
        return Source(key, name, o.text("kind") == "integration")
    }

    private fun sourceLabel(sources: Collection<Source>): String {
        val names = sources.map { it.name }.distinct()
        val joined = join(names)
        if (sources.all { it.integration }) return if (names.size == 1) "Used $joined integration" else "Used $joined integrations"
        return "Used $joined"
    }

    private fun join(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        2 -> "${items[0]} and ${items[1]}"
        else -> items.dropLast(1).joinToString(", ") + ", and " + items.last()
    }

    private fun label(action: String, n: Int): String = when (action) {
        "link-pr" -> plural(n, "Linked %d pull request", "Linked %d pull requests")
        "unlink-pr" -> plural(n, "Unlinked %d pull request", "Unlinked %d pull requests")
        "watch-pr" -> plural(n, "Watching %d pull request", "Watching %d pull requests")
        "unwatch-pr" -> plural(n, "Stopped watching %d pull request", "Stopped watching %d pull requests")
        "list-prs" -> if (n == 1) "Checked linked pull requests" else "Checked linked pull requests $n times"
        "read" -> plural(n, "Read %d file", "Read %d files")
        "edit" -> plural(n, "Changed %d file", "Changed %d files")
        "command" -> plural(n, "Ran %d command", "Ran %d commands")
        "device" -> plural(n, "Used device controls %d time", "Used device controls %d times")
        "browser" -> plural(n, "Used browser %d time", "Used browser %d times")
        "search" -> plural(n, "Searched the web", "Searched the web %d times")
        "file-search" -> "Searched files"
        "code-search" -> plural(n, "Searched code", "Searched code %d times")
        "update" -> plural(n, "Received %d update", "Received %d updates")
        else -> plural(n, "Used %d tool", "Used %d tools")
    }

    /** `summaryActionPriority`: what changes something first, the rest of it last. */
    private fun priorityOf(action: String): Int = when (action) {
        in FIRST -> 0
        "other", "update", "tool-search" -> 2
        else -> 1
    }

    private val FIRST = setOf(
        "command", "edit", "delegate", "task-cancel", "thread-create", "thread-send", "thread-interrupt", "workflow-stop",
        "background-wait", "schedule-create", "schedule-update", "schedule-delete", "schedule-run", "thread-configure",
        "thread-fork", "thread-merge", "thread-organize", "thread-update", "queue-edit", "queue-cancel", "queue-reorder",
        "queue-steer", "question-respond", "worktree-handoff", "project-create", "project-update", "project-delete",
        "project-clone", "environment-update", "theme-set", "widget-set", "widget-delete", "mcp-server-update", "mcp-server-remove", "attachment-prepare",
        "attachment-discard", "attachment-send",
    )
    private val PULL_ACTIONS = setOf("link-pr", "unlink-pr", "list-prs", "watch-pr", "unwatch-pr")
    private val GREP = Regex("""\bgrep\b""", RegexOption.IGNORE_CASE)
    private const val LONGEST = 65_536
}
