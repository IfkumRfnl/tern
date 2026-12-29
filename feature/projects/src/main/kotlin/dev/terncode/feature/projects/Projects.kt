package dev.terncode.feature.projects

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.asText
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.items
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.project.ProjectMark
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One project on one machine, as its shell says it. */
@Immutable
data class Project(
    val environmentId: String,
    val id: String,
    val title: String,
    val folder: String,
    val repository: String,
    val pinned: Boolean,
    val archived: Boolean,
    val icon: JsonElement?,
    val scripts: List<JsonObject>,
    val folders: List<Tracked>,
    /** How it is drawn. */
    val mark: ProjectMark? = null,
    /** Its own model for new threads, as a server says it that keeps it with the project and not in its settings. */
    val defaultModel: JsonElement? = null,
)

/** A folder the project works in besides its own. [found]: the machine found it, nobody added it. */
@Immutable
data class Tracked(val path: String, val name: String, val found: Boolean)

@Immutable
data class Script(val id: String, val name: String, val command: String, val icon: String, val onCreate: Boolean, val onSettle: Boolean, val stopOnSettle: Boolean, val preview: String) {
    /** [before] keeps what this app does not show. */
    fun encode(before: JsonObject?): JsonObject {
        val own = buildJsonObject {
            put("id", id)
            put("name", name)
            put("command", command)
            put("icon", icon)
            put("runOnWorktreeCreate", onCreate)
            put("runOnSettle", onSettle)
            put("stopOnSettle", stopOnSettle)
            if (preview.isNotEmpty()) put("previewUrl", preview)
        }
        return JsonObject(before.orEmpty().filterKeys { it != "previewUrl" } + own)
    }

    companion object {
        fun of(o: JsonElement) = Script(o.words("id"), o.words("name"), o.words("command"), o.words("icon").ifEmpty { "play" }, o.flag("runOnWorktreeCreate"), o.flag("runOnSettle"), o.flag("stopOnSettle"), o.words("previewUrl"))
    }
}

@Immutable
data class Clone(val environmentId: String, val projectId: String, val name: String, val phase: String, val line: String, val error: String) {
    val hasFailed: Boolean get() = phase == "failed"

    companion object {
        fun of(environmentId: String, e: JsonElement): Clone {
            val stage = when (e.text("stage")) {
                "connecting" -> "Connecting"
                "counting" -> "Counting objects"
                "receiving" -> "Receiving objects"
                "resolving" -> "Resolving deltas"
                else -> "Checking out files"
            }
            val line = listOfNotNull(stage, e.long("percent")?.let { "$it%" }, if (e.flag("stalled")) "Stalled" else e.text("detail")?.ifEmpty { null }).joinToString(" · ")
            return Clone(environmentId, e.words("projectId"), e.at("repository", "nameWithOwner").asText ?: lastOf(e.words("destinationPath")), e.words("phase"), line, e.words("error"))
        }
    }
}

/** A host a repository can come from, when it is signed in there. */
@Immutable
data class SourceHost(val kind: String, val label: String, val account: String)

/** A path as it was typed or picked: exactly, edge spaces too, as T3 keeps paths (#47804); empty when it is only spaces. */
internal fun typedPath(text: String): String = if (text.isBlank()) "" else text

internal fun lastOf(path: String): String = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')

private val GitClone = Regex("^git\\s+clone\\s+(?=(?:https?://|ssh://|git@)[^\\s\"'&;|]+$)")
private val GhClone = Regex("^gh\\s+repo\\s+clone\\s+(\\S+)$")
private val Shorthand = Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9._-]+")

/**
 * What was pasted as an address to clone: `git clone <address>`, `gh repo clone owner/name` and `owner/name` of GitHub too;
 * a command with options stays as typed (T3 `normalizePastedCloneUrl`, client-runtime operations/projects.ts at 331f31e11).
 */
internal fun cloneAddress(typed: String): String {
    val plain = typed.trim().replace(GitClone, "")
    val short = GhClone.find(plain)?.groupValues?.get(1) ?: plain
    return if (Shorthand.matches(short)) "https://github.com/${short.removeSuffix(".git")}.git" else plain
}

/** The folder name of an address: the last part, without `.git`. Empty when there is none. */
internal fun folderOf(address: String): String {
    val plain = address.trim().substringBefore('?').substringBefore('#').trimEnd('/', '\\').let { if (it.endsWith("/.git") && !it.endsWith("~/.git")) it.removeSuffix("/.git") else it }
    val parts = plain.substringAfter("://").split('/', '\\', ':').filter { it.isNotBlank() }
    val hasHost = "://" in plain || Regex("^[^/\\\\:]+@[^/\\\\:]+:.*").matches(plain)
    if (hasHost && parts.size < 2) return ""
    return parts.lastOrNull()?.removeSuffix(".git").orEmpty()
}

