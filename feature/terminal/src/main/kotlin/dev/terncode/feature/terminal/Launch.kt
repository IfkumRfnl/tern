// Project script launches and terminal ids, after T3 Code packages/shared/src/projectScripts.ts, packages/shared/src/terminalLabels.ts
// and apps/mobile/src/features/terminal/terminalMenu.ts, terminalLaunchContext.ts at 678a906e. MIT, see NOTICE.
package dev.terncode.feature.terminal

import androidx.compose.runtime.Immutable
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons

/** How a terminal is opened for a script: [env] for the shell, [input] typed once it runs, [stopOnSettle] as the script says. */
@Immutable
data class Launch(val env: Map<String, String>, val input: String, val stopOnSettle: Boolean)

/** A project script as a terminal runs it. */
@Immutable
data class ScriptRun(val id: String, val name: String, val command: String, val icon: String, val stopOnSettle: Boolean) {
    /** The kind the project gave it (T3 `ProjectScriptIcon`). */
    val shape: IconShape
        get() = when (icon) {
            "play" -> Icons.Play
            "test" -> Icons.Flask
            "lint" -> Icons.Plan
            "configure" -> Icons.Gear
            "build" -> Icons.Cube
            "debug" -> Icons.Bug
            else -> Icons.Bolt
        }
}

/** T3 `stagePendingTerminalLaunch`: what the next opening of a terminal starts with. Main thread. */
object Launches {
    private val pending = HashMap<String, Launch>()

    fun stage(threadId: String, terminalId: String, launch: Launch) {
        pending["$threadId/$terminalId"] = launch
    }

    internal fun take(threadId: String, terminalId: String): Launch? = pending.remove("$threadId/$terminalId")
}

/** T3 `projectScriptRuntimeEnv`. */
fun scriptEnv(root: String, worktree: String): Map<String, String> = buildMap {
    put("T3CODE_PROJECT_ROOT", root)
    if (worktree.isNotEmpty()) put("T3CODE_WORKTREE_PATH", worktree)
}

/** T3 `projectScriptTerminalInput`: the leading space keeps it out of shell history. */
fun scriptInput(command: String): String = " $command\r"

fun launchOf(script: ScriptRun, root: String, worktree: String) = Launch(scriptEnv(root, worktree), scriptInput(script.command), script.stopOnSettle)

private val Numbered = Regex("^term(?:inal)?-(\\d+)(?:-[\\da-f]{8}(?:-[\\da-f]{4}){3}-[\\da-f]{12})?$", RegexOption.IGNORE_CASE)

/** T3 `terminalNumber`. */
fun terminalNumber(id: String): Int? = Numbered.find(id)?.groupValues?.get(1)?.toIntOrNull()

/** T3 `nextTerminalId`; [suffix] when the machine's list is not known, so an unseen one is not taken over. */
fun nextTerminalId(existing: Collection<String>, suffix: String? = null): String {
    val used = existing.mapNotNullTo(HashSet()) { terminalNumber(it) }
    var n = 1
    while (n in used) n++
    return "term-$n" + (suffix?.let { "-$it" } ?: "")
}

/** T3 `resolveProjectScriptTerminalId`: the first terminal when none runs, else a new one. */
fun scriptTerminalId(existing: Collection<String>, hasRunning: Boolean, suffix: String? = null): String =
    if (!hasRunning && suffix == null) "term-1" else nextTerminalId(existing, suffix)

/** T3 `getTerminalStatusLabel`. */
fun statusWords(status: String, busy: Boolean): String = when (status) {
    "running" -> if (busy) "Task running" else "Ready"
    "starting" -> "Starting"
    "exited" -> "Exited"
    "error" -> "Error"
    else -> "Not started"
}

/** T3 `basename` (terminalMenu.ts): a backslash splits only a Windows path. */
fun folderName(path: String): String {
    if (path.isEmpty()) return ""
    if (Regex("^[A-Za-z]:[\\\\/]").containsMatchIn(path) || path.startsWith("\\\\")) return path.trimEnd('\\', '/').substringAfterLast('\\').substringAfterLast('/')
    val p = path.trimEnd('/')
    return if (p.isEmpty()) "/" else p.substringAfterLast('/')
}

/** T3 `previousLiveTerminalId`: the live one just below the one that ended, else the first; null when none is left. */
fun previousLive(all: List<TerminalInfo>, ended: String): String? {
    val live = all.filter { it.id != ended && it.runs }.sortedWith(compareBy({ terminalNumber(it.id) ?: Int.MAX_VALUE }, { it.id }))
    if (live.isEmpty()) return null
    val endedAt = terminalNumber(ended) ?: Int.MAX_VALUE
    return (live.lastOrNull { (terminalNumber(it.id) ?: Int.MAX_VALUE) < endedAt } ?: live.first()).id
}
