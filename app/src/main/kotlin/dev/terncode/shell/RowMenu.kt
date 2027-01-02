// The thread actions of a row's long-press menu follow T3 Code apps/mobile/src/features/threads/thread-list-v2-items.tsx
// (row menu and its handlers), ThreadWorkspaceSheet.tsx and useThreadWorkspace.ts (useCanMoveThreadWorkspace) and
// home/HomeRouteScreen.tsx (handleNewThreadOnBranch) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.int
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.page.Choice
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.inbox.ThreadMenu
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.row.BadgeKind
import dev.terncode.feature.settings.linksOn
import dev.terncode.live.Backend
import dev.terncode.live.GivenPlace
import dev.terncode.live.WebLinks
import dev.terncode.live.order
import dev.terncode.nav.Destination
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.ShellThread
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What a thread can do from its row besides what the inbox does itself; each only where its machine and the thread allow it. */
internal class RowMenu(private val app: AppModel, private val key: ThreadKey, private val context: Context) {
    private val backend: Backend? get() = app.phone?.backend
    private val env = key.environmentId
    private val id = key.threadId

    fun items(): ThreadMenu {
        val backend = backend ?: return ThreadMenu()
        val thread = backend.inbox.shell(key) ?: return ThreadMenu()
        val calls = backend.calls(env)
        val caps = calls.config.value.at("environment", "capabilities")
        val isChild = thread.lineage?.relationshipToParent == "subagent"
        // T3: no move while a turn runs or another move is under way.
        val canLeave = !isChild && thread.activeRunId == null && thread.handoff.let { h -> h == null || h.toString().contains("\"failed\"") }
        val grants = calls.grants.value
        val organize = buildList {
            if (canLeave && caps.flag("threadWorkspaceMoves") && thread.archivedAt == null && grants.may("threads.moveWorkspace")) add(item("Move to project…", Icons.Folder) { moveToProject(backend, calls, thread) })
            if (canTurnIntoProject(calls, thread)) {
                // T3 offers it greyed while a turn runs.
                val busy = thread.activeRunId != null
                add(MenuItem.Action("Turn into project", Icons.Folder, dimmed = busy) {
                    if (busy) app.overlays?.toast("This thread is working. Interrupt it first, then try again.") else turnIntoProject(calls)
                })
            }
            thread.branch?.let { branch -> add(item("New thread on $branch", Icons.Branch) { newOnBranch(backend, thread, branch) }) }
        }
        val handOff = buildList {
            if (canLeave && linksOn(calls) && caps.flag("threadImport") && grants.may("threadHandoff.start")) add(item("Continue on another machine", Icons.Laptop) { MoveThread(app, Destination.Thread(env, id)).choose(null) })
            if (guestsOn(calls) && grants.may("guestShare.create")) add(item("Share with guest", Icons.Share) { guestLink(calls) })
        }
        return ThreadMenu(
            item("Rename", Icons.Pencil) { rename(thread) }, item("Regenerate title", Icons.Refresh) { regenerate() }, organize, handOff,
            if (caps.flag("threadAutoSettleOptOut") && !isChild) item("Auto-settle…", Icons.Check) { autoSettle(calls, thread) } else null,
            CaptainDesk(app, backend).items(key, thread),
        )
    }

    private fun item(text: String, icon: IconShape, run: () -> Unit) = MenuItem.Action(text, icon, onClick = run)

    /** T3 `handleNewThreadOnBranch`: a new thread in the same folder, on the same branch. */
    private fun newOnBranch(backend: Backend, thread: ShellThread, branch: String) {
        val path = thread.worktreePath ?: backend.projectPath(env, thread.projectId)
        if (path.isNotEmpty()) backend.givenPlace = GivenPlace(ProjectRef(env, thread.projectId), path, branch)
        app.stack.push(Destination.NewThread(env, thread.projectId))
    }

    private fun rename(thread: ShellThread) {
        app.overlays?.ask("Rename thread", "Title", "Rename", start = thread.title, about = "Leave it empty for a title that T3 makes up.", mayBeEmpty = true) { title ->
            backend?.inbox?.rename(key, title)
        }
    }

    /** T3 `regenerateThreadTitle`. */
    private fun regenerate() {
        val backend = backend ?: return
        backend.on(env, { backend.notice("The machine is not there") }) { machine ->
            runCatching { machine.submit(Payloads.regenerateTitle(id)) }.onFailure { backend.notice("That could not be saved") }
        }
    }

    /** T3 `canTurnThreadIntoProject`: a thread without a project that already has its own folder, on a server that can promote it. */
    private fun canTurnIntoProject(calls: MachineCalls, thread: ShellThread): Boolean {
        if (thread.worktreePath == null) return false
        val config = calls.config.value
        if (!config.at("environment", "capabilities").flag("threadProjectFromScratch")) return false
        val scratch = config.text("scratchWorkspaceRoot")?.trimEnd('/', '\\') ?: return false
        return backend?.projectPath(env, thread.projectId)?.trimEnd('/', '\\') == scratch
    }

