// The thread's Terminal menu, after T3 Code apps/mobile/src/features/threads/ThreadGitControls.tsx (threadTerminalMenu) and
// ThreadRouteScreen.tsx (handleRunProjectScript, handleOpenNewTerminal) at 678a906e. MIT, see NOTICE.
package dev.terncode.shell

import dev.terncode.calls.Told
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.feature.files.Place
import dev.terncode.feature.projects.resolveScripts
import dev.terncode.feature.terminal.Launches
import dev.terncode.feature.terminal.ScriptRun
import dev.terncode.feature.terminal.TerminalInfo
import dev.terncode.feature.terminal.launchOf
import dev.terncode.feature.terminal.nextTerminalId
import dev.terncode.feature.terminal.scriptTerminalId
import dev.terncode.feature.terminal.terminalNumber
import java.util.UUID
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A project's scripts as the machine's settings resolve them (T3 `resolveProjectScripts`). */
internal fun scriptsOf(app: AppModel, environmentId: String, projectId: String): List<ScriptRun> {
    val backend = app.phone?.backend ?: return emptyList()
    val own = backend.projectList.value.firstOrNull { it.environmentId == environmentId && it.id == projectId }?.scripts.orEmpty()
    return resolveScripts(backend.catalog(environmentId).whole["settings"], projectId, own).map { ScriptRun(it.id, it.name, it.command, it.icon, it.stopOnSettle) }
}

private sealed interface Pick {
    class Script(val script: ScriptRun) : Pick
    class Open(val id: String) : Pick
    data object New : Pick
    data object Again : Pick
    data object None : Pick
}

/** Scripts, the thread's live terminals with their state, and a new one. */
internal fun terminalMenu(app: AppModel, place: Place, worktree: String, projectId: String) {
    val backend = app.phone?.backend ?: return
    val overlays = app.overlays ?: return
    app.scope.launch {
        // The machine's list of terminals, if it answers soon; without it a new one gets a unique name.
        val listed = withTimeoutOrNull(1_500) {
            backend.calls(place.environmentId).follow("subscribeTerminalMetadata", again = false).firstOrNull { it is Told.Value || it is Told.Refused || it == Told.Lost }
        }
        val sessions = (listed as? Told.Value)?.value.list("terminals")
            .filter { it.text("threadId") == place.threadId }
            .map { TerminalInfo(it.words("terminalId"), it.words("label").ifEmpty { terminalNumber(it.words("terminalId"))?.let { n -> "Terminal $n" } ?: it.words("terminalId") }, it.words("status"), it.flag("hasRunningSubprocess"), it.words("cwd")) }
        val known = listed is Told.Value
        val live = sessions.filter { it.runs }.sortedWith(compareBy({ terminalNumber(it.id) ?: Int.MAX_VALUE }, { it.id }))
        val scripts = scriptsOf(app, place.environmentId, projectId)
        val all = buildList<Choice<Pick>> {
            if (scripts.isEmpty()) add(Choice(Pick.None, "No project scripts", "This project has no saved scripts yet", Icons.Bolt))
            for (s in scripts) add(Choice(Pick.Script(s), s.name.ifEmpty { "Run script" }, s.command, s.shape))
            for (t in live) add(Choice(Pick.Open(t.id), t.label, t.line, Icons.Terminal))
            if (!known) add(Choice(Pick.Again, "Look for open terminals again", (listed as? Told.Refused)?.words ?: "${backend.calls(place.environmentId).name} did not say yet which are open", Icons.Refresh))
            add(Choice(Pick.New, "Open new terminal", "Start another shell for this thread", Icons.Plus))
        }
        val ids = sessions.map { it.id }
        val suffix = if (known) null else UUID.randomUUID().toString()
        overlays.choose("Terminal", all, find = false) { p ->
            val id = when (p) {
                Pick.None -> return@choose
                Pick.Again -> return@choose terminalMenu(app, place, worktree, projectId)
                is Pick.Open -> p.id
                Pick.New -> nextTerminalId(ids, suffix)
                is Pick.Script -> scriptTerminalId(ids, live.isNotEmpty(), suffix).also { id ->
                    Launches.stage(place.threadId, id, launchOf(p.script, backend.projectPath(place.environmentId, projectId).ifEmpty { place.folder }, worktree))
                }
            }
            app.stack.push(TerminalFeature.of(place, worktree, projectId, id))
        }
    }
}
