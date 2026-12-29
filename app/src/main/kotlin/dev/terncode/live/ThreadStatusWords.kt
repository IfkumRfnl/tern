// The words follow T3 Code apps/mobile/src/features/threads/floating-working-status.ts (connectionFloatingStatus,
// connectionRetryLabel), packages/client-runtime/src/state/threadExecution.ts (deriveProviderExtensionStatuses) and
// apps/mobile/src/features/threads/ThreadRouteScreen.tsx (headerOriginLabel) at 678a906e (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.model.ExtensionBar
import dev.terncode.feature.thread.view.SideChatMark
import dev.terncode.feature.thread.view.Unopened
import dev.terncode.feature.thread.view.UnopenedKind
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus
import dev.terncode.sync.thread.ThreadData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What a thread's status bar and header say beside its own work. Pure but for what [Backend] knows. */
internal object ThreadStatusWords {
    /** Why the machine is not reached, for the bar; null while it connects, is connected, or is switched off by the user. */
    fun connection(host: String, status: SessionStatus?, isOn: Boolean): String? {
        if (status == null) return null
        if (!isOn || status.state == SessionState.Paused) return "$host is not connected"
        return when (status.state) {
            SessionState.Ready -> null
            SessionState.Blocked -> when (status.problem) {
                SessionProblem.ClientTooOld, SessionProblem.ServerTooOld -> "Client not supported"
                SessionProblem.ApprovalPending -> null
                null -> "Failed to connect to $host"
                else -> "Failed to connect to $host: ${Diagnoses.of(host, status, false, emptyList(), null, "")?.headline ?: status.problem}"
            }
            else -> null
        }
    }

    /** After the machine's name in the header while the connection tries again on its own. */
    fun retry(status: SessionStatus?): String? = when {
        status == null || status.state == SessionState.Ready || status.state == SessionState.Paused -> null
        status.problem == SessionProblem.ApprovalPending -> "Awaiting device approval"
        status.state == SessionState.Blocked -> null
        status.problem == null -> "Reconnecting…"
        else -> "Retrying connection…"
    }

    fun connection(backend: Backend, env: String): String? {
        val machine = backend.machine(env) ?: return null
        return connection(machine.name, machine.status, machine.record.isEnabled)
    }

    fun retry(backend: Backend, env: String): String? = backend.machine(env)?.takeIf { it.record.isEnabled }?.let { retry(it.status) }

    /** Why the thread cannot come yet (T3 ThreadRouteScreen); null while it can, or is on its way. */
    fun unopened(status: SessionStatus?, isOn: Boolean, known: Boolean, name: String): Unopened? = when {
        !known -> Unopened(UnopenedKind.NoMachine, name)
        !isOn || status?.state == SessionState.Paused -> Unopened(UnopenedKind.SwitchedOff, name)
        status == null || status.state == SessionState.Ready -> null
        status.problem == SessionProblem.ClientTooOld || status.problem == SessionProblem.ServerTooOld -> Unopened(UnopenedKind.Unsupported, name)
        status.state == SessionState.Blocked || status.state == SessionState.Backoff -> Unopened(UnopenedKind.Unreachable, name)
        else -> Unopened(UnopenedKind.Connecting, name)
    }

    fun unopened(backend: Backend, env: String): Unopened? {
        val machine = backend.machine(env)
        // Before the machines are read, nothing is said.
        val known = machine != null || backend.inbox.environment(env) != null || backend.inbox.state.value.environments.isEmpty()
        return unopened(machine?.status, machine?.record?.isEnabled != false, known, machine?.name ?: backend.inbox.environment(env)?.name.orEmpty())
    }

    fun turnOn(backend: Backend, env: String, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) { MachineSwitch.switch(backend, env, true) }
    }

    /** Only the session of the provider the thread has chosen speaks, and not once it has stopped. */
    fun extension(data: ThreadData?): ExtensionBar? {
        val thread = data?.thread ?: return null
        val instanceId = thread.modelSelection.instanceId
        val records = data.records
        val active = records.providerThreads.firstOrNull { it.id == thread.activeProviderThreadId }
        if (active != null && active.providerInstanceId != instanceId) return null
        val session = records.providerSessions.lastOrNull { it.providerInstanceId == instanceId && (active == null || it.id == active.providerSessionId) }
        if (session == null || session.status == "stopped") return null
        val raw = session.extensionStatuses ?: return null
        val texts = (runCatching { raw.parse() }.getOrNull() as? JsonArray).orEmpty()
            .mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } }
        return ExtensionBar.of(texts)
    }

    /** The side chats beside the thread, with what they ask for. */
    fun sideChats(all: List<dev.terncode.protocol.model.ShellThread>): List<SideChatMark> = all.map {
        SideChatMark(it.id, it.title.ifEmpty { "Side chat" }, when (it.pendingRuntimeRequest?.kind) { null, "auth_refresh" -> null; "user_input" -> "input"; else -> "approval" })
    }

    /** T3 ThreadGuestShareBar's words, while the thread has a guest link. */
    fun guest(data: ThreadData?, now: Long = System.currentTimeMillis()): String? {
        val share = data?.thread?.guestShare?.let { runCatching { it.parse() as? JsonObject }.getOrNull() } ?: return null
        val expires = (share["expiresAt"] as? JsonPrimitive)?.contentOrNull?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
        if (expires != null && expires <= now) return "Guest link expired"
        val name = (share["guestName"] as? JsonPrimitive)?.contentOrNull?.ifEmpty { null }
        return if (name == null) "Guest link active" else "$name is a guest"
    }

    /** "Subagent of {title}" for a linked machine's delegated task, else "From {origin}". */
    fun origin(backend: Backend, data: ThreadData?): String? {
        val thread = data?.thread ?: return null
        fun obj(raw: dev.terncode.protocol.model.RawJson?) = raw?.let { runCatching { it.parse() as? JsonObject }.getOrNull() }
        fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
        obj(thread.delegatedFrom)?.let { d ->
            val env = d.text("environmentId")
            val id = d.text("threadId")
            val known = if (env != null && id != null) backend.inbox.row(ThreadKey(env, id))?.title else null
            return "Subagent of ${known ?: d.text("title").orEmpty()}"
        }
        return obj(thread.linkOrigin)?.text("label")?.ifEmpty { null }?.let { "From $it" }
    }
}
