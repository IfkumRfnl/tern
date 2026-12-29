// What a machine says about pull requests: packages/contracts/src/pullRequest.ts of T3 Code at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.runtime.Immutable
import dev.terncode.calls.asText
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.words
import dev.terncode.feature.prose.ProseText
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One pull request, as it is asked for. [host] tells apart repositories of one name. */
@Immutable
data class PullKey(val environmentId: String, val projectId: String, val host: String, val repository: String, val number: Int) {
    fun payload(more: JsonObjectBuilder.() -> Unit = {}): JsonObject = buildJsonObject {
        put("projectId", projectId)
        if (host.isNotEmpty()) put("host", host)
        put("repository", repository)
        put("number", number)
        more()
    }

    /** The same one, whatever machine says it. */
    val everywhere: String get() = "$host/$repository#$number"

    fun args(): Array<String> = arrayOf(environmentId, projectId, host, repository, number.toString())

    companion object {
        fun of(args: List<String>): PullKey? = args.getOrNull(4)?.toIntOrNull()?.let { PullKey(args[0], args[1], args[2], args[3], it) }
    }
}

enum class PullState(val wire: String, val words: String) { Open("open", "Open"), Draft("draft", "Draft"), Merged("merged", "Merged"), Closed("closed", "Closed") }

internal fun stateOf(e: JsonElement?): PullState = when {
    e.text("state") == "merged" -> PullState.Merged
    e.text("state") == "closed" -> PullState.Closed
    e.flag("isDraft") -> PullState.Draft
    else -> PullState.Open
}

enum class ChecksState { None, Passing, Failing, Pending }

internal fun checksOf(s: String?): ChecksState = when (s) {
    "passing" -> ChecksState.Passing
    "failing" -> ChecksState.Failing
    "pending" -> ChecksState.Pending
    else -> ChecksState.None
}

@Immutable
data class PullRow(
    val key: PullKey, val title: String, val project: String, val author: String, val state: PullState, val checks: ChecksState, val review: String,
    val added: Int, val removed: Int, val updatedAt: String, val conflicts: Boolean, val asksYou: Boolean, val labels: List<String>, val stack: String,
    val url: String = "",
    val isPrivate: Boolean = false,
    val head: String = "",
    val base: String = "",
    val avatar: String = "",
    /** The colours of [labels], in their order. */
    val inks: List<String> = emptyList(),
)

internal fun rowOf(environmentId: String, e: JsonElement): PullRow {
    val stack = e["stack"]
    return PullRow(
        PullKey(environmentId, e.words("projectId"), e.words("host"), e.words("repository"), e.int("number")), e.words("title"), e.words("projectTitle"), e.at("author").words("login"),
        stateOf(e), checksOf(e.text("checksState")), e.words("reviewDecision"), e.int("additions"), e.int("deletions"), e.words("updatedAt"), e.text("mergeability") == "conflicting",
        e.flag("viewerReviewRequested"), e.list("labels").map { it.words("name") }, if (stack == null) "" else "${stack.int("position")} of ${stack.int("size")}",
        e.text("url")?.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty(),
        e.text("visibility") == "private", e.words("headBranch"), e.words("baseBranch"),
        e.at("author").words("avatarUrl"), e.list("labels").map { it.words("color") },
    )
}

enum class CheckTone { Passed, Failed, Running, Skipped, Waiting }

@Immutable
data class Check(val name: String, val about: String, val tone: CheckTone, val url: String?, val required: Boolean, val status: String = "")

internal fun checkOf(c: JsonElement): Check = Check(
    c.words("name"), c.words("description"),
    when (c.text("status")) {
        "success" -> CheckTone.Passed
        "failure" -> CheckTone.Failed
        "action-required" -> CheckTone.Waiting
        "pending" -> CheckTone.Running
        else -> CheckTone.Skipped
    },
    c.text("url")?.takeIf { it.startsWith("https://") }, c.flag("required"), c.words("status"),
)

