// The palette's thread actions follow T3 Code apps/mobile/src/features/keyboard/CommandPalette.tsx ("New thread in {project}",
// Go to file, Open terminal, Review changes, Copy PR link or thread, Share with guest, Move to project…, Continue on another
// machine) and packages/client-runtime/src/threadReference.ts at 678a906e (MIT, see NOTICE).
package dev.terncode.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import dev.terncode.calls.int
import dev.terncode.calls.text
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.feature.files.Place
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.search.HostAction
import dev.terncode.live.ThreadLinks
import dev.terncode.nav.Destination
import kotlinx.serialization.json.JsonArray

/** What the palette offers over the screen [under] it: a thread's actions, or nothing. Main thread. */
internal fun AppModel.paletteActions(under: Destination?, context: Context): List<HostAction> {
    val thread = under as? Destination.Thread ?: return emptyList()
    val backend = phone?.backend ?: return emptyList()
    val key = ThreadKey(thread.environmentId, thread.threadId)
    val env = key.environmentId
    val shell = backend.inbox.shell(key)
    val projectId = shell?.projectId ?: backend.inbox.row(key)?.project?.id
    val project = projectId?.let { id -> backend.projectList.value.firstOrNull { it.environmentId == env && it.id == id && !it.archived } }
    val folder = shell?.let { it.worktreePath ?: backend.projectPath(env, it.projectId) }.orEmpty()
    val place = folder.takeIf { it.isNotEmpty() }?.let { Place(env, it, key.threadId) }
    val none = { overlays?.toast("This thread's folder is not known yet"); Unit }
    return buildList {
        if (project != null) add(HostAction("newThread", "New thread in ${project.title}", listOf("new task", "chat", "create"), Icons.Compose) { stack.push(Destination.NewThread(env, project.id)) })
        add(HostAction("files", "Go to file", listOf("open", "files", "browse", "search"), Icons.File) { place?.let { stack.push(FilesFeature.tree(it)) } ?: none() })
        add(HostAction("terminal", "Open terminal", listOf("shell", "console"), Icons.Terminal) {
            place?.let { stack.push(TerminalFeature.of(it, shell?.worktreePath.orEmpty(), projectId.orEmpty())) } ?: none()
        })
        add(HostAction("review", "Review changes", listOf("diff", "git", "pull request"), Icons.Stack) { stack.push(Destination.Changes(env, key.threadId)) })
        add(HostAction("copyThreadReference", "Copy PR link or thread", listOf("reference", "clipboard"), Icons.Link) { copyReference(key, context) })
        // Share with guest, Move to project…, Continue on another machine: where the row's menu offers them.
        for (item in RowMenu(this@paletteActions, key, context).items().all) {
            val action = item as? MenuItem.Action ?: continue
            val words = PALETTE_ROW_ITEMS[action.text] ?: continue
            add(HostAction(action.text, action.text, words, action.icon ?: Icons.More, action.onClick))
        }
    }
}

/** T3 `resolveThreadReferenceCopyTarget`: the thread's pull request, else a link that opens the thread. */
private fun AppModel.copyReference(key: ThreadKey, context: Context) {
    val backend = phone?.backend
    val number = backend?.inbox?.row(key)?.marks?.pull?.number
    val links = backend?.inbox?.shell(key)?.pullRequests?.let { runCatching { it.parse() as? JsonArray }.getOrNull() }.orEmpty()
    val pull = links.lastOrNull { number != null && it.int("number") == number }?.text("url")
    val clip = context.getSystemService(ClipboardManager::class.java) ?: return
    clip.setPrimaryClip(ClipData.newPlainText(if (pull != null) "Pull request link" else "Thread", pull ?: ThreadLinks.hosted(key)))
    overlays?.toast(if (pull != null) "PR link copied" else "Thread copied")
}

private val PALETTE_ROW_ITEMS = mapOf(
    "Share with guest" to listOf("share", "guest", "invite", "link", "teammate"),
    "Move to project…" to listOf("move", "project", "workspace", "folder"),
    "Continue on another machine" to listOf("continue", "move", "hand off", "handoff", "machine", "environment"),
)
