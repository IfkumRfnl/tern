package dev.terncode.feature.pulls

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.page.Loaded
import dev.terncode.design.page.here
import dev.terncode.diff.Patch
import dev.terncode.diff.PatchFile
import dev.terncode.diff.PatchReader
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One pull request: what it is, what is said about it, what it changes. [machines]: where runs of workflows about it may be;
 * [seen] hears of each detail that was read. Main thread.
 */
@Stable
class PullModel(
    override val calls: MachineCalls, val key: PullKey, override val tell: (String) -> Unit, private val store: PullDrafts? = null,
    private val machines: () -> List<MachineCalls> = { emptyList() }, private val seen: (Pull) -> Unit = {}, main: CoroutineContext = Dispatchers.Main.immediate,
) : AutoCloseable, WritesTo {
    private val scope = CoroutineScope(SupervisorJob() + main)
    var pull by mutableStateOf<Loaded<Pull>>(Loaded.Waiting)
        private set
    var activity by mutableStateOf<Loaded<Activity>>(Loaded.Waiting)
        private set
    var linked by mutableStateOf<List<LinkedThread>>(emptyList())
        private set
    var stack by mutableStateOf<List<StackLayer>>(emptyList())
        private set
    val stacking = PullStack()
    /** What a link named inside it (T3 `navigationUrl`): a comment's anchor for the page, a file's digest for the changes. Taken once. */
    var anchor by mutableStateOf<String?>(null)
    var fileAnchor: String? = null

    /** The copy kept on the device or the host's summary, until the detail is read. */
    val first = PullFirst(calls, key, store?.copies)
    private val offline = PullOffline(store?.copies, key, scope)
    private var work by mutableIntStateOf(0)
    val busy: Boolean get() = work > 0

    // Changes
    var patch by mutableStateOf<Loaded<Patch>>(Loaded.Waiting)
        private set
    private var parts = ArrayList<Patch>()

    /** Of the change whose lines were read. */
    private var readAt: String? = null

    /** What was read is not what is there now. */
    val isOld: Boolean get() = readAt != null && pull.here?.headSha.let { it != null && it != readAt }

    /** The lines are read anew; comments at the old ones have no place any more and are kept as words. */
    fun readAgain() {
        lose(drafts.map { it.body })
        drafts.clear()
        parts = ArrayList()
        patch = Loaded.Waiting
        cursor = null
        withheld = emptyList()
        readAt = null
        changes()
    }

    private fun lose(bodies: List<String>) {
        if (bodies.isNotEmpty()) unsent["review"] = (listOfNotNull(unsent["review"]) + bodies).joinToString("\n\n")
    }

    /** Words that were written and not sent, by what they are for; the review's and the comment's are kept on the device. */
    override val unsent = Unsent { if (it == "review" || it == "comment") keep() }
    private val keeper = DraftKeeper(store, key, scope, tell)
    val keepsDrafts: Boolean get() = store != null
    var cursor by mutableStateOf<String?>(null)
        private set
    /** The last page did not come: no other is asked for without the user. */
    var hasFailed by mutableStateOf(false)
        private set
    var withheld by mutableStateOf<List<String>>(emptyList())
        private set
    private val files = PullViewed(this, scope)
    val viewed: Map<String, Boolean> get() = files.marks
    val reactions = PendingReactions()
    val drafts = mutableStateListOf<LineDraft>()
    private var reading: Job? = null

    /** Whether this device may change anything at the host through this machine; what it may not is hidden. */
    override val mayWrite: Boolean get() = calls.grants.value.may("pullRequests.update")

    init {
        scope.launch { calls.grants.collect { pull.here?.let { if (it.mayWrite != mayWrite) pull = Loaded.Here(Pull(key, it.json, mayWrite)) } } }
        keeper.restore { d ->
            if (unsent["review"] == null && d.summary.isNotEmpty()) unsent["review"] = d.summary
            if (unsent["comment"] == null && d.comment.isNotEmpty()) unsent["comment"] = d.comment
            patch.here?.let(::place)
        }
        load()
        scope.launch {
            calls.follow("pullRequests.subscribeRefreshes").collect { if (it is Told.Value) load(quiet = true) }
        }
        scope.launch {
            calls.follow("pullRequests.subscribeLinkedThreadRefreshes").collect { if (it is Told.Value) links() }
        }
    }

    internal suspend fun ask(method: String, millis: Long = LONG, more: JsonObjectBuilder.() -> Unit = {}) = calls.ask(method, key.payload(more), millis)

    /** [fresh]: the host is asked, not the machine's memory. */
    fun load(fresh: Boolean = false, quiet: Boolean = false) {
        if (!quiet) reading?.cancel()
        reading = run {
            if (fresh) calls.ask("pullRequests.invalidate", buildJsonObject { put("reference", key.payload()) })
            if (pull.here == null) first.start(scope) { p -> (pull.here == null).also { if (it) pull = Loaded.Here(if (mayWrite) p else Pull(key, p.json, false)) } }
            val answer = ask("pullRequests.detail")
            val json = answer.value
            if (json != null) {
                val now = withContext(Dispatchers.Default) { Pull(key, json, mayWrite) }
                pull = Loaded.Here(now)
                (json as? JsonObject)?.let { first.read(scope, it) }
                files.moved(now.headSha)
                seen(now)
            } else if (pull.here == null) pull = Loaded.Failed(PullTrouble.page(answer, calls.name))
            launchActivity()
            links()
            if (!quiet || kinds.isEmpty()) breakdown()
            workflows()
            if (pull.here?.hasStacks == true) readStack()
        }
    }

    /** The host's grammar once the detail says the host; github.com's by the key before. */
    private fun linker(): PullLinks? = pull.here.let { if (it != null) it.links else PullLinks.of(key) }

    private fun launchActivity() = scope.launch {
        val answer = ask("pullRequests.activity")
        val json = answer.value
        if (json != null) {
            val now = withContext(Dispatchers.Default) { activityOf(json, linker()) }
            activity = Loaded.Here(now)
            offline.activityRead(json)
            reactions.reported("", now.reactions)
            for (c in now.said) reactions.reported(c.id, c.reactions)
        } else if (activity.here == null) activity = offline.activity()?.let { Loaded.Here(withContext(Dispatchers.Default) { activityOf(it, linker()) }) } ?: Loaded.Failed(said(answer, calls.name).orEmpty())
    }

    /** What the change is made of, in lines: code, tests and so on. */
    var kinds by mutableStateOf("")
        private set

    /** Runs of workflows about it. */
    var runs by mutableStateOf<List<WorkRun>>(emptyList())
        private set

    private fun breakdown() = scope.launch {
        val json = ask("pullRequests.changeBreakdown").value ?: return@launch
        kinds = KINDS.mapNotNull { (id, name) -> json.at(id).let { (it.int("additions") + it.int("deletions")).takeIf { n -> n > 0 }?.let { n -> "$n $name" } } }.takeIf { it.size > 1 }.orEmpty().joinToString(", ")
    }

    private fun workflows() = scope.launch {
        val url = pull.here?.url ?: return@launch
        runs = runsAbout(machines(), calls, buildJsonObject {
            put("subject", url)
            put("pullRequest", key.payload())
        })
    }

    /** While it is looked at and open: only the checks are read again. */
    suspend fun watchChecks() {
        while (true) {
            val p = pull.here
            delay(if (p == null || p.checks.isEmpty() || p.checks.any { it.tone == CheckTone.Running }) 45_000 else 60_000)
            val now = pull.here ?: continue
            if (now.state != PullState.Open && now.state != PullState.Draft || !calls.online.value || !calls.config.value.at("environment", "capabilities").flag("pullRequestChecks")) continue
            val answer = ask("pullRequests.checks")
            if (answer !is Answer.Given) continue
            // A host that has none says nothing.
            val json = answer.value as? JsonObject ?: return
            val base = pull.here?.json as? JsonObject ?: continue
            pull = Loaded.Here(Pull(key, JsonObject(base + json.filterKeys { it == "checks" || it == "state" || it == "workflowApprovalsRequired" }), mayWrite))
        }
    }

    private fun links() = scope.launch {
        val json = ask("pullRequests.linkedThreads").value ?: return@launch
        linked = json.list("threads").map { LinkedThread(it.words("id"), it.words("title"), it.flag("settled"), it.text("archivedAt") != null) }
    }

    private suspend fun readStack() {
        stack = stacking.read(this) ?: return
    }

    private fun run(job: suspend () -> Unit): Job = scope.launch {
        work++
        try {
            job()
        } finally {
            work--
        }
    }

    /** What is on its way to the host: a second tap sends nothing. */
    private val going = HashSet<String>()

    /** Does it, says what went wrong, and looks again. [done] when the host took it. */
    fun order(method: String, words: String = "", done: () -> Unit = {}, more: JsonObjectBuilder.() -> Unit) {
        val what = method + key.payload(more)
        if (what !in going) send(what, method, { no -> (no ?: words.ifEmpty { null })?.let(tell) }, done, more)
    }

    /**
     * Sends it once: nothing goes while another of the same [what] is on its way, and nothing is sent again by itself.
     * [then] hears why it was not taken, null when it was; [done] comes before that.
     */
    internal fun send(what: String, method: String, then: (String?) -> Unit, done: () -> Unit = {}, more: JsonObjectBuilder.() -> Unit): Job {
        if (!going.add(what)) {
            then(STILL)
            return Job().apply { complete() }
        }
        return run {
            try {
                val answer = ask(method, more = more)
                val no = said(answer, calls.name)
                if (no == null) done()
                then(if (answer is Answer.None) "$no. It may have been done: look before you try again" else no)
                if (no == null || answer is Answer.None) load(quiet = true)
            } finally {
                going -= what
            }
        }
    }

    fun action(name: String, words: String, more: JsonObjectBuilder.() -> Unit = {}) = order("pullRequests.runAction", words) {
        put("action", name)
        more()
    }

    /** The host refuses when somebody pushed meanwhile. */
    fun merge(method: String, headSha: String? = pull.here?.headSha, more: JsonObjectBuilder.() -> Unit = {}) = action("merge", "Merged") {
        put("mergeMethod", method)
        headSha?.let { put("expectedHeadSha", it) }
        more()
    }

    fun comment(body: String, then: (String?) -> Unit) = send("comment", "pullRequests.comment", then, { unsent.taken("comment", body) }) { put("body", body) }

    /** Only the title: a text somebody changed meanwhile stays (T3 PullRequestEditScreen). */
    fun editTitle(title: String, then: (String?) -> Unit) = send("title", "pullRequests.update", then, { unsent.taken("title", title) }) { put("title", title) }

    fun editText(body: String, then: (String?) -> Unit) = send("text", "pullRequests.update", then, { unsent.taken("text", body) }) { put("body", body) }

    fun editComment(c: Comment, body: String, then: (String?) -> Unit) = send("edit" + c.id, "pullRequests.updateComment", then, { unsent.taken("edit" + c.id, body) }) {
        put("commentId", c.id)
        put("kind", if (c.kind == "issue-comment") "issue-comment" else "review-comment")
        put("body", body)
    }

    fun reply(t: Talk, body: String, then: (String?) -> Unit) = send("reply" + t.id, "pullRequests.replyToThread", then, { unsent.taken("reply" + t.id, body) }) {
        put("threadId", t.id)
        put("body", body)
    }

    fun resolve(t: Talk, on: Boolean) = order("pullRequests.setThreadResolution") {
        put("threadId", t.id)
        put("resolved", on)
    }

    /** [subject] null: the pull request itself. It shows at once; others may be sent while this one is on its way. */
    fun react(subject: String?, content: String, on: Boolean) {
        val id = subject.orEmpty()
        fun host() = activity.here?.let { a -> if (subject == null) a.reactions else a.said.firstOrNull { it.id == subject }?.reactions }.orEmpty()
        val entry = reactions.begin(id, content, on, host())
        scope.launch {
            val answer = ask("pullRequests.setReaction") {
                subject?.let { put("subjectId", it) }
                put("content", content)
                put("reacted", on)
            }
            val no = said(answer, calls.name)
            reactions.end(id, content, entry, no == null)
            reactions.reported(id, host())
            if (no != null) tell(no) else launchActivity()
        }
    }

    /** The comments of a conversation that the first answer left out. */
    fun rest(t: Talk) = run {
        var cursor = t.cursor
        var all = t.comments
        while (cursor != null) {
            val c = cursor
            val json = ask("pullRequests.threadComments") {
                put("threadId", t.id)
                put("cursor", c)
            }.value ?: break
            all = all + json.list("comments").map { commentOf(it, linker()) }
            cursor = json.text("nextCursor")
        }
        val now = activity.here ?: return@run
        activity = Loaded.Here(now.copy(talks = now.talks.map { if (it.id == t.id) it.copy(comments = all, more = 0, cursor = null) else it }))
    }

    // What it changes

    /** The first page, with what was marked as seen. */
    fun changes() {
        if (patch.here != null) return
        run { page(null) }
        if (pull.here?.marksFiles != false) files.read(pull.here?.headSha)
    }

    fun morePages() {
        // T3 usePullRequestDiff: a page of a newer head never joins the old head's pages; paging restarts from page one.
        if (isOld) return if (!busy) readAgain() else Unit
        val from = cursor ?: return
        if (!busy) run { page(from) }
    }

    private suspend fun page(from: String?) {
        val answer = diff { from?.let { put("cursor", it) } }
        val json = answer.value
        if (json == null) {
            hasFailed = true
            if (from == null && patch.here == null && kept()) return
            if (patch.here == null) patch = Loaded.Failed(said(answer, calls.name).orEmpty()) else said(answer, calls.name)?.let(tell)
            return
        }
        if (readAt == null) readAt = pull.here?.headSha
        offline.pageRead(from, readAt, json)
        add(withContext(Dispatchers.Default) { PatchReader.read(json.words("patch")) })
        cursor = json.text("nextCursor")
        patch.here?.let(::place)
        hasFailed = false
        withheld = withheld + json.list("omittedFileStats").map { it.words("path") }
    }

    /** The pages kept on the device, while none can be read (T3 `persistQuery`); more are read from where they ended. */
    private suspend fun kept(): Boolean {
        val k = offline.changes() ?: return false
        if (patch.here != null) return true
        readAt = k.head.ifEmpty { null }
        k.pages.forEach { add(withContext(Dispatchers.Default) { PatchReader.read(it) }) }
        cursor = k.next
        withheld = k.withheld
        patch.here?.let(::place)
        return true
    }

    /** A file that was too large for the page. */
    fun withheld(path: String) = run {
        val json = diff { put("path", path) }.let { a ->
            said(a, calls.name)?.let(tell)
            a.value
        } ?: return@run
        add(withContext(Dispatchers.Default) { PatchReader.read(json.words("patch")) })
        withheld = withheld - path
    }

    private suspend fun diff(more: JsonObjectBuilder.() -> Unit): Answer = calls.http("api/pull-requests/diff", key.payload(more), LONG)

    private fun add(next: Patch) {
        parts.add(next)
        patch = Loaded.Here(Patch.of(parts.toList()))
    }

    fun mark(file: PatchFile, on: Boolean) = files.mark(file.path, on)

    fun draft(d: LineDraft, body: String) {
        val i = drafts.indexOf(d)
        if (body.isBlank()) drafts.remove(d) else if (i < 0) drafts += d.copy(body = body) else drafts[i] = d.copy(body = body)
        keep()
    }

    /** Kept comments at the lines they were written at; those of another change are kept as words of the review. */
    private fun place(p: Patch) {
        lose(keeper.place(p, readAt ?: return, cursor != null, drafts))
        keep()
    }

    private fun keep() = keeper.keep(::current)

    private fun current(): ReviewDraft = keeper.draft(patch.here, readAt ?: pull.here?.headSha.orEmpty(), unsent, drafts)

    fun submit(verdict: String, body: String, then: (String?) -> Unit) {
        if (isOld) return then("The change has moved on. Read it again first")
        val p = patch.here ?: Patch.EMPTY
        val sent = drafts.toList()
        send("review", "pullRequests.submitReview", then, {
            // What was written while it was on its way is of the next review.
            drafts.removeAll(sent)
            unsent.taken("review", body)
            keep()
        }) {
            // What was seen is what is judged: the host refuses when there is more by now.
            (readAt ?: pull.here?.headSha)?.let { put("expectedHeadSha", it) }
            put("verdict", verdict)
            put("body", body)
            put("comments", JsonArray(sent.map { d -> PullDrafts.comment(p.files[d.file], d) }))
        }
    }

    override fun close() {
        keeper.flush(::current)
        scope.cancel()
    }

    companion object {
        private const val LONG = 60_000L
    }
}

private val KINDS = listOf("code" to "code", "tests" to "tests", "mocks" to "mocks", "docs" to "docs", "generated" to "generated")
