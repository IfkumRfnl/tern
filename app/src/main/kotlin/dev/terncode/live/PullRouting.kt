// Ported from T3 Code packages/client-runtime/src/state/pullRequestRouting.ts and connection/pullRequestRoutingPermissions.ts at
// bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.net.Routes
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What a machine's source control access may be used for by the others. */
internal enum class PullTrust(val wire: String) { Off("off"), Read("read"), Act("read-write") }

/** The user's trust in each machine, on this phone only. It belongs to the saved addresses: another one, and it is gone. Thread-safe. */
internal class PullTrusts(private val file: WholeFile) {
    private class Given(val key: String, val trust: PullTrust)

    private val all by lazy {
        ConcurrentHashMap(file.read { f -> List(f.readInt()) { f.readUTF() to Given(f.text(), PullTrust.entries[f.readInt()]) }.toMap() }.orEmpty())
    }

    fun of(environmentId: String, routesJson: String): PullTrust = all[environmentId]?.takeIf { it.key == key(routesJson) }?.trust ?: PullTrust.Off

    val isAnyGiven: Boolean get() = all.size > 1

    fun set(environmentId: String, routesJson: String, trust: PullTrust): Boolean = write { if (trust == PullTrust.Off) all.remove(environmentId) else all[environmentId] = Given(key(routesJson), trust) }

    fun forget(environmentId: String) {
        if (all.containsKey(environmentId)) write { all.remove(environmentId) }
    }

    @Synchronized
    private fun write(change: () -> Unit): Boolean {
        change()
        val now = all.toMap()
        return file.write { f ->
            f.writeInt(now.size)
            now.forEach { (id, g) ->
                f.writeUTF(id)
                f.text(g.key)
                f.writeInt(g.trust.ordinal)
            }
        }
    }

    private fun key(routesJson: String) = Routes.decode(routesJson).map { "${it.source} ${it.address}" }.sorted().joinToString("\n")
}

/** A machine as the routing sees it. */
internal interface RoutedMachine {
    val environmentId: String
    val isOnline: Boolean
    val trust: PullTrust

    /** Whether it knows `pullRequests.checks`. */
    val hasChecks: Boolean

    /** To that machine itself, whatever the routing. */
    suspend fun here(method: String, payload: JsonObject, millis: Long): Answer
}

/**
 * Questions about a pull request, answered by whichever trusted machine is signed in to the same host with the same account.
 * No sign-in crosses the wire: only the host's name and the account's id, which the machine that answers checks again.
 */