private fun slashOf(folder: String) = if ('\\' in folder && '/' !in folder) '\\' else '/'

internal fun join(folder: String, name: String): String = when {
    name.isEmpty() -> folder
    folder.endsWith('/') || folder.endsWith('\\') -> folder + name
    else -> folder + slashOf(folder) + name
}

internal fun parentOf(path: String): String? {
    val p = path.trimEnd('/', '\\')
    val i = p.lastIndexOfAny(charArrayOf('/', '\\'))
    return when {
        p.isEmpty() || i < 0 -> null
        i == 0 -> "/"
        else -> p.substring(0, i + 1)
    }
}

internal fun same(a: String, b: String) = a.replace('\\', '/').trimEnd('/').equals(b.replace('\\', '/').trimEnd('/'), ignoreCase = a.getOrNull(1) == ':')

/** What the phone knows of projects, and what can be done to them. Main thread. */
@Stable
class Projects(
    private val machines: () -> List<MachineCalls>,
    val all: StateFlow<List<Project>>,
    private val tell: (String) -> Unit,
    main: CoroutineContext = Dispatchers.Main.immediate,
    /** A clone of an address has begun. */
    private val cloned: (MachineCalls, String) -> Unit = { _, _ -> },
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val running = mutableStateMapOf<String, List<Clone>>()
    val clones: List<Clone> get() = running.values.flatten().filter { it.phase == "running" || it.phase == "failed" }
    var busy by mutableStateOf(false)
        private set

    /** Why the last thing was not done. */
    var trouble by mutableStateOf("")
        private set

    init {
        for (m in machines()) scope.launch {
            m.follow("subscribeProjectClones").collect { t -> if (t is Told.Value) running[m.environmentId] = t.value.items.map { Clone.of(m.environmentId, it) } }
        }
    }

    val online: List<MachineCalls> get() = machines().filter { it.online.value }

    fun machine(environmentId: String): MachineCalls? = machines().firstOrNull { it.environmentId == environmentId }

    fun forget() {
        trouble = ""
    }

    /** Where new things go by default on a machine. */
    fun base(m: MachineCalls): String = m.config.value.at("settings", "addProjectBaseDirectory").asText?.ifBlank { null } ?: newRoot(m).ifEmpty { "~/" }

    /** Where the machine makes new projects; empty for one that cannot. */
    fun newRoot(m: MachineCalls): String = m.config.value.words("newProjectsRoot")

    suspend fun hosts(m: MachineCalls): List<SourceHost> = m.ask("server.discoverSourceControl").value.list("sourceControlProviders")
        .filter { it.text("status") == "available" && it["auth"].text("status") == "authenticated" }
        .map { SourceHost(it.words("kind"), it.words("label"), it.at("auth", "account").let { a -> a.asText ?: a.words("value") }) }

    /** The folders in a path; what is wrong instead. [missing]: there is no such folder. */
    class Listing(val parent: String, val folders: List<Pair<String, String>>, val words: String, val missing: Boolean)

    suspend fun browse(m: MachineCalls, path: String): Listing {
        val dir = if (path.endsWith('/') || path.endsWith('\\')) path else path + slashOf(path)
        val answer = m.ask("filesystem.browse", buildJsonObject { put("partialPath", dir) })
        val json = answer.value ?: return Listing(path, emptyList(), answer.trouble(m.name).orEmpty(), (answer as? Answer.Refused)?.error.flag("pathMissing"))
        return Listing(json.words("parentPath"), json.list("entries").map { it.words("name") to it.words("fullPath") }, "", false)
    }

    /** The address to clone and its name; null with [trouble] when it is not there. */
    suspend fun lookUp(m: MachineCalls, host: SourceHost, repository: String): Pair<String, String>? {
        val answer = m.ask("sourceControl.lookupRepository", buildJsonObject {
            put("provider", host.kind)
            put("repository", repository.trim())
        }, 60_000)
        trouble = answer.trouble(m.name).orEmpty()
        return answer.value?.let { it.words("url").trimEnd('/') to it.words("nameWithOwner") }
    }

    /** A new one by name; [host] also gets a private repository for it. [then] gets the project when it is in the list. */
    fun create(m: MachineCalls, name: String, host: SourceHost?, then: (Project) -> Unit) = act {
        val answer = m.ask("projects.createNew", buildJsonObject { put("name", name.trim().take(200)) }, LONG)
        val json = answer.value ?: return@act fail(answer.trouble(m.name))
        json.text("commitError")?.let { tell("Made, without a first commit: $it") }
        // It goes on when the page is left.
        if (host != null) CoroutineScope(SupervisorJob() + Dispatchers.Main).launch { publish(m, host, json.words("workspaceRoot")) }
        found(m, json.words("projectId"), then)
    }

    private suspend fun publish(m: MachineCalls, host: SourceHost, folder: String) {
        val answer = m.ask("sourceControl.publishRepository", buildJsonObject {
            put("cwd", folder)
            put("provider", host.kind)
            put("repository", listOf(host.account, lastOf(folder)).filter { it.isNotEmpty() }.joinToString("/"))
            put("visibility", "private")
        }, LONG)
        tell(answer.trouble(m.name)?.let { "The repository was not made: $it" } ?: "The repository is on ${host.label}")
    }

    /** A folder that is there. One that is a project already is opened. */
    fun add(m: MachineCalls, folder: String, then: (Project) -> Unit) {
        all.value.firstOrNull { it.environmentId == m.environmentId && same(it.folder, folder) }?.let { return then(it) }
        act {
            val id = UUID.randomUUID().toString()
            val answer = mutate(m, "project.create", id) {
                put("title", lastOf(folder).ifEmpty { folder })
                put("workspaceRoot", folder)
            }
            if (answer is Answer.Given) found(m, id, then) else fail(answer.trouble(m.name))
        }
    }

    fun clone(m: MachineCalls, address: String, folder: String, then: (Project) -> Unit) = act {
        val id = UUID.randomUUID().toString()
        val answer = m.ask("projectClone.start", buildJsonObject {
            put("projectId", id)
            put("title", lastOf(folder).ifEmpty { folder })
            put("createdAt", Instant.now().toString())
            put("remoteUrl", address)
            put("destinationPath", folder)
        }, LONG)
        val json = answer.value ?: return@act fail(answer.trouble(m.name))
        cloned(m, address)
        found(m, json.words("projectId").ifEmpty { id }, then)
    }

    private suspend fun found(m: MachineCalls, id: String, then: (Project) -> Unit) {
        fun List<Project>.it() = firstOrNull { it.environmentId == m.environmentId && it.id == id }
        val project = withTimeoutOrNull(WAIT) { all.first { it.it() != null } }?.it()
        if (project == null) fail("It was made, but has not reached this phone yet. It will be in the list soon.") else then(project)
    }

    fun cancel(c: Clone) = clone(c, "projectClone.cancel")

    fun retry(c: Clone) = clone(c, "projectClone.retry")

    private fun clone(c: Clone, method: String) {
        val m = machine(c.environmentId) ?: return
        scope.launch { m.ask(method, buildJsonObject { put("projectId", c.projectId) }).trouble(m.name)?.let(tell) }
    }

    fun update(p: Project, body: JsonObjectBuilder.() -> Unit) {
        val m = machine(p.environmentId) ?: return
        scope.launch { mutate(m, "project.update", p.id, body).trouble(m.name)?.let(tell) }
    }

    fun remove(p: Project, then: () -> Unit) {
        val m = machine(p.environmentId) ?: return
        act {
            val answer = mutate(m, "project.delete", p.id) { put("force", true) }
            if (answer is Answer.Given) then() else fail(answer.trouble(m.name))
        }
    }

    fun setIcon(p: Project, emoji: String?) = update(p) {
        if (emoji == null) put("projectIcon", JsonNull) else put("projectIcon", buildJsonObject {
            put("kind", "emoji")
            put("emoji", emoji)
        })
    }

    private suspend fun mutate(m: MachineCalls, type: String, id: String, body: JsonObjectBuilder.() -> Unit): Answer = m.ask("projects.mutate", buildJsonObject {
        put("type", type)
        put("commandId", "command-${UUID.randomUUID()}")
        put("projectId", id)
        body()
    })

    private fun fail(words: String?) {
        trouble = words.orEmpty()
    }

    private fun act(body: suspend () -> Unit) {
        if (busy) return
        busy = true
        trouble = ""
        scope.launch {
            try {
                body()
            } finally {
                busy = false
            }
        }
    }

    override fun close() = scope.cancel()

    private companion object {
        const val LONG = 180_000L
        const val WAIT = 15_000L
    }
}
