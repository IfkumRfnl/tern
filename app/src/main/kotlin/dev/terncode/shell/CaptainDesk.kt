// What is asked and said follows T3 Code apps/mobile/src/features/threads/threadCaptainActions.ts and
// packages/client-runtime/src/state/captain.ts (makeCaptain, moveThreadsWithOneUndo, captainMoveMenu) at b8e36dc67 (MIT, see NOTICE).
package dev.terncode.shell

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.ToastAction
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.page.decide
import dev.terncode.design.page.tell
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.sync.ThreadAt
import dev.terncode.feature.settings.LinkAccess
import dev.terncode.feature.settings.LinkFlow
import dev.terncode.feature.settings.LinkTarget
import dev.terncode.feature.settings.link
import dev.terncode.live.Backend
import dev.terncode.live.CaptainMove
import dev.terncode.live.CaptainMoves
import dev.terncode.live.CaptainOrders
import dev.terncode.live.CaptainPaths
import dev.terncode.live.Moved
import dev.terncode.protocol.model.Captains
import dev.terncode.protocol.model.ShellThread
import kotlinx.coroutines.launch

/** What the user does with captains, wherever it is offered: makes one, ends one, moves threads to one and back. */
internal class CaptainDesk(private val app: AppModel, private val backend: Backend) {
    /** Machines whose captains take threads on other machines, and whose threads can go. */
    private val claims: Set<String> get() = backend.allCalls().filter { it.config.value.at("environment", "capabilities").flag("captainClaims") }.mapTo(HashSet()) { it.environmentId }

    /** Of a thread's menu. */
    fun items(key: ThreadKey, thread: ShellThread): List<MenuItem> = buildList {
        val isOn = CaptainOrders.isOn(backend.calls(key.environmentId))
        val takers = if (isOn) CaptainMoves.takers(ThreadAt(key.environmentId, thread), backend.inbox.captains.value, claims) else emptyList()
        if (takers.size == 1) add(item("Move to ${title(takers[0])}") { move(listOf(key), CaptainMove(takers[0].key, takes = true)) })
        if (takers.size > 1) add(item("Move to captain…") {
            app.overlays?.choose("Move to captain", takers.map { Choice(it.key, title(it), it.thread.captain?.status, Icons.Captain) }) { move(listOf(key), CaptainMove(it, takes = true)) }
        })
        // It has a row of its own only when its captain on another machine is gone.
        Captains.linkedCaptain(thread)?.let { (environment, id) -> add(item("Remove from captain") { move(listOf(key), CaptainMove(ThreadKey(environment, id), takes = false)) }) }
        if (thread.captain != null) add(item("Stop being captain") { app.scope.launch { role(key, false) } })
        else if (isOn && CaptainOrders.canBecome(thread)) add(item("Make captain") { make(key) })
    }

    private fun item(text: String, run: () -> Unit) = MenuItem.Action(text, Icons.Captain, onClick = run)

    private fun title(t: ThreadAt) = t.thread.title.ifEmpty { "Untitled thread" }

    fun make(key: ThreadKey) {
        app.scope.launch { makeNow(key) }
    }

    /** One in a group asks first whether the rest of the group moves to it. Whether the thread became a captain. */
    suspend fun makeNow(key: ThreadKey): Boolean {
        val overlays = app.overlays ?: return false
        fun others() = CaptainMoves.group(key, backend.inbox.state.value, claims, backend.inbox::shell)
        fun group() = backend.inbox.row(key)?.marks?.group
        val group = group()
        val offered = others()
        if (group == null || offered.isEmpty()) return role(key, true)
        val answer = overlays.decide("Move the rest of the group too?", CaptainMoves.groupWords(group.name, offered.size), listOf("Move threads", "Only this thread"))
        if (answer < 0 || !role(key, true)) return false
        // Only what the user was asked about and is still in that group.
        if (answer == 0 && group()?.id == group.id) others().filter { it in offered }.let { if (it.isNotEmpty()) move(it, CaptainMove(key, takes = true)) }
        return true
    }

    private suspend fun role(key: ThreadKey, on: Boolean): Boolean {
        val no = CaptainOrders.set(backend.calls(key.environmentId), key.threadId, on) ?: return true
        app.overlays?.tell(if (on) "Could not make this thread a captain" else "Could not turn this captain back into a thread", no)
        return false
    }

    /** One notice undoes every move that went through. */
    fun move(threads: List<ThreadKey>, move: CaptainMove) {
        app.scope.launch {
            val moved = send(threads, move)
            if (moved.isNotEmpty()) app.overlays?.toast(if (move.takes) "Moved to captain" else "Removed from captain", ToastAction("Undo") { app.scope.launch { send(moved, move.back) } })
        }
    }

    /** Those that moved. What one machine refused is said. */
    private suspend fun send(threads: List<ThreadKey>, move: CaptainMove): List<ThreadKey> {
        val results = CaptainMoves.send(threads, move, paths)
        results.firstNotNullOfOrNull { it as? Moved.Refused }?.let {
            app.overlays?.tell(if (move.takes) "Could not move the thread to the captain" else "Could not remove the thread from the captain", it.words)
        }
        return threads.filterIndexed { i, _ -> results[i] == Moved.Done }
    }

    private val paths = object : CaptainPaths {
        override suspend fun assign(thread: ThreadKey, move: CaptainMove): String? {
            val calls = backend.calls(thread.environmentId)
            return if (move.takes) CaptainOrders.assign(calls, thread.threadId, move.captain.threadId) else CaptainOrders.release(calls, thread.threadId, move.captain.threadId)
        }

        override suspend fun moveLinked(thread: ThreadKey, move: CaptainMove) = CaptainMoves.ask(backend.calls(move.captain.environmentId), thread, move)

        override suspend fun offerLink(captainOn: String, threadOn: String): Boolean {
            val overlays = app.overlays ?: return false
            val from = backend.calls(captainOn)
            val to = backend.calls(threadOn)
            if (overlays.decide("Link ${from.name} to ${to.name}?", CaptainMoves.linkWords(from.name, to.name), listOf("Link and move")) != 0) return false
            val flow = LinkFlow(backend::allCalls, backend::addressesOf, overlays)
            val target = LinkTarget(threadOn, to.name, backend.addressesOf(threadOn))
            val no = when {
                target.urls.isEmpty() -> "This app has no address for ${to.name} that another machine can reach."
                else -> flow.code(threadOn, LinkAccess.Full)?.let { link(from, target, LinkAccess.Full, it) ?: return true } ?: "Could not get a pairing code there"
            }
            if (overlays.decide("Could not link the machines", no, listOf("Link another way")) == 0) {
                val done: (LinkTarget) -> Unit = { t -> flow.access(t, LinkAccess.Full.wire) { access, code -> link(from, t, access, code) } }
                // The user moves the thread again once they are linked.
                if (target.urls.isEmpty()) flow.choose(from, emptySet(), to.name, done = done) else done(target)
            }
            return false
        }
    }
}