internal class PullRouting(private val machines: () -> List<RoutedMachine>, private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default), private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Identity(val json: JsonElement?, val until: Long)

    private val identities = ConcurrentHashMap<String, Identity>()

    /** Which machines have answered for a pull request: they forget it when it changes. */
    private val used = ConcurrentHashMap<String, Set<String>>()

    suspend fun ask(origin: RoutedMachine, method: String, payload: JsonObject, millis: Long): Answer {
        val isRead = method in READS
        val ref = refOf(if (method == INVALIDATE) payload["reference"] as? JsonObject else payload)
        if (method == INVALIDATE) return origin.here(method, payload, millis).also { if (ref != null) forget(origin, ref, false) }
        if (ref == null || !isRead && method !in WRITES) return origin.here(method, payload, millis)
        val others = machines().filter { it.environmentId != origin.environmentId && it.isOnline && allows(origin, it, !isRead) && (method != CHECKS || it.hasChecks) }
        val identity = if (others.isEmpty()) null else identity(origin, "pullRequests.routing", ref, "${ref.text("projectId")}/${hostAndName(ref)}", isRead)
        val host = identity.text("host")
        val account = identity.text("accountId")
        if (host == null || account == null) return origin.here(method, payload, millis).also { if (!isRead && it is Answer.Given) forget(origin, ref, method == VIEWED) }
        val guarded = JsonObject(payload + buildMap {
            put("host", JsonPrimitive(host))
            put("expectedAccountId", JsonPrimitive(account))
            if (isRead) put("allowStale", JsonPrimitive(false))
        })
        // The machine that holds the project acts itself while it can; what is only read, the others answer first.
        var last: Answer = Answer.None
        var isTried = false
        for (m in if (isRead) others + origin else listOf(origin) + others) {
            val isOther = m !== origin
            if (isOther && !isSame(m, identity, ref, isRead)) continue
            // It may have changed while the machine was asked who it is.
            if (isOther && !allows(origin, m, !isRead)) continue
            // A machine that is away is waited for, and the action goes out if it comes back: whether it did could not be told then.
            if (!isRead && !m.isOnline) continue
            isTried = true
            last = m.here(method, guarded, if (isRead) minOf(millis, READ_MILLIS) else millis)
            if (last is Answer.Given) {
                remember(origin, ref, m)
                if (!isRead) forget(origin, ref, method == VIEWED)
                return if (isOther) Answer.Given(asked(origin, ref, identity, method, last.value)) else last
            }
            // Something that may have been done is not done again elsewhere.
            if (!isRead && !wasNotTried(last)) return last
        }
        if (!isTried) return origin.here(method, payload, millis)
        // As if there were no routing: the machine may still have an older answer.
        return if (isRead && method in STALE_IS_FINE && (payload["allowStale"] as? JsonPrimitive)?.content != "false") origin.here(method, payload, millis) else last
    }

    private fun allows(a: RoutedMachine, b: RoutedMachine, acts: Boolean) = listOf(a, b).all { if (acts) it.trust == PullTrust.Act else it.trust != PullTrust.Off }

    private fun wasNotTried(a: Answer) = a is Answer.Refused && a.error.text("operation") == "routeIdentity"

    private suspend fun isSame(m: RoutedMachine, identity: JsonElement?, ref: JsonObject, isRead: Boolean): Boolean {
        val host = identity.text("host") ?: return false
        val question = buildJsonObject {
            put("host", host)
            put("repository", ref.text("repository").orEmpty())
        }
        val other = identity(m, "pullRequests.routingIdentity", question, "$host/${ref.text("repository")}".lowercase(), isRead) ?: return false
        return other.text("provider") == identity.text("provider") && other.text("host").equals(host, ignoreCase = true) && other.text("accountId") == identity.text("accountId")
    }

    /** Who [m] is there; null when it cannot say. Kept a moment for reads: a page asks many things at once. The guard goes with each of them. */
    private suspend fun identity(m: RoutedMachine, method: String, question: JsonObject, about: String, isRead: Boolean): JsonElement? {
        val key = "${m.environmentId} $method $about"
        if (isRead) identities[key]?.takeIf { it.until > now() }?.let { return it.json }
        val json = m.here(method, question, IDENTITY_MILLIS).value
        if (identities.size > MOST) identities.clear()
        identities[key] = Identity(json, now() + IDENTITY_KEPT)
        return json
    }

    /** In the words of the machine that was asked. It is told the state too: its threads are linked with the pull request. */
    private fun asked(origin: RoutedMachine, ref: JsonObject, identity: JsonElement?, method: String, value: JsonElement): JsonElement {
        val json = value as? JsonObject ?: return value
        json.text("state")?.let { state ->
            scope.launch {
                origin.here("pullRequests.reportState", buildJsonObject {
                    put("reference", ref)
                    put("state", state)
                    json["isDraft"]?.let { put("isDraft", it) }
                }, READ_MILLIS)
            }
        }
        if ("projectId" !in json) return json
        val own = buildMap<String, JsonElement> {
            ref["projectId"]?.let { put("projectId", it) }
            if (method == DETAIL) for (k in listOf("projectTitle", "workspaceRoot")) (identity as? JsonObject)?.get(k)?.let { put(k, it) }
        }
        return JsonObject(json + own)
    }

    private fun remember(origin: RoutedMachine, ref: JsonObject, by: RoutedMachine) {
        if (used.size > MOST) used.clear()
        used.merge("${origin.environmentId} ${keyOf(ref)}", setOf(by.environmentId)) { a, b -> a + b }
    }

    private fun forget(origin: RoutedMachine, ref: JsonObject, filesOnly: Boolean) {
        val by = used["${origin.environmentId} ${keyOf(ref)}"] ?: return
        for (m in machines()) if (m.environmentId in by + origin.environmentId && m.isOnline && (m.environmentId == origin.environmentId || allows(origin, m, false))) scope.launch {
            m.here(INVALIDATE, buildJsonObject {
                put("reference", ref)
                if (filesOnly) put("filesViewedOnly", true)
            }, IDENTITY_MILLIS)
        }
    }

    companion object {
        private const val INVALIDATE = "pullRequests.invalidate"
        private const val CHECKS = "pullRequests.checks"
        private const val DETAIL = "pullRequests.detail"
        private const val VIEWED = "pullRequests.setFilesViewed"
        private const val IDENTITY_MILLIS = 2_000L
        private const val IDENTITY_KEPT = 30_000L
        private const val READ_MILLIS = 30_000L
        private const val MOST = 256

        private fun all(vararg names: String) = names.mapTo(HashSet()) { "pullRequests.$it" }

        private val READS = all("summary", "stack", "detail", "preview", "checks", "activity", "artifacts", "threadComments", "diffFileContents", "filesViewed", "changeBreakdown", "reviewerCandidates", "labelCandidates")

        /** Review guides are not among them: each machine keeps its own. */
        private val WRITES = all("setFilesViewed", "runAction", "update", "comment", "updateComment", "submitReview", "replyToThread", "setReaction", "setThreadResolution", "requestReviewers", "setLabels")
        private val STALE_IS_FINE = all("summary", "detail")

        fun concerns(method: String) = method.startsWith("pullRequests.") && (method in READS || method in WRITES || method == INVALIDATE)

        private fun refOf(o: JsonObject?): JsonObject? {
            if (o == null || o.text("projectId") == null || o.text("repository") == null || o.long("number") == null) return null
            return JsonObject(o.filterKeys { it == "projectId" || it == "host" || it == "repository" || it == "number" })
        }

        private fun hostAndName(ref: JsonObject) = "${ref.text("host").orEmpty()}/${ref.text("repository")}".lowercase()

        /** Without the host: some questions name it and others do not. */
        private fun keyOf(ref: JsonObject) = "${ref.text("projectId")}/${ref.text("repository")?.lowercase()}#${ref.long("number")}"
    }
}

/** [calls] with what the phone keeps of the machine. */
internal class RoutedCalls(private val calls: LiveCalls, private val backend: Backend) : RoutedMachine {
    override val environmentId: String get() = calls.environmentId
    override val isOnline: Boolean get() = calls.online.value
    override val trust: PullTrust get() = backend.machine(environmentId)?.record?.takeIf { it.isEnabled }?.let { backend.pullTrusts.of(it.id, it.routesJson) } ?: PullTrust.Off
    override val hasChecks: Boolean get() = calls.config.value.at("environment", "capabilities").flag("pullRequestChecks")
    override suspend fun here(method: String, payload: JsonObject, millis: Long): Answer = calls.here(method, payload, millis)
}
