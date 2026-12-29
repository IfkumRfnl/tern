package dev.terncode.live

import androidx.compose.runtime.Immutable
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.words
import dev.terncode.diff.Patch
import dev.terncode.diff.PatchReader
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.review.ChangesSource
import dev.terncode.feature.review.ChangesState
import dev.terncode.feature.review.RepositoryGroup
import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.RunStatus
import dev.terncode.sync.ThreadDiff
import dev.terncode.sync.thread.ThreadData
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What of the changes is shown. */
@Immutable
internal sealed interface ChangesPart {
    val title: String

    data object Thread : ChangesPart {
        override val title get() = "This thread"
    }

    data object Uncommitted : ChangesPart {
        override val title get() = "Uncommitted"
    }

    data object Branch : ChangesPart {
        override val title get() = "Changes"
    }

    /** [repositories]: those beside the thread's folder that it changed; [unlisted]: of them, those whose changes cannot be shown. */
    data class Turn(val number: Int, val files: Int, val repositories: List<String> = emptyList(), val unlisted: List<String> = emptyList()) : ChangesPart {
        override val title get() = "Turn $number"
    }
}

/**
 * The changes of a thread: what its turns changed, what its folder has that is not committed, what its branch has, one
 * turn. What the thread changed follows the thread by itself; the rest is read when it is asked for.
 */
