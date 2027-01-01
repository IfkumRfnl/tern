package dev.terncode.protocol.model

import dev.terncode.protocol.json.Id
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

@Serializable
class ProviderSession : Entity {
    @Required override var id: Id = ""; internal set
    var driver: String = ""; internal set
    var providerInstanceId: Id = ""; internal set
    var status: String = ""; internal set
    var model: String? = null; internal set
    var capabilities: RawJson? = null; internal set
    var extensionStatuses: RawJson? = null; internal set
    var startupPhase: String? = null; internal set
    var startupPhaseThreadId: Id? = null; internal set
    var lastError: String? = null; internal set
}

@Serializable
class ProviderThread : Entity {
    @Required override var id: Id = ""; internal set
    var driver: String = ""; internal set
    var providerInstanceId: Id = ""; internal set
    var providerSessionId: Id? = null; internal set
    var appThreadId: Id? = null; internal set
    var nativeThreadRef: RawJson? = null; internal set
    var status: String = ""; internal set
    var firstRunOrdinal: Long? = null; internal set
    var pendingBackgroundTasks: RawJson? = null; internal set
    var contextUsage: RawJson? = null; internal set
    var updatedAt: String = ""; internal set
    var nativeMetadata: RawJson? = null; internal set
    var goal: RawJson? = null; internal set

    /** A queued provider thread reserves a seat for the next run; it does not own the thread yet. */
    val isQueuedPlaceholder: Boolean
        get() = status == "not_loaded" && firstRunOrdinal == null && nativeThreadRef == null && providerSessionId == null
}

@Serializable
class ProviderTurn : Entity {
    @Required override var id: Id = ""; internal set
    var providerThreadId: Id = ""; internal set
    var runAttemptId: Id? = null; internal set
    var ordinal: Long = 0; internal set
    var status: String = ""; internal set

    /** The provider never took this turn's prompt: it was not delivered. */
    var promptDropped: Boolean = false; internal set

    var completedAt: String? = null; internal set
    var nativeTurnRef: RawJson? = null; internal set
    var turnTokenUsage: RawJson? = null; internal set

    /** Settable so that the reducer can keep what an update leaves out. */
    var tokenUsage: RawJson? = null
}

@Serializable
class ContextTransfer : Entity {
    @Required override var id: Id = ""; internal set
    var type: String = ""; internal set
    var status: String = ""; internal set
    var sourceThreadId: Id? = null; internal set
    var targetThreadId: Id? = null; internal set
    var sourcePoint: RawJson? = null; internal set
    var sourceProviderInstanceId: Id? = null; internal set
    var sourceTokenUsage: RawJson? = null; internal set
    var resolution: RawJson? = null; internal set

    /** Why it cannot be delivered. */
    var error: String? = null; internal set
}
