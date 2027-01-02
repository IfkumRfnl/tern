// What the goal pill sends follows T3 Code apps/mobile/src/state/use-thread-composer-state.ts (onSendCommand), and the
// Stop of an agent packages/client-runtime/src/operations/commands.ts (interruptThreadTurn), at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.trouble
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.sync.OutgoingText
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.composer.sync.Selections
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.model.AgentCard
import dev.terncode.feature.thread.model.AgentsPill
import dev.terncode.feature.thread.model.AskingChild
import dev.terncode.feature.thread.model.BackgroundList
import dev.terncode.feature.thread.model.BarInputs
import dev.terncode.feature.thread.model.Bars
import dev.terncode.feature.thread.model.CaptainBar
import dev.terncode.feature.thread.model.CaptainChat
import dev.terncode.feature.thread.model.ChildInputs
import dev.terncode.feature.thread.model.Goal
import dev.terncode.feature.thread.model.GoalOrder
import dev.terncode.feature.thread.model.Goals
import dev.terncode.feature.thread.model.Lifecycle
import dev.terncode.feature.thread.model.LineOrder
import dev.terncode.feature.thread.model.StatusLine
import dev.terncode.feature.thread.model.ThreadBars
import dev.terncode.feature.thread.model.TurnAgents
import dev.terncode.feature.thread.model.WatchedPull
import dev.terncode.feature.thread.model.millis
import dev.terncode.protocol.model.CaptainCounts
import dev.terncode.protocol.model.Captains
import dev.terncode.protocol.model.Subagent
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.thread.ThreadData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The bars above a thread's run strip: its goal and the children that ask, read from the machine's shell as it changes,
 * and the turn's agents, from the thread. [changed] is told when the shell's part is new; any thread.
 */
internal class LiveBars(private val backend: Backend, private val key: ThreadKey, private val scope: CoroutineScope, private val changed: () -> Unit) : AutoCloseable {
    /** What the shell says of the thread. */
    private data class Shelled(val goal: Goal? = null, val driver: String? = null, val asking: Boolean = false, val children: List<AskingChild> = emptyList(), val lines: LineInputs = LineInputs(), val watched: List<WatchedPull> = emptyList(), val counts: CaptainCounts? = null, val runBy: CaptainBar? = null)

    @Volatile
    private var shelled = Shelled()
    private val lines = LiveLines(backend, key, scope, changed)
    private val gone = GoneChildren(backend, key, changed)

    // Of the caller's lock ([of] is asked under the thread's).
    private var rosterOf: Any? = null
    private var runsOf: Any? = null
    private var goneOf: Any? = null
    private var agents: Pair<AgentsPill?, List<AgentCard>> = null to emptyList()

    // The same for the background work: a thread's items are looked through only when one of these is another.
    private var workOf: List<Any?> = emptyList()
    private var work = BackgroundList()

    /** The run a Stop of the background work names on a machine without `thread.stop`. */
    @Volatile
    private var stopRun: String? = null

    // Of the machine's thread.
    private var isOver = false
    private val open = ArrayList<AutoCloseable>()

    private val watcher = object : MachineWatcher {
        override fun shell(machine: Machine, state: ShellState, change: ShellChange) = read(machine)
        override fun catalog(machine: Machine) = read(machine)
    }

    /** Once the thread can be told. */
    fun start() {
        backend.on(key.environmentId, {}) { machine ->
            if (isOver) return@on
            open += machine.watch(watcher)
            read(machine)
            // What captains and their threads do is known over all machines together.
            val watching = scope.launch { backend.inbox.captains.map { it.captains[key]?.work to it.above(key) }.distinctUntilChanged().collect { backend.on(key.environmentId, {}) { if (!isOver) read(it) } } }
            open += AutoCloseable { watching.cancel() }
        }
    }

    private fun read(machine: Machine) {
        gone.read(machine)
        val threads = machine.shell.data?.threads
        val me = threads?.firstOrNull { it.id == key.threadId }
        val lined = me?.let(lines::read)
        val fleet = backend.inbox.captains.value
        val next = if (threads == null || me == null || lined == null) Shelled() else Shelled(
            goal = me.goal?.let { raw -> runCatching { Goals.parse(raw.parse()) }.getOrNull() },
            driver = machine.catalog.driver(me.modelSelection.instanceId),
            asking = me.pendingRuntimeRequest?.kind.let { it != null && it != "auth_refresh" },
            children = ChildInputs.of(threads, key.threadId),
            lines = lined,
            watched = if (lined.background.any { it.id.startsWith(WatchedPull.TASK) }) watchedPulls(me.pullRequests) else emptyList(),
            counts = if (me.captain == null) null else fleet.captains[key]?.work?.counts ?: Captains.counts(me, emptyList()),
            runBy = fleet.above(key)?.let { CaptainBar(it.environmentId, it.thread.id, it.thread.title.ifEmpty { "Captain" }, Captains.canLeave(me, it.thread.id)) },
        )
        if (next == shelled) return
        shelled = next
        changed()
    }