/** Failed ones first, then what runs, then the rest. */
internal fun checksOf(list: List<JsonElement>): List<Check> = list.map(::checkOf).sortedBy { listOf(CheckTone.Failed, CheckTone.Waiting, CheckTone.Running, CheckTone.Passed, CheckTone.Skipped).indexOf(it.tone) }

@Immutable
data class Reaction(val content: String, val count: Int, val mine: Boolean) {
    val sign: String get() = Reactions[content] ?: "·"
}

val Reactions = mapOf("thumbs-up" to "👍", "thumbs-down" to "👎", "laugh" to "😄", "hooray" to "🎉", "confused" to "😕", "heart" to "❤️", "rocket" to "🚀", "eyes" to "👀")

fun reactionsOf(e: JsonElement?): List<Reaction> = e.list("reactions").map { Reaction(it.words("content"), it.int("count"), it.flag("viewerHasReacted")) }

/** [kind] as the machine names it; empty for a comment of a review thread. */
@Immutable
data class Comment(val id: String, val kind: String, val author: String, val bot: Boolean, val body: ProseText, val raw: String, val at: String, val path: String, val verdict: String, val reactions: List<Reaction>, val canEdit: Boolean, val avatar: String = "", val url: String = "", val reviewUrl: String = "", val confirmed: Boolean? = null)

internal fun commentOf(c: JsonElement, links: PullLinks? = null): Comment = Comment(
    c.words("id"), c.words("kind"), c.at("author").text("login") ?: "Somebody", c.at("author").flag("isBot"), ProseText.of(linked(c.words("body"), links)), c.words("body"), c.words("createdAt"), c.words("path"), c.words("reviewState"),
    reactionsOf(c), c.flag("canEdit"), c.at("author").words("avatarUrl"), c.words("url"), c.words("reviewUrl"), c.maybe("approvalConfirmed"),
)

/** A conversation at a line, or about the whole ([path] empty). */
@Immutable
data class Talk(val id: String, val path: String, val line: Int, val left: Boolean, val resolved: Boolean, val outdated: Boolean, val comments: List<Comment>, val more: Int, val cursor: String?, val canResolve: Boolean)

internal fun talkOf(t: JsonElement, links: PullLinks? = null): Talk {
    val comments = t.list("comments").map { commentOf(it, links) }
    return Talk(t.words("id"), t.words("path"), t.int("line"), t.text("side") == "left", t.flag("isResolved"), t.flag("isOutdated"), comments, maxOf(0, (t.long("commentCount") ?: 0L).toInt() - comments.size), t.text("nextCommentsCursor"), t.maybe("canResolve") != false)
}

@Immutable
data class Commit(val id: String, val title: String, val author: String, val at: String)

@Immutable
data class Activity(val comments: List<Comment>, val talks: List<Talk>, val commits: List<Commit>, val reactions: List<Reaction>, val isCut: Boolean, val approvers: List<String> = emptyList()) {
    /** Every comment, those of the conversations too. */
    val said: Sequence<Comment> get() = comments.asSequence() + talks.asSequence().flatMap { it.comments }
}

internal fun activityOf(a: JsonElement?, links: PullLinks? = null): Activity = Activity(
    a.list("comments").map { commentOf(it, links) }, (a.list("reviewThreads") + a.list("overviewThreads")).map { talkOf(it, links) },
    a.list("commits").map { c -> Commit(c.words("oid"), c.words("messageHeadline"), c.list("authors").firstOrNull().words("login"), c.words("committedDate")) }, reactionsOf(a),
    a.flag("commentsTruncated") || a.flag("reviewThreadsTruncated"), a.list("currentApprovers").map { it.words("login") }.filter { it.isNotEmpty() },
)