internal class LiveChanges(
    private val backend: Backend, private val key: ThreadKey, start: ChangesPart = ChangesPart.Thread,
    /** What shows when [start] cannot be read (no git folder), until a part is picked: T3 falls back to its next section. */
    @Volatile private var standIn: ChangesPart? = null,
    private val calls: MachineCalls = backend.calls(key.environmentId),
) : ChangesSource, AutoCloseable {
    private val flow = MutableStateFlow<ChangesState>(ChangesState.Loading)
    private val scope = CoroutineScope(Dispatchers.Default)
    override val state: StateFlow<ChangesState> get() = flow
    private val name: String get() = backend.inbox.environment(key.environmentId)?.name ?: "The machine"

    private val partFlow = MutableStateFlow(start)
    val part: StateFlow<ChangesPart> get() = partFlow
    private val turnFlow = MutableStateFlow<List<ChangesPart.Turn>>(emptyList())

    /** The latest first. */
    val turns: StateFlow<List<ChangesPart.Turn>> get() = turnFlow
    private val groupFlow = MutableStateFlow<List<RepositoryGroup>>(emptyList())

    /** T3 `gitSubtitle` of the branch: "base ... head", "Base branch unavailable"; null until the branch's source is read. */
    val branchRefs: StateFlow<String?> get() = refsFlow
    private val refsFlow = MutableStateFlow<String?>(null)

    private val staleFlow = MutableStateFlow(false)

    /** What is shown was kept from before and could not be read anew (T3's "not connected · Retry" band). */
    val stale: StateFlow<Boolean> get() = staleFlow

    /** What was read of [part] before, shown until it is read anew. */
    fun seed(part: ChangesPart, patch: Patch) {
        if (partFlow.value == part && flow.value == ChangesState.Loading) flow.value = ChangesState.Here(patch)
    }

    /** The repositories of what is shown when there are more than one (T3 `repositoryGroups`): its own files, then each repository. */
    val repositories: StateFlow<List<RepositoryGroup>> get() = groupFlow
    private var reading: Job? = null

    /** Of the sync thread. */
    private var watch: AutoCloseable? = null

    /** The turn that was asked for last, or -1. Of the sync thread. */
    private var asked = NONE
    private var records: Any? = null

    @Volatile
    private var isOver = false

    /** Where the thread works. Known when the thread is. */
    @Volatile
    private var folder = ""

    override fun load() {
        if (flow.value is ChangesState.Failed) flow.value = ChangesState.Loading
        backend.on(key.environmentId, { failed("$name is not there") }) { machine ->
            if (isOver) return@on
            if (!machine.isOnline) return@on failed("$name is not there")
            asked = NONE
            records = null
            // Usually it is known already: the thread's screen is below this one.
            watch?.close()
            watch = machine.hub.watch(key.threadId) { state, _ -> known(machine, state) }
        }
    }

    fun pick(part: ChangesPart) {
        standIn = null
        if (part == partFlow.value) return
        partFlow.value = part
        flow.value = ChangesState.Loading
        staleFlow.value = false
        load()
    }

    private fun known(machine: Machine, state: ThreadState) {
        val data = state.data
        if (isOver || data == null || state.status != ThreadStatus.Live) return
        val here = data.thread.let { it.worktreePath ?: backend.projectPath(key.environmentId, it.projectId) }
        if (folder != here) {
            following?.cancel()
            following = null
            files?.close()
            files = null
            refsFlow.value = null
            folder = here
            asked = NONE
        } else if (records === data.records) return
        // Text that streams leaves them as they are.
        records = data.records
        turnFlow.value = turnList(data)
        val turns = turnsOf(data)
        if (turns == asked) return
        asked = turns
        when (val p = partFlow.value) {
            ChangesPart.Thread -> thread(machine, turns)
            is ChangesPart.Turn -> turn(p)
            ChangesPart.Uncommitted -> git("working-tree", p)
            ChangesPart.Branch -> git("branch-range", p)
        }
    }

    private fun thread(machine: Machine, turns: Int) {
        if (turns == 0) return show(Patch.EMPTY, ChangesPart.Thread)
        machine.threadDiff(key.threadId, turns) { diff ->
            // Another turn was done meanwhile.
            if (isOver || asked != turns || partFlow.value != ChangesPart.Thread) return@threadDiff
            if (diff == null) failed("The changes did not come from $name") else scope.launch { show(grouped(diff), ChangesPart.Thread) }
        }
    }

    private fun turn(p: ChangesPart.Turn) = ask(p, "orchestration.getTurnDiff", buildJsonObject {
        put("threadId", key.threadId)
        put("fromTurnCount", maxOf(0, p.number - 1))
        put("toTurnCount", p.number)
    }) { json -> grouped(ThreadDiff(json.words("diff"), json.list("repositories").map { ThreadDiff.Repository(it.words("name"), it.words("relativePath"), it.words("diff")) })) }

    private fun grouped(diff: ThreadDiff): Patch {
        val repos = diff.repositories.filter { it.diff.isNotBlank() && it.folder.isNotEmpty() && it.folder != "." }
        val all = listOfNotNull(RepositoryGroup("Project", "", repos.map { it.folder }).takeIf { diff.diff.isNotBlank() }) + repos.map { RepositoryGroup(it.name, it.folder) }
        groupFlow.value = if (all.size > 1) all else emptyList()
        return read(diff)
    }

    /** Of the folder's git status, while uncommitted changes or the branch are shown: a change reads them again, as T3 does. */
    private var following: Job? = null

    private fun follow(cwd: String) {
        if (following != null) return
        following = scope.launch {
            var last: String? = null
            calls.follow("subscribeVcsStatus", buildJsonObject { put("cwd", cwd) }).collect { t ->
                if (t !is Told.Value || cwd != folder) return@collect
                // What the remote says moves nothing here.
                val now = (t.value.at("local") ?: if (t.value.at("remote") != null) return@collect else t.value).toString()
                val before = last
                last = now
                when (val p = partFlow.value) {
                    ChangesPart.Uncommitted -> if (before != null && before != now) git("working-tree", p)
                    ChangesPart.Branch -> if (before != null && before != now) git("branch-range", p)
                    else -> Unit
                }
            }
        }
    }

    private fun git(kind: String, p: ChangesPart) {
        groupFlow.value = emptyList()
        val cwd = folder
        if (cwd.isEmpty()) {
            reading?.cancel()
            if (partFlow.value == p && !fallBack(p)) failed("The project folder is not available yet")
            return
        }
        follow(cwd)
        gitDiffOf(kind, p, cwd)
    }

    private fun gitDiffOf(kind: String, p: ChangesPart, cwd: String) = ask(p, "review.getDiffPreview", buildJsonObject {
        put("cwd", cwd)
        put("sourceKind", kind)
        put("includeFileFingerprints", true)
    }) { json ->
        val source = json.list("sources").firstOrNull { it.text("kind") == kind }
        json.list("sources").firstOrNull { it.text("kind") == "branch-range" }?.let { b ->
            refsFlow.value = b.text("baseRef")?.let { "$it ... ${b.text("headRef") ?: "HEAD"}" } ?: "Base branch unavailable"
        }
        if (source == null && standIn != null) null
        else if (FilePatches.needed(source)) FilePatches(calls, cwd, kind, source, files.takeIf { partFlow.value == p }, scope) { if (partFlow.value == p && (flow.value as? ChangesState.Here)?.patch?.listing === it.listing) flow.value = ChangesState.Here(it) }.let { next ->
            files?.close()
            files = next
            next.patch()
        }
        else PatchReader.read(source.words("diff")).let { if (source.flag("truncated")) Patch.of(listOf(it), true) else it }
    }

    /** Of a comparison too large for one answer: its files, read as they are looked at. */
    @Volatile
    private var files: FilePatches? = null

    private fun shownFiles() = files?.takeIf { (flow.value as? ChangesState.Here)?.patch?.listing === it }

    override fun near(files: List<Int>, now: Int) = shownFiles()?.near(files, now) ?: Unit

    override fun again(file: Int) = shownFiles()?.again(file) ?: Unit

    private fun ask(p: ChangesPart, method: String, payload: JsonObject, read: (JsonObject) -> Patch?) {
        reading?.cancel()
        reading = scope.launch {
            when (val answer = calls.ask(method, payload, MILLIS)) {
                is Answer.Given -> read(answer.value as? JsonObject ?: JsonObject(emptyMap()))?.let { show(it, p) } ?: fallBack(p)
                else -> if (partFlow.value == p && !fallBack(p)) failed(answer.trouble(name) ?: "The changes did not come from $name")
            }
        }
    }

    /** True when the part that could not be read gave way to [standIn]. */
    private fun fallBack(p: ChangesPart): Boolean {
        val to = standIn ?: return false
        if (partFlow.value != p) return false
        standIn = null
        partFlow.value = to
        flow.value = ChangesState.Loading
        load()
        return true
    }

    private fun show(patch: Patch, of: ChangesPart) {
        if (partFlow.value != of) return
        flow.value = ChangesState.Here(patch)
        staleFlow.value = false
    }

    private fun failed(words: String) {
        asked = NONE
        // What is there is better than words about what is not.
        if (flow.value !is ChangesState.Here) flow.value = ChangesState.Failed(words) else staleFlow.value = true
    }

    override fun close() {
        isOver = true
        scope.cancel()
        backend.on(key.environmentId, {}) {
            watch?.close()
            watch = null
        }
    }

    companion object {
        private const val NONE = -1
        private const val MILLIS = 60_000L

        /** T3's count of turns: the last finished run that has a checkpoint. A run that is not in the window any more is finished. */
        fun turnsOf(data: ThreadData): Int = ready(data).maxByOrNull { it.appRunOrdinal ?: 0 }?.appRunOrdinal ?: 0

        /** The last turn with its changes, and how many files it touched. */
        fun lastTurn(data: ThreadData): Pair<Int, Int> = turnList(data).firstOrNull()?.let { it.number to it.files } ?: (0 to 0)

        private fun turnList(data: ThreadData): List<ChangesPart.Turn> =
            changesOf(data).map { (n, turn) -> ChangesPart.Turn(n, turn.count, turn.beside.map { it.name }, turn.beside.filter { it.isUnlisted }.map { it.name }) }.sortedByDescending { it.number }

        /** [own]: the checkpoints of the thread's folder; a plain folder that holds repositories has none. */
        private class TurnFiles(val own: List<Checkpoint>, val beside: List<TurnRepositories.Changes>) {
            val count: Int get() = (own.maxOfOrNull(::filesOf) ?: 0) + beside.sumOf { it.count }
        }

        /** By the turn's number: a repository's changes count with the turn's (T3 `turnChanges`). */
        private fun changesOf(data: ThreadData): Map<Int, TurnFiles> {
            val scopes = data.records.checkpointScopes
            val repositories = scopes.filter { it.repositoryPath != null }.mapTo(HashSet()) { it.id }
            val ready = ready(data)
            val own = ready.filter { it.scopeId !in repositories && (it.appRunOrdinal ?: 0) > 0 }.groupBy { it.appRunOrdinal ?: 0 }
            if (repositories.isEmpty()) return own.mapValues { TurnFiles(it.value, emptyList()) }
            val numbers = ready.filter { (it.appRunOrdinal ?: 0) > 0 }.associate { it.runId to (it.appRunOrdinal ?: 0) }
            val ordinals = data.records.runs.associate { it.id to it.ordinal.toInt() }
            // As of the thread's own: a turn that still runs has none yet.
            val running = data.records.runs.filter { it.status != RunStatus.Completed }.mapTo(HashSet()) { it.id }
            val beside = TurnRepositories.of(data.records.checkpoints, scopes).filterKeys { it !in running }
                .mapNotNull { (run, all) -> (numbers[run] ?: ordinals[run])?.takeIf { it > 0 }?.let { it to all } }.toMap()
            return (own.keys + beside.keys).associateWith { TurnFiles(own[it].orEmpty(), beside[it].orEmpty()) }
        }

        /** What each turn changed, as [LinkPaths.changedIn] looks through it. */
        fun changedFiles(data: ThreadData): List<LinkPaths.Turn> =
            changesOf(data).map { (n, turn) -> LinkPaths.Turn(n, turn.own.flatMap { c -> c.files.map { it.path } } + turn.beside.flatMap { it.files }, turn.own.any { it.filesTotal != null } || turn.beside.any { it.count > it.files.size }, turn.count) }

        private fun filesOf(c: Checkpoint) = c.filesTotal?.count ?: c.files.size

        private fun ready(data: ThreadData): List<Checkpoint> {
            val runs = data.records.runs.associateBy { it.id }
            return data.records.checkpoints
                .filter { (it.status == "ready" || it.status == "missing") && it.runId != null && runs[it.runId].let { r -> r == null || r.status == RunStatus.Completed } }
        }

        /** The thread's own folder first, then the repositories in it by name. */
        fun read(diff: ThreadDiff): Patch =
            Patch.of(listOf(PatchReader.read(diff.diff)) + diff.repositories.map { PatchReader.read(it.diff, it.folder.ifEmpty { it.name }) })
    }
}