    /** Under the thread's lock. [stopping]: a Stop of the run was asked for. */
    fun of(data: ThreadData?, stopping: Boolean): ThreadBars {
        val records = data?.records
        if (records == null) {
            agents = null to emptyList()
            rosterOf = null
            runsOf = null
        } else if (records.subagents !== rosterOf || records.runs !== runsOf || gone.mark !== goneOf) {
            if (records.subagents !== rosterOf) gone.of(records.subagents)
            goneOf = gone.mark
            rosterOf = records.subagents
            runsOf = records.runs
            val turn = TurnAgents.roster(records.runs, gone.without(records.subagents))
            agents = TurnAgents.pill(turn) to TurnAgents.cards(turn)
        }
        val s = shelled
        val busy = records?.runs?.let(TurnAgents::busy) ?: false
        stopRun = records?.runs?.let(BackgroundStop::runOf)
        val bars = Bars.of(BarInputs(s.goal, s.driver, busy, stopping, s.asking, s.children, agents.first, agents.second, ThreadStatusWords.connection(backend, key.environmentId), ThreadStatusWords.extension(data), s.runBy))
        val merged = records?.let { Lifecycle.mergedBack(key.threadId, it.contextTransfers, it.runs) }
        captainLine(data, s)?.let { mine ->
            // Its threads are told of by the line and by their cards, not as helpers of the turn.
            return bars.copy(child = null, isCaptain = true, lines = mine + listOfNotNull(merged) + lines.lines(s.lines).filter { it.order != LineOrder.StopBackground }, background = work(s, data))
        }
        // The background line tells of the same agents once the turn is over.
        val working = if (s.lines.background.any { it.kind == "subagent" }) null else TurnAgents.line(agents.first)
        return bars.copy(lines = listOfNotNull(merged, working) + lines.lines(s.lines), background = work(s, data))
    }

    /** For a captain, what it or its threads do; empty when there is nothing to say. Null for any other thread. */
    private fun captainLine(data: ThreadData?, s: Shelled): List<StatusLine>? {
        val captain = data?.thread?.captain ?: return null
        return listOfNotNull(CaptainChat.line(data.items, millis(captain.promotedAt) ?: 0, data.records.runs, s.counts ?: CaptainCounts()))
    }

    private fun work(s: Shelled, data: ThreadData?): BackgroundList {
        if (s.lines.background.isEmpty()) return BackgroundList()
        val of = listOf(s, data?.items, data?.records?.subagents)
        if (of.size != workOf.size || of.indices.any { of[it] !== workOf[it] }) {
            workOf = of
            work = BackgroundList.of(s.lines.background, data?.items.orEmpty(), data?.records?.subagents.orEmpty(), s.children, s.watched)
        }
        return work
    }

    /** The action of a line at the end of the thread. */
    fun line(order: LineOrder) = lines.act(order, shelled.lines, stopRun)

    /** `/goal resume` or `/goal clear`, as a message of its own with the thread's own model: the draft stays. */
    fun goal(order: GoalOrder, data: ThreadData?) {
        val thread = data?.thread ?: return backend.notice("Could not update goal: the thread is not loaded yet")
        backend.on(key.environmentId, { backend.notice("The machine is not there") }) { machine ->
            try {
                machine.submit(Payloads.message(key.threadId, OutgoingText(order.command, Selections.of(thread.modelSelection), SendMode.Start)))
            } catch (_: Exception) {
                backend.notice("Could not update goal")
            }
        }
    }

    fun stopAgent(agentId: String, data: ThreadData?) {
        val agent = data?.records?.subagents?.firstOrNull { it.id == agentId } ?: return backend.notice("It is not there any more")
        scope.launch { stopSubagent(backend, key.environmentId, agent)?.let { backend.notice("Could not stop agent: $it") } }
    }

    override fun close() {
        lines.close()
        backend.on(key.environmentId, {}) {
            isOver = true
            open.forEach(AutoCloseable::close)
            open.clear()
        }
    }
}

/**
 * Stops one agent; null when the machine took it, else what the user is told. An app-owned task is ended by its parent and
 * its own thread is stopped too, as it may not know; a workflow has its own call.
 */
internal suspend fun stopSubagent(backend: Backend, environmentId: String, agent: Subagent): String? {
    val calls = backend.calls(environmentId)
    val run = agent.runId
    if (agent.workflow == null) {
        val no = if (run == null) null else calls.order("subagent.stop", agent.threadId) {
            put("runId", run)
            put("subagentId", agent.id)
        }
        // An older machine knows only the child's stop.
        val child = agent.childThreadId?.takeIf { agent.origin == "app_owned" } ?: return no
        return calls.order("thread.stop", child)
    }
    return calls.ask("orchestration.stopWorkflow", buildJsonObject {
        put("threadId", agent.threadId)
        put("subagentId", agent.id)
    }).trouble(calls.name)
}
