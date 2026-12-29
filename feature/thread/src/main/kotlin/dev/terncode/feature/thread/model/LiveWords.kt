// Ported from T3 Code packages/client-runtime/src/work-log/threadFeed.ts (`liveToolActivitySummary`, `thinkingRow`,
// `runningSubagentsAtRunTail`), presentation.ts (`latestRunningWork`, `liveThoughtLine`, `workEntryCommandDescription`) and
// commandLabel.ts (`commandProgramName`) at bd8b92385, MIT, see NOTICE. The program of a command is read from its plain
// forms: what T3 needs a shell's whole grammar for is "Running command" here.
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.ReasoningItem

/** What a row that is live says: "Running npm", "Editing Foo.kt", a line of the thought, "Thinking". */
internal object LiveWords {
    /** The step a live row names: the latest that runs; a read or a search queued beside another tool gives way to it. */
    fun latest(steps: List<Step>): Step? {
        var lookup: Step? = null
        for (i in steps.indices.reversed()) {
            val s = steps[i]
            if (!s.live) continue
            val looksUp = s.kind == StepKind.Read || s.kind == StepKind.Search
            if (!looksUp) return s
            if (lookup == null) lookup = s
        }
        return lookup ?: steps.lastOrNull { it.kind != StepKind.Notice } ?: steps.lastOrNull()
    }

    fun of(step: Step): StepLine = when (val item = step.item) {
        is ReasoningItem -> StepLine(thought(item.text).ifEmpty { "Thinking" })
        is CommandExecutionItem -> StepLine(command(step, item))
        else -> lineOf(step)
    }

    private fun command(step: Step, item: CommandExecutionItem): String {
        val verb = when {
            step.end.bad -> "Failed"
            step.end.text == "declined" -> "Declined"
            step.end.text == "stopped" -> "Stopped"
            step.live -> "Running"
            else -> "Ran"
        }
        val said = item.description?.trim().orEmpty()
        if (said.isNotEmpty() && verb == "Ran") return oneLine(said)
        if (said.isNotEmpty()) return "$verb · ${oneLine(said)}"
        return "$verb ${program(item.input) ?: "command"}"
    }

    /** The last bold or `#` heading of a thought that is all there, else its first sentence; without marks. */
    fun thought(text: String): String {
        val end = text.lastIndexOf('\n')
        val heading = if (end < 0) null else HEADING.findAll(text.substring(maxOf(0, end - LOOKED_AT), end)).lastOrNull()?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }
        val source = heading ?: text.take(LOOKED_AT).trimStart().let { t -> SENTENCE.find(t)?.let { t.substring(0, it.range.first + 1) } ?: t }
        return oneLine(source.replace(LINK, "$1").replace(MARKS, "")).trim()
    }

    /** `npm` of `cd web && FOO=1 npm test`; null where it cannot be told. */
    fun program(input: String): String? {
        val command = CommandLabel.display(input)
        if (command.length > LONGEST || BLOCK.containsMatchIn(command)) return null
        // Only commands that lead to others are walked past: a quote or a substitution there ends the search.
        for (part in command.split(SEPARATOR)) {
            val words = ShellWords.split(part) ?: return null
            var i = 0
            while (i < words.size && (ASSIGNMENT.containsMatchIn(words[i]) || words[i] in PREFIXES)) i++
            val word = words.getOrNull(i) ?: continue
            if (word.startsWith('-') || word.startsWith('$') || word.any { it in "`(){}<>*\"'" }) return null
            val name = word.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".exe")
            if (name.lowercase() in SETUP) continue
            return name.takeIf { it.isNotEmpty() && it !in CONTROL && it.length <= 40 }
        }
        return null
    }

    fun waiting(agents: Int): String = if (agents == 1) "Waiting on a subagent" else "Waiting on $agents subagents"

    /** How many agents of the run work at the end of what it did, with nothing but its finished replies after them. */
    fun agentsAtTail(drafts: List<Draft>, run: String): Int {
        var count = 0
        for (i in drafts.indices.reversed()) {
            val d = drafts[i]
            if (d.runId != run) break
            if (d.kind == EntryKind.Prose && (d.pieces.first() as? Piece.Prose)?.item?.streaming == false) continue
            if (d.kind != EntryKind.Agent) break
            count += d.pieces.count { (it as? Piece.Agent)?.card?.tone == AgentTone.Working }
        }
        return count
    }

    private const val LONGEST = 4_000
    private const val LOOKED_AT = 2_000
    private val HEADING = Regex("""(?m)^\s*(?:#{1,6}\s+(.+?)|\*\*([^*\n]+)\*\*:?)\s*$""")
    private val SENTENCE = Regex("""[.?!](?=\s)|\n\s*\n""")
    private val LINK = Regex("""\[([^\]]*)]\([^)]*\)""")
    private val MARKS = Regex("""\*\*|__|`|^#{1,6}\s+""")
    private val SEPARATOR = Regex("""&&|\|\||[;\n]""")
    private val ASSIGNMENT = Regex("""^[A-Za-z_][A-Za-z0-9_]*\+?=""")
    private val BLOCK = Regex("""^(?:for|foreach|function|if|while|until|case|switch|try|param)\b|<<|\$\(""")
    private val PREFIXES = setOf("sudo", "env", "time", "nohup", "exec", "command", "then", "do")
    private val SETUP = setOf("cd", "set", "export", "source", ".", ":", "true", "pushd", "popd", "set-location", "push-location", "pop-location", "unset", "shopt", "ulimit", "umask", "sleep", "[", "test")
    private val CONTROL = setOf("for", "while", "if", "until", "case", "fi", "done", "else", "elif", "esac", "exit", "return", "!")
}