/** What the host can do and this viewer may. [mayWrite]: this device may change source control there (T3 `permissionAtom`). */
@Immutable
class Pull(val key: PullKey, internal val json: JsonElement, val mayWrite: Boolean = true) {
    val title = json.words("title")
    /** How its host links references in its text (T3 `changeRequestReferenceAutolinker`). */
    internal val links = PullLinks.of(key, json.text("provider"), json.text("url"))
    val body = ProseText.of(linked(json.words("body"), links))
    val raw = json.words("body")
    val url = json.words("url")
    val state = stateOf(json)
    val author = json.at("author").words("login")
    val head = json.words("headBranch")
    val base = json.words("baseBranch")
    val added = json.int("additions")
    val removed = json.int("deletions")
    val files = json.int("changedFiles")
    val headSha = json.text("headSha")
    val updatedAt = json.words("updatedAt")
    val isPrivate = json.text("visibility") == "private"
    val checks = checksOf(json.list("checks"))
    val labels = json.list("labels").map { it.words("name") to it.words("color") }
    val reviewers = json.list("reviewers").map { it.words("login") }
    val mergeability = json.words("mergeability")
    val behindBy = if (json.text("baseComparison") == "behind") maxOf(1, json.int("behindBy")) else 0
    val autoMerge: Boolean? = json.maybe("autoMergeEnabled")
    val workflowApprovals = json.int("workflowApprovalsRequired")
    val mergedBy = json.at("mergedBy").words("login")
    val project = json.words("projectTitle")
    val viewer = json.words("viewer")
    val queueRemoval = json.at("mergeQueueRemoval").text("reason")

    private val can = json["capabilities"]
    private val may = json["viewerPermissions"]

    /** Both the host and the viewer: a permission that is not said is there. */
    fun allows(action: String): Boolean = mayWrite && action in can.texts("actions") && (may == null || action in may.texts("actions"))
    val mergeMethods: List<String> get() = can.texts("mergeMethods").filter { m -> json.at("mergeCapabilities").maybe(m) ?: (m != "fast-forward") }
    val updateMethods: List<String> get() = can.texts("updateMethods").filter { m -> may["updateMethods"] == null || m in may.texts("updateMethods") }
    val canDiff: Boolean get() = can.flag("diff")
    val canComment: Boolean get() = mayWrite && can.flag("comment") && may.maybe("comment") != false
    val canReact: Boolean get() = mayWrite && can.flag("reactions")
    val canReview: List<String> get() = if (!mayWrite) emptyList() else can.at("review").texts("verdicts").filter { may["verdicts"] == null || it in may.texts("verdicts") }
    val canSpeakAtLines: Boolean get() = can.at("review").flag("inlineComment") && canReview.isNotEmpty()
    val canStretch: Boolean get() = can.at("review").flag("rangeComment")
    val canReply: Boolean get() = mayWrite && can.at("review").flag("reply") && may.maybe("comment") != false
    val canResolve: Boolean get() = mayWrite && can.at("review").flag("resolve") && may.maybe("resolve") != false
    val canRequest: Boolean get() = mayWrite && can.at("reviewers").flag("request") && may.maybe("requestReviewers") != false
    val canLabel: Boolean get() = mayWrite && can.flag("labels") && may.maybe("labels") != false
    val canEdit: Boolean get() = mayWrite && can.at("edit").flag("changeRequest") && may.maybe("editChangeRequest") != false
    val marksFiles: Boolean get() = can["viewedFiles"].asText != null
    val hasStacks: Boolean get() = can.flag("stacks")
}

internal fun mergeName(method: String): String = when (method) {
    "squash" -> "Squash and merge"
    "rebase" -> "Rebase and merge"
    "fast-forward" -> "Fast-forward"
    else -> "Merge"
}

/** Of `#rrggbb` or `rrggbb`; null for anything else. */
internal fun colourOf(hex: String): Long? = hex.removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.let { 0xFF000000 or it }

/** A body or a comment as markdown, with the host's references and emoji. */
internal fun linked(body: String, links: PullLinks?): String = PullText.markdown(body).let { links?.markdown(it) ?: it }
