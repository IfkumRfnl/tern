package dev.terncode.feature.git

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import dev.terncode.feature.git.ThreadRepositories.same
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What the model needs of the app. */
interface GitHost {
    fun tell(words: String)

    /** The thread now works on another branch, or in another folder: says so to the machine. Null when that was done, else why not. */
    suspend fun moved(branch: String, worktree: String?): String?

    /** The thread's pull requests, open ones first; none for a folder that is no thread's. */
    fun linkedPulls(): List<GitLinkedPull> = emptyList()

    /** The repositories beside its folder that the thread changed, the last one first. */
    suspend fun changedRepositories(): List<Beside> = emptyList()
}

/** Git of one folder. What it does goes on when its screen is gone. Main thread. [worktree]: the thread's own, empty for none. [root]: the project's folder. */
@Stable
class GitModel(
    val calls: MachineCalls,
    val folder: String,
    private val threadId: String,
    private val worktree: String,
    private val root: String,
    private val host: GitHost,
    main: CoroutineContext = Dispatchers.Main.immediate,
    private val projectId: String = "",
) : AutoCloseable {
    /** The thread's pull requests, atop the overview (T3 4d7a7c2ad). */
    var linked by mutableStateOf(host.linkedPulls())
        private set

    private var repositories by mutableStateOf<() -> Repositories>({ Repositories(emptyList(), emptyList()) })

    /** The other repositories, as the thread has them. */
    val beside: List<Beside> get() = repositories().shown

    /** What the thread can have beside those: a worktree of it ([addsWorktree]), or a row here. */
    val others: List<Beside> get() = repositories().others
    var addsWorktree by mutableStateOf(false)
        private set
    var showsAll by mutableStateOf(false)

    /** Each listed repository's status line, by path (T3 ThreadRepositoryRows). */
    var lines by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    private val scope = CoroutineScope(SupervisorJob() + main)
    private val work = CoroutineScope(SupervisorJob() + main)
    private var isOpen = true
    var status by mutableStateOf<GitStatus?>(null)
        private set
    var trouble by mutableStateOf("")
        private set

    /** What is being done; null when nothing is. */
    var doing by mutableStateOf<String?>(null)
        private set
    val output = mutableStateListOf<String>()
    var failed by mutableStateOf("")
        private set

    var branches by mutableStateOf<List<Branch>?>(null)
        private set
    var moreBranches by mutableStateOf<Int?>(null)
        private set
    private var reading: Job? = null

    /** What the branches are narrowed to; the machine looks through all of them. */
    private var wanted = ""

    /** Kept while the commit page is closed and opened again. [left]: the files that stay out. */
    var message by mutableStateOf("")
    val left = mutableStateListOf<String>()

    init {
        scope.launch {
            calls.follow("subscribeVcsStatus", buildJsonObject { put("cwd", folder) }).collect { t ->
                when (t) {
                    is Told.Value -> take(t.value)
                    is Told.Refused -> trouble = t.words
                    Told.Lost -> if (status == null) trouble = "${calls.name} is not there"
                    else -> Unit
                }
            }
        }
        refresh(quiet = true)
        readRepositories()
    }

    private fun readRepositories() = scope.launch {
        if (projectId.isEmpty()) return@launch
        val task = if (worktree.isEmpty()) null else calls.ask("workspace.taskFolder", buildJsonObject { put("worktreePath", worktree) }).value["taskFolder"]
        val known = calls.ask("workspace.listFolders", buildJsonObject { put("projectId", projectId) }).value.list("folders").filter { it.text("state") == "git" }.map { Beside(it.words("name"), it.words("path")) }
        addsWorktree = task != null
        if (task != null) {
            val all = task.list("repositories")
            val here = (all.map { Beside(it.words("name"), it.words("worktreePath")) } + listOf(Beside(lastOf(task.words("projectPath")), task.words("projectPath"))).filter { task.flag("projectIsWorktree") }).filter { !same(it.path, folder) }
            val more = known.filter { k -> all.none { same(it.words("repositoryPath"), k.path) } && !same(k.path, task.words("projectRoot")) }
            val now = Repositories(here, if (threadId.isEmpty() || !calls.grants.value.may("workspace.addTaskFolderRepository")) emptyList() else more)
            repositories = { now }
        } else if (threadId.isEmpty()) {
            val now = Repositories(if (worktree.isEmpty()) known.filter { !same(it.path, folder) } else emptyList(), emptyList())
            repositories = { now }
        } else {
            val changed = host.changedRepositories()
            repositories = { ThreadRepositories.of(folder, known, ThreadRepositories.pinned(thread), changed, reaches = worktree.isEmpty() && known.isNotEmpty()) }
        }
        for (b in beside) launch { read(b) }
    }

    private suspend fun read(b: Beside) {
        val (s, why) = localStatus(calls, b.path)
        lines = lines + (b.path to repositoryLine(s, why))
    }

    private val thread get() = "${calls.environmentId}/$threadId"

    /** One of [others] joins the thread. */
    fun join(b: Beside) {
        if (addsWorktree) return add(b).let { }
        // One past the visible few would land folded away.
        if (ThreadRepositories.pinned(thread).size >= ThreadRepositories.VISIBLE) showsAll = true
        ThreadRepositories.pin(thread, b)
        scope.launch { read(b) }
    }

    fun leave(b: Beside) = ThreadRepositories.unpin(thread, b)

    private fun lastOf(path: String) = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')

    /** The thread gets a worktree of it, on its own branch, beside the ones it has. */
    private fun add(b: Beside) = act("Adding ${b.name}") {
        val answer = calls.ask("workspace.addTaskFolderRepository", buildJsonObject {
            put("threadId", threadId)
            put("repositoryPath", b.path)
        }, LONG)
        readRepositories()
        if (answer is Answer.Given) showsAll = true
        no(answer) ?: done("${b.name} is there")
    }

    private fun take(event: JsonElement) {
        val s = GitStatus.after(status, event) ?: return
        status = s
        trouble = ""
        if (left.isNotEmpty()) left.retainAll(s.files.mapTo(HashSet()) { it.path })
    }

    fun refresh(quiet: Boolean = false) {
        linked = host.linkedPulls()
        scope.launch {
            val answer = calls.ask("vcs.refreshStatus", buildJsonObject { put("cwd", folder) }, 60_000)
            answer.value?.let { take(JsonObject(mapOf("local" to it, "remote" to it))) }
            if (!quiet || status == null) answer.trouble(calls.name)?.let { if (status == null) trouble = it else host.tell(it) }
        }
    }

    fun run(action: GitAction, message: String = "", newBranch: Boolean = false, files: List<String>? = null): Job = act(LABELS.getValue(action)) {
        if (action == GitAction.Pull) pull() else stacked(action, message, newBranch, files)
    }

    private suspend fun pull(): String? {
        val answer = calls.ask("vcs.pull", buildJsonObject { put("cwd", folder) }, LONG)
        return no(answer) ?: done(if (answer.value.text("status") == "skipped_up_to_date") "Already up to date" else "Pulled ${answer.value.words("refName")}")
    }

    private suspend fun stacked(action: GitAction, message: String, newBranch: Boolean, files: List<String>?): String? {
        val payload = buildJsonObject {
            put("actionId", UUID.randomUUID().toString())
            put("cwd", folder)
            put("action", action.wire)
            if (message.isNotBlank()) put("commitMessage", message.trim().take(10_000))
            if (newBranch) put("featureBranch", true)
            if (files != null) putJsonArray("filePaths") { files.forEach { add(JsonPrimitive(it)) } }
            if (threadId.isNotEmpty()) put("threadId", threadId)
        }
        var result: JsonObject? = null
        var why: String? = null
        calls.follow("git.runStackedAction", payload, again = false).collect { t ->
            when (t) {
                is Told.Value -> when (t.value.text("kind")) {
                    "phase_started" -> doing = t.value.words("label").trimEnd('.', '…')
                    "hook_started" -> say("${t.value.words("hookName")}…")
                    "hook_output" -> say(t.value.words("text").trimEnd())
                    "hook_finished" -> t.value.long("exitCode")?.let { say("${t.value.words("hookName")} ended with $it") }
                    "action_finished" -> result = t.value["result"] as? JsonObject
                    "action_failed" -> {
                        why = t.value.words("message")
                        t.value.text("createdBranch")?.let { moved(it) }
                    }
                }
                is Told.Refused -> why = reason(t.error.text("reason")) ?: t.words
                Told.Lost -> why = "The connection was lost: it may have been done"
                else -> Unit
            }
        }
        val r = result ?: return why ?: "${calls.name} did not say how it ended"
        if (r["branch"].text("status") == "created") r["branch"].text("name")?.let { moved(it) }
        if (r["commit"].text("status") == "created") {
            this.message = ""
            left.clear()
        }
        val toast = r["toast"]
        return done(listOfNotNull(toast.text("title"), toast.text("description")).joinToString(". ").ifEmpty { "Done" })
    }

    /** False when the thread stays where it is, which was said. */
    private suspend fun moved(branch: String, to: String? = worktree.ifEmpty { null }): Boolean {
        val no = if (threadId.isNotEmpty()) host.moved(branch, to) else null
        no?.let(host::tell)
        return no == null
    }

    fun switch(name: String): Job = act("Switching branch") {
        val answer = calls.ask("vcs.switchRef", buildJsonObject {
            put("cwd", folder)
            put("refName", name)
        }, LONG)
        no(answer) ?: isOn(answer.value.text("refName") ?: name)
    }

    /** Makes a branch and goes there; [then] follows when that went well. */
    fun create(raw: String, then: GitAction? = null) {
        val name = branchName(raw)
        if (name.isEmpty()) return host.tell("That is no name for a branch")
        act("Creating branch") {
            val answer = calls.ask("vcs.createRef", buildJsonObject {
                put("cwd", folder)
                put("refName", name)
                put("switchRef", true)
            }, LONG)
            no(answer) ?: isOn(answer.value.text("refName") ?: name) ?: then?.let { stacked(it, "", false, null) }
        }
    }

    private suspend fun isOn(branch: String): String? {
        moved(branch)
        readBranches()
        return done("On $branch")
    }

    /** What would go to the default branch goes to a new one instead. */
    fun onNewBranch(action: GitAction) {
        if (action == GitAction.CommitPush || action == GitAction.CommitPushPull) {
            run(action, newBranch = true)
            return
        }
        work.launch {
            val answer = calls.ask("vcs.listRefs", refs(0))
            if (answer is Answer.Given) create(freeName(answer.value.list("refs").mapTo(HashSet()) { it.words("name") }), action) else answer.trouble(calls.name)?.let(host::tell)
        }
    }

    /** A new worktree that the thread moves to. */
    fun makeWorktree(base: String, raw: String, then: () -> Unit) {
        val name = branchName(raw)
        if (name.isEmpty()) return host.tell("That is no name for a branch")
        act("Creating worktree") {
            val answer = calls.ask("vcs.createWorktree", buildJsonObject {
                put("cwd", root.ifEmpty { folder })
                put("refName", base)
                put("newRefName", name)
                put("path", null as String?)
            }, LONG)
            no(answer) ?: run {
                val tree = answer.value["worktree"]
                val isThere = moved(tree.words("refName"), tree.words("path"))
                if (isOpen) then()
                if (isThere) done("The thread works in its own worktree now") else "The worktree is there, but the thread still works in its old folder"
            }
        }
    }

    fun init(): Job = act("Making a repository") {
        val answer = calls.ask("vcs.init", buildJsonObject { put("cwd", folder) }, LONG)
        answer.trouble(calls.name) ?: done("This folder is a repository now")
    }

    fun findBranches(typed: String) {
        val q = branchQuery(typed)
        if (q == wanted) return
        wanted = q
        reading?.cancel()
        readBranches()
    }

    fun readBranches(more: Boolean = false) {
        if (reading?.isActive == true) return
        val q = wanted
        val from = if (more) moreBranches ?: return else 0
        reading = scope.launch {
            val answer = calls.ask("vcs.listRefs", refs(from, q))
            val json = answer.value
            if (json == null) {
                if (branches == null) branches = emptyList()
                answer.trouble(calls.name)?.let(host::tell)
                return@launch
            }
            val read = json.list("refs").map { Branch(it.words("name"), it.flag("current"), it.flag("isDefault"), it.flag("isRemote"), it.text("worktreePath")) }.filter { !it.isRemote && branchMatches(it.name, q) }
            branches = ((if (more) branches.orEmpty() else emptyList()) + read).distinctBy { it.name }
            moreBranches = json.long("nextCursor")?.toInt()
        }
    }

    private fun refs(from: Int, query: String = "") = buildJsonObject {
        put("cwd", folder)
        if (query.isNotEmpty()) put("query", query.take(256))
        put("refKind", "local")
        put("limit", 100)
        if (from > 0) put("cursor", from) else put("refresh", true)
    }

    private fun no(answer: Answer): String? = (answer as? Answer.Refused)?.let { reason(it.error.text("reason")) ?: detail(it) } ?: answer.trouble(calls.name)

    /** Git's own words, without the command and folder the message begins with (T3 `gitCommandErrorDetail`). */
    private fun detail(r: Answer.Refused): String? = r.error.text("detail")?.takeIf { it.isNotBlank() && r.tag == "GitCommandError" }

    private fun reason(code: String?): String? = when (code) {
        "authentication_failed" -> "The remote did not accept this machine's sign-in"
        "branch_already_exists" -> "There is a branch by that name already"
        "branch_checked_out_in_worktree" -> "That branch is checked out in another worktree"
        "config_locked" -> "Git is busy there: try again"
        "host_key_unverified" -> "The machine does not know the remote's host key"
        "path_already_exists" -> "That folder is there already"
        "push_rejected_by_remote" -> "The remote refused the push"
        "push_rejected_non_fast_forward" -> "The remote has commits that are not here: pull first"
        "ref_name_conflict" -> "Another branch's name is in the way"
        "ref_not_found" -> "That branch is not there any more"
        "remote_unreachable" -> "The remote cannot be reached"
        else -> null
    }

    private fun say(line: String) {
        if (line.isEmpty()) return
        if (output.size > 400) output.removeRange(0, 100)
        output += line
    }

    private fun done(words: String): String? {
        host.tell(words)
        return null
    }

    /** One at a time. [body] gives why it failed, null when it did not. */
    private fun act(label: String, body: suspend () -> String?): Job = work.launch {
        if (doing != null) return@launch host.tell("Something is being done already")
        doing = label
        failed = ""
        output.clear()
        val why = try {
            body()
        } finally {
            doing = null
        }
        failed = why.orEmpty()
        if (why != null) host.tell(why)
        if (isOpen) refresh(quiet = true) else work.cancel()
    }

    override fun close() {
        isOpen = false
        scope.cancel()
        if (doing == null) work.cancel()
    }

    private companion object {
        const val LONG = 180_000L
        val LABELS = mapOf(
            GitAction.Commit to "Committing", GitAction.Push to "Pushing", GitAction.CreatePull to "Creating it", GitAction.CommitPush to "Committing",
            GitAction.CommitPushPull to "Committing", GitAction.Pull to "Pulling",
        )
    }
}
