// Holding a new thread until its machine is back follows T3 Code apps/mobile/src/state/pending-new-tasks-model.ts
// (isQueuedCreationSending: connected and its shell live) and threadOutboxDelivery.ts (the drain waits, it does not fail)
// at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Waiting for a machine that is not there, as long as it takes. */
internal object MachineWait {
    fun online(backend: Backend, environmentId: String): Boolean = backend.inbox.environment(environmentId)?.link?.online == true

    /** True once the machine is there; false when it is no longer paired (nothing will take the thread then). */
    suspend fun until(backend: Backend, environmentId: String): Boolean = backend.inbox.state
        .map { s -> s.environments.firstOrNull { it.id == environmentId }.let { e -> if (e == null) false else if (e.link.online) true else null } }
        .first { it != null } == true
}
