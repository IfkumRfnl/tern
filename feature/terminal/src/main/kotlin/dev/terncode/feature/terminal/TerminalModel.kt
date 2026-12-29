package dev.terncode.feature.terminal

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.get
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.words
import dev.terncode.feature.terminal.vt.Vt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where a terminal works. [worktree] is empty for the project's own folder. */
@Immutable
data class TerminalPlace(val threadId: String, val folder: String, val worktree: String)

@Immutable
data class TerminalInfo(val id: String, val label: String, val status: String, val isBusy: Boolean, val cwd: String = "") {
    val runs: Boolean get() = status == "running" || status == "starting"

    /** T3's switcher line: "Task running · src". */
    val line: String get() = listOf(statusWords(status, isBusy), folderName(cwd)).filter { it.isNotEmpty() }.joinToString(" · ")
}

enum class Phase { Opening, Running, Ended, Failed }

/** One terminal as this phone shows it. The engine is fed on one thread and read by the view, both under [lock]. */
@Stable
class TerminalSession internal constructor(
    private val calls: MachineCalls, private val place: TerminalPlace, val id: String, private val scope: CoroutineScope, private var launch: Launch? = null,
) {
    private val feeder = Dispatchers.Default.limitedParallelism(1)
    internal val lock = Any()
    private var quiet = true
    internal val vt = Vt(80, 24) { answer -> if (!quiet) write(answer, isReply = true) }
    var phase by mutableStateOf(Phase.Opening)
        private set
    var words by mutableStateOf("")
        private set
    var title by mutableStateOf("")
        private set

    /** As T3 does for a connection that may read terminals but not work them: `terminal.observe`, nothing typed. */
    var watching by mutableStateOf(false)
        private set

    /** The view shows the engine anew. Main thread. */
    internal var changed: () -> Unit = {}

    /** The shell this phone worked in ended (T3 `transitionTerminalLifecycle` "exit"); it is closed at the machine already. */
    internal var onExit: () -> Unit = {}
    private var wasRunning = false
    private var typed = false
    private val input = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)
    private var cols = 0
    private var rows = 0
    private var attached: Job? = null
    private var sizing: Job? = null
    private var sequence = -1L

    init {
        scope.launch {
            for (first in input) {
                var data = first.first
                // What is typed while a write is on its way goes out together.
                while (!first.second && data.length < MOST) {
                    val more = input.tryReceive().getOrNull() ?: break
                    if (more.second) {
                        send(data, false)
                        data = ""
                        send(more.first, true)
                        break
                    }
                    data += more.first
                }
                if (data.isNotEmpty()) send(data, first.second)
            }
        }
    }

    private suspend fun send(data: String, isReply: Boolean) {
        var at = 0
        while (at < data.length) {
            var end = minOf(at + MOST, data.length)
            if (end < data.length && data[end - 1].isHighSurrogate()) end--
            val part = data.substring(at, end)
            val answer = calls.ask("terminal.write", buildJsonObject {
                ids()
                put("data", part)
                if (isReply) put("reply", true)
            })
            if (!isReply) answer.trouble(calls.name)?.let { words = it }
            at = end
        }
    }

    private fun JsonObjectBuilder.ids() {
        put("threadId", place.threadId)
        put("terminalId", id)
    }

    /** Keys and words for the program. */
    fun write(data: String, isReply: Boolean = false) {
        if (data.isNotEmpty() && !watching && (phase == Phase.Running || isReply)) input.trySend(data to isReply)
    }

    /** Between the marks that keep a shell from running it line by line, when the program asked for them. */
    fun paste(text: String) {
        val clean = text.replace("\r\n", "\r").replace('\n', '\r').filter { it >= ' ' || it == '\r' || it == '\t' }
        write(if (synchronized(lock) { vt.bracketed }) "\u001b[200~$clean\u001b[201~" else clean)
    }

    /** The view has room for so many cells. */
    internal fun size(newCols: Int, newRows: Int) {
        val c = newCols.coerceIn(2, 1000)
        val r = newRows.coerceIn(1, 500)
        if (c == cols && r == rows) return
        // What is watched keeps the size it has at the machine.
        if (watching) return
        cols = c
        rows = r
        synchronized(lock) { vt.resize(c, r) }
        changed()
        if (attached == null) return attach(resume = false)
        sizing?.cancel()
        sizing = scope.launch {
            delay(SETTLE)
            calls.ask("terminal.resize", buildJsonObject {
                ids()
                put("cols", c)
                put("rows", r)
            })
        }
    }

    /** After it ended: a new shell in the same place. */
    fun again() {
        attached?.cancel()
        attach(resume = false)
    }

    /** A script to run here: a new shell with its environment, unless the view has not measured it yet. */
    internal fun relaunch(l: Launch) {
        launch = l
        typed = false
        if (attached != null) again()
    }

    private fun attach(resume: Boolean) {
        phase = Phase.Opening
        words = ""
        attached = scope.launch {
            var isBack = resume
            while (true) {
                var lost = false
                var turned = false
                if (watching) words = WATCHING
                calls.follow(if (watching) "terminal.observe" else "terminal.attach", if (watching) observing() else buildJsonObject {
                    ids()
                    put("cwd", place.folder)
                    if (place.worktree.isEmpty()) put("worktreePath", JsonNull) else put("worktreePath", place.worktree)
                    put("cols", cols)
                    put("rows", rows)
                    put("supportsSnapshotSequenceState", true)
                    put("maxHistoryBytes", HISTORY)
                    launch?.let { l ->
                        if (l.env.isNotEmpty()) put("env", buildJsonObject { for ((k, v) in l.env) put(k, v) })
                        put("stopOnSettle", l.stopOnSettle)
                    }
                    if (isBack) put("resume", true) else put("restartIfNotRunning", true)
                }, again = false).collect { t ->
                    when (t) {
                        is Told.Value -> take(t.value)
                        is Told.Refused -> turned = refused(t)
                        Told.Lost -> lost = true
                        else -> Unit
                    }
                }
                if (turned) continue
                if (!lost) break
                words = "${calls.name} is not there"
                calls.online.first { it }
                words = if (watching) WATCHING else ""
                isBack = true
            }
        }
    }

    /** True when it is to be watched instead. */
    private fun refused(t: Told.Refused): Boolean {
        if (isDenied(t) && !watching) {
            watching = true
            return true
        }
        phase = Phase.Failed
        words = if (isDenied(t)) "This connection does not have permission to view terminals." else t.words
        return false
    }

    private fun observing() = buildJsonObject {
        ids()
        put("supportsSnapshotSequenceState", true)
        put("maxHistoryBytes", HISTORY)
    }

    private suspend fun take(event: JsonElement) {
        when (event.text("type")) {
            "snapshot", "started", "restarted" -> snapshot(event["snapshot"])
            "output" -> {
                val n = event.long("sequence")
                if (n == null || n > sequence) {
                    if (n != null) sequence = n
                    feed(event.words("data"))
                }
            }
            "exited" -> {
                phase = Phase.Ended
                words = event.long("exitCode")?.let { if (it == 0L) "The shell has ended" else "The shell ended with $it" } ?: "The shell has ended"
                ended()
            }
            "closed" -> {
                phase = Phase.Ended
                words = "This terminal was closed"
                ended()
            }
            "error" -> {
                phase = Phase.Failed
                words = event.words("message")
            }
            "cleared" -> withContext(feeder) {
                synchronized(lock) {
                    vt.reset()
                    event.text("pendingControlSequence")?.let { vt.feed(it) }
                }
            }.also { changed() }
            "activity" -> grid(event)
        }
    }

    private suspend fun snapshot(s: JsonElement?) {
        sequence = s.long("sequence") ?: -1
        val history = s.words("history")
        withContext(feeder) {
            synchronized(lock) {
                quiet = true
                vt.reset()
                s.long("cols")?.let { c -> s.long("rows")?.let { r -> vt.resize(c.toInt(), r.toInt()) } }
            }
            chunks(history)
            synchronized(lock) {
                s.long("historySequenceState")?.let { vt.startWithin((it and 7).toInt()) }
                quiet = false
            }
        }
        val error = s.text("error")
        phase = when (s.text("status")) {
            "running", "starting" -> Phase.Running
            "error" -> Phase.Failed
            else -> Phase.Ended
        }
        words = error ?: if (phase == Phase.Ended) "The shell has ended" else if (watching) WATCHING else ""
        shown()
        if (phase == Phase.Running) {
            wasRunning = true
            // T3 `initialInput`: once, after the first snapshot of a shell sized to the view.
            val input = launch?.input
            if (!typed && !input.isNullOrEmpty() && !watching) {
                typed = true
                write(input)
            }
        } else if (phase == Phase.Ended) ended()
    }

    /** A shell that ran while this phone worked in it ended: it is closed, and the page moves on. Watching keeps it. */
    private fun ended() {
        if (!wasRunning || watching) return
        wasRunning = false
        scope.launch { calls.ask("terminal.close", buildJsonObject { ids() }) }
        onExit()
    }

    private fun grid(event: JsonElement) {
        val c = event.long("cols")?.toInt() ?: return
        val r = event.long("rows")?.toInt() ?: return
        synchronized(lock) { vt.resize(c, r) }
        changed()
    }

    private suspend fun feed(data: String) {
        withContext(feeder) { chunks(data) }
        shown()
    }

    /** In parts: a frame never waits for a flood. */
    private fun chunks(data: String) {
        var at = 0
        while (at < data.length) {
            val end = minOf(at + PART, data.length)
            synchronized(lock) { vt.feed(data.substring(at, end)) }
            at = end
        }
    }

    private fun shown() {
        val now = shortTitle(synchronized(lock) { vt.title })
        if (now != title) title = now
        changed()
    }

    /** As the view does it. */
    fun resizeForTest(cols: Int, rows: Int) = size(cols, rows)

    fun textForTest(): String = synchronized(lock) { vt.text(0, 0, vt.screen.lines.lastIndex, vt.cols - 1) }

    fun clear() {
        scope.launch { calls.ask("terminal.clear", buildJsonObject { ids() }).trouble(calls.name)?.let { words = it } }
    }

    internal suspend fun end(): String? = calls.ask("terminal.close", buildJsonObject {
        ids()
        put("deleteHistory", true)
    }).trouble(calls.name)

    private companion object {
        const val WATCHING = "Viewing terminal output."
        const val MOST = 32_768
        const val PART = 4_096
        const val HISTORY = 262_144
        const val SETTLE = 120L
    }
}

/** Refused for want of the `terminal:operate` scope (T3 RpcAuthorization.ts: `EnvironmentAuthorizationError`). */
internal fun isDenied(t: Told.Refused): Boolean = t.tag == "EnvironmentAuthorizationError" || "missing required scope" in t.words

/** A title that is a program's path: the program. */
internal fun shortTitle(title: String): String {
    val t = title.trim().removePrefix("Administrator: ")
    val isPath = t.startsWith("/") || t.length > 2 && t[1] == ':' && t[2] == '\\'
    return if (isPath && !t.contains(" - ")) t.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".exe") else t
}
