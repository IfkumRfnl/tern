package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.cards.AgentsPage
import dev.terncode.feature.cards.CaptainThread
import dev.terncode.feature.cards.CaptainThreadsHost
import dev.terncode.feature.cards.CaptainThreadsPage
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.live.Backend
import dev.terncode.live.CaptainMove
import dev.terncode.live.LiveAgents
import dev.terncode.live.LiveCaptain
import dev.terncode.live.order
import dev.terncode.live.pullLinks
import dev.terncode.nav.Destination
import dev.terncode.sync.ServerClock
import kotlinx.coroutines.launch

/** The agents of a thread: `Agents/environment/thread`. */
internal class AgentsFeature(private val app: AppModel) : Feature {
    private val open = Opened<LiveAgents>(app)
    private val captains = Opened<LiveCaptain>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val overlays = app.overlays ?: return
        val backend = app.phone?.backend ?: return
        if (backend.inbox.shell(ThreadKey(to[0], to[1]))?.captain != null) {
            val live = captains.of(to) { LiveCaptain(backend, ThreadKey(to[0], to[1])) }
            return CaptainThreadsPage(theme, live.threads, remember(to, onBack) { Threads(ThreadKey(to[0], to[1]), backend, onBack) { open(to, it.environmentId, it.id, it.place, it.title) } }, onBack)
        }
        val source = open.of(to) { LiveAgents(backend, ThreadKey(to[0], to[1])) }
        AgentsPage(theme, source, overlays, { machine, thread, place, title -> open(to, machine, thread, place, title) }, onBack)
    }

    private inner class Threads(private val captain: ThreadKey, private val backend: Backend, private val onBack: () -> Unit, private val show: (CaptainThread) -> Unit) : CaptainThreadsHost {
        override val clockAhead get() = ServerClock.offset(captain.environmentId)

        private fun keyOf(t: CaptainThread) = ThreadKey(t.environmentId.ifEmpty { captain.environmentId }, t.id)

        /** One that asks is answered in the captain's chat. */
        override fun open(thread: CaptainThread) {
            if (!thread.asks) return show(thread)
            app.captainPicks.pick("${captain.environmentId}/${captain.threadId}", keyOf(thread).let { "${it.environmentId}/${it.threadId}" })
            val chat = Destination.Thread(captain.environmentId, captain.threadId)
            onBack()
            if (app.stack.staying.none { it.value == chat }) app.stack.push(chat)
        }

        override fun menu(thread: CaptainThread, at: Rect) {
            val key = keyOf(thread)
            app.overlays?.openMenu(at, buildList {
                if (thread.canLeave) add(MenuItem.Action("Remove from captain", Icons.Captain) { CaptainDesk(app, backend).move(listOf(key), CaptainMove(captain, takes = false)) })
                if (thread.canDelete) add(MenuItem.Action("Delete", Icons.Trash, danger = true) { confirmDelete(thread, key, at) })
            })
        }

        private fun confirmDelete(thread: CaptainThread, key: ThreadKey, at: Rect) {
            app.overlays?.openMenu(at, listOf(
                MenuItem.Action("Delete", Icons.Trash, "“${thread.title.take(40)}” goes for good, with its terminal history", danger = true) {
                    app.scope.launch { backend.calls(key.environmentId).order("thread.delete", key.threadId)?.let { app.overlays?.toast(it) } }
                },
                MenuItem.Action("Keep it", Icons.Close) { },
            ), MenuPlace(head = "Delete thread?"))
        }

        override fun openPull(thread: CaptainThread) {
            val t = backend.inbox.shell(keyOf(thread)) ?: return
            pullLinks(captain.environmentId, t.projectId, t.pullRequests).firstOrNull { it.key.number == thread.pull }?.let { app.stack.push(Destination.At(FeatureKey.PullRequests, *it.key.args())) }
        }
    }

    private fun open(to: Destination.At, machine: String, thread: String, place: String, title: String) {
        app.stack.push(if (machine.isEmpty() || machine == to[0]) Destination.Thread(to[0], thread) else if (app.phone?.backend?.machine(machine) != null) Destination.Thread(machine, thread) else Destination.At(FeatureKey.Linked, to[0], machine, thread, place.ifEmpty { "another machine" }, title))
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit
}

/** What the screens of one feature have open: kept while its place is on the stack, so an activity that is made anew asks for nothing. Main thread. */
internal class Opened<T : AutoCloseable>(private val app: AppModel) {
    private val all = HashMap<Destination, T>()

    @Composable
    fun of(at: Destination, make: () -> T): T {
        val it = remember(at) { all.getOrPut(at, make) }
        DisposableEffect(at) { onDispose { if (app.stack.staying.none { e -> e.value == at }) all.remove(at)?.close() } }
        return it
    }
}
