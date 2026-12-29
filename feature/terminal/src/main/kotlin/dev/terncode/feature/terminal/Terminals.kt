package dev.terncode.feature.terminal

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.words
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement

/** The terminals of a thread. They go on when this is closed. Main thread. */
@Stable
class TerminalModel(private val calls: MachineCalls, val place: TerminalPlace, start: String, private val tell: (String) -> Unit, main: CoroutineContext = Dispatchers.Main.immediate) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val infos = mutableStateMapOf<String, TerminalInfo>()
    private val sessions = HashMap<String, Pair<TerminalSession, CoroutineScope>>()
    var isKnown by mutableStateOf(false)
        private set
    private var opened by mutableStateOf<TerminalSession?>(null)
    val session: TerminalSession? get() = opened

    /** Ones that this screen opened, also when the machine does not list them yet. */
    var count by mutableIntStateOf(0)
        private set

    /** The shell ended and no other runs: the page leaves (T3 `useTerminalExitNavigation`) once it is in front. */
    var gone by mutableStateOf(false)
        private set
    private val closing = HashSet<String>()

    val all: List<TerminalInfo>
        get() {
            val own = opened?.let { listOf(infos[it.id] ?: TerminalInfo(it.id, labelOf(it.id), "starting", false)) }.orEmpty()
            return (infos.values.filter { it.runs } + own).distinctBy { it.id }.sortedWith(compareBy({ numberOf(it.id) }, { it.id }))
        }

    init {
        scope.launch {
            calls.follow("subscribeTerminalMetadata").collect { t ->
                if (t is Told.Value) take(t.value)
                if (t is Told.Refused) tell(t.words)
                if (opened == null && isKnown && !gone) open(start.ifEmpty { infos.values.filter { it.runs }.minByOrNull { numberOf(it.id) }?.id ?: "term-1" })
            }
        }
    }

    private fun take(event: JsonElement) {
        fun put(t: JsonElement) {
            if (t.text("threadId") == place.threadId) {
                infos[t.words("terminalId")] = TerminalInfo(t.words("terminalId"), t.words("label").ifEmpty { labelOf(t.words("terminalId")) }, t.words("status"), t.flag("hasRunningSubprocess"), t.words("cwd"))
            }
        }
        when (event.text("type")) {
            "snapshot" -> {
                infos.clear()
                event.list("terminals").forEach(::put)
                isKnown = true
            }
            "upsert" -> event["terminal"]?.let(::put)
            "remove" -> if (event.text("threadId") == place.threadId) infos.remove(event.words("terminalId"))
        }
    }

    /** Opens it, with the launch staged for it ([Launches]) when there is one. */
    fun open(id: String) {
        val launch = Launches.take(place.threadId, id)
        val known = sessions[id]?.first
        opened = if (known != null) known.also { s -> launch?.let(s::relaunch) } else {
            val own = CoroutineScope(SupervisorJob(scope.coroutineContext[Job]) + scope.coroutineContext.minusKey(Job))
            TerminalSession(calls, place, id, own, launch).also { s ->
                s.onExit = { exited(s) }
                sessions[id] = s to own
            }
        }
        count++
    }

    /** A new one. */
    fun openNew() = open(nextTerminalId(infos.keys + sessions.keys))

    /** T3 `handleRunProjectScript`: in the first terminal when none runs, else in a new one, with the project's environment. */
    fun run(script: ScriptRun, root: String) {
        val id = scriptTerminalId(infos.keys + sessions.keys, all.any { it.runs })
        Launches.stage(place.threadId, id, launchOf(script, root.ifEmpty { place.folder }, place.worktree))
        open(id)
    }

    /** T3 `previousLiveTerminalId`: to the live one below it, else the page leaves. */
    private fun exited(s: TerminalSession) {
        if (s.id in closing) return
        val next = previousLive(all, s.id)
        sessions.remove(s.id)?.second?.cancel()
        infos.remove(s.id)
        if (next != null) open(next) else {
            if (opened === s) opened = null
            gone = true
        }
    }

    fun close(s: TerminalSession, then: () -> Unit) {
        closing += s.id
        scope.launch {
            val why = s.end()
            if (why != null) {
                closing -= s.id
                return@launch tell(why)
            }
            sessions.remove(s.id)?.second?.cancel()
            infos.remove(s.id)
            val next = all.firstOrNull { it.id != s.id }
            if (next == null) then() else open(next.id)
        }
    }

    override fun close() = scope.cancel()

    internal companion object {
        fun numberOf(id: String): Int = terminalNumber(id) ?: Int.MAX_VALUE
        fun labelOf(id: String): String = terminalNumber(id)?.let { "Terminal $it" } ?: id
    }
}