    /** T3 `turnThreadIntoProject`. */
    private fun turnIntoProject(calls: MachineCalls) {
        if (!calls.grants.value.may("projects.createFromThread")) return app.overlays?.toast("This connection cannot change threads.").let { }
        app.scope.launch {
            val answer = calls.ask("projects.createFromThread", buildJsonObject { put("threadId", id) }, 60_000)
            answer.trouble(calls.name)?.let { app.overlays?.toast("Could not turn thread into a project. $it") }
        }
    }

    private fun guestsOn(calls: MachineCalls) = (calls.config.value.at("settings")?.at("guestSharingEnabled") as? JsonPrimitive)?.booleanOrNull == true

    /** A new link ends any earlier one; the thread screen says who is a guest now. */
    private fun guestLink(calls: MachineCalls) {
        app.scope.launch {
            app.overlays?.toast("Making a link…")
            val answer = calls.ask("guestShare.create", buildJsonObject { put("threadId", id) })
            val url = answer.value.text("url") ?: return@launch app.overlays?.toast(answer.trouble(calls.name) ?: "No link came") ?: Unit
            app.overlays?.choose("Guest link", listOf(Choice(true, "Share it", "To one person, for 24 hours", Icons.Share), Choice(false, "Copy it", url, Icons.Copy))) { share ->
                if (share) runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                else context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Guest link", url))
            }
        }
    }

    /** T3 `ThreadWorkspaceSheet` in project mode: another project of the machine, or none. The files stay where they are. */
    private fun moveToProject(backend: Backend, calls: MachineCalls, thread: ShellThread) {
        val scratch = calls.config.value.text("scratchWorkspaceRoot")?.trimEnd('/', '\\')
        val projects = backend.projectList.value.filter { p ->
            p.environmentId == env && !p.archived && p.folder.trimEnd('/', '\\') != scratch && (p.id != thread.projectId || thread.worktreePath != null)
        }
        val choices = projects.map { Choice<String?>(it.id, it.title, it.folder, Icons.Folder, mark = it.mark) } + Choice<String?>(null, "Continue without project", "In an empty folder; the conversation stays", Icons.Close)
        app.overlays?.choose("Move thread to project", choices) { projectId ->
            app.scope.launch {
                val answer = calls.ask("threads.moveWorkspace", moveWorkspace(id, projectId))
                app.overlays?.toast(answer.trouble(calls.name) ?: if (projectId == null) "It goes on without a project" else "Moved to ${projects.first { it.id == projectId }.title}")
            }
        }
    }

    /** T3's Auto-settle behavior: Follow settings, or Never for this thread. */
    private fun autoSettle(calls: MachineCalls, thread: ShellThread) {
        val never = thread.autoSettleDisabledAt != null
        val choices = listOf(Choice(true, "Follow settings", if (!never) "Now" else null, Icons.Check), Choice(false, "Never", if (never) "Now" else null, Icons.Close))
        app.overlays?.choose("Auto-settle", choices) { on ->
            app.scope.launch { app.overlays?.toast(calls.order("thread.auto-settle.set", id) { put("enabled", on) } ?: if (on) "It settles by itself" else "It stays until you settle it") }
        }
    }
}

/**
 * T3's row badges: the pull request opens as the app opens its link, a linked issue too, of several the one the user
 * picks (T3 #63184); what cannot be found here opens the thread.
 */
internal fun AppModel.openBadge(key: ThreadKey, kind: BadgeKind) {
    val backend = phone?.backend ?: return
    val env = key.environmentId
    val number = backend.inbox.row(key)?.marks?.pull?.number
    val thread = backend.inbox.shell(key)
    val links = when (kind) {
        BadgeKind.Pull -> thread?.pullRequests.items()
            .ifEmpty { listOf(thread?.linkedPullRequest, thread?.branchPullRequest).mapNotNull { raw -> raw?.let { runCatching { it.parse() }.getOrNull() } } }
            .filter { it.int("number") == number }
        BadgeKind.Issue -> thread?.issues.items()
        else -> emptyList()
    }
    fun open(link: JsonElement?) {
        val to = link.text("url")?.let { WebLinks.destination(backend, env, link.text("projectId") ?: thread?.projectId.orEmpty(), it) }
        stack.push(to ?: Destination.Thread(env, key.threadId))
    }
    if (kind != BadgeKind.Issue || links.size < 2) return open(links.lastOrNull())
    // The repository only where they are from several.
    val isOne = links.all { it.text("scope") == links[0].text("scope") }
    overlays?.choose("${links.size} issues", links.map { i ->
        val shown = i.text("displayKey") ?: i.text("key").orEmpty()
        val scope = i.text("scope").orEmpty()
        Choice(i, i.text("title") ?: shown, if (isOne || shown.startsWith("$scope-")) shown else "$scope $shown", Icons.Issue)
    }) { open(it) }
}

private fun RawJson?.items(): List<JsonElement> = this?.let { runCatching { it.parse() as? JsonArray }.getOrNull() }.orEmpty()

/** T3 `threads.moveWorkspace`: to a project of the machine, or [projectId] null for none (an empty folder). */
internal fun moveWorkspace(threadId: String, projectId: String?): JsonObject = buildJsonObject {
    put("threadId", threadId)
    putJsonObject("target") {
        if (projectId == null) put("type", "scratch")
        else {
            put("type", "project")
            put("projectId", projectId)
        }
    }
}
