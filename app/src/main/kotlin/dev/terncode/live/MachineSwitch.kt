// T3 Code's Enable/Off switch of an environment, apps/mobile/src/features/connection/ConnectionEnvironmentRow.tsx at 2fe9f932
// (MIT, see NOTICE): off, it stops connecting and stays listed.
package dev.terncode.live

import dev.terncode.net.Routes
import dev.terncode.store.EnvironmentRecord

internal object MachineSwitch {
    /**
     * Switched off by the user: it keeps its ways and is listed, disconnected. One that is off with no way left is one
     * that a sign-out took (T3Connect): that one is not listed.
     */
    fun isOff(record: EnvironmentRecord): Boolean = !record.isEnabled && Routes.decode(record.routesJson).isNotEmpty()

    /** The record as switched; null when it is so already. */
    fun switched(record: EnvironmentRecord, on: Boolean, now: Long): EnvironmentRecord? =
        record.takeIf { it.isEnabled != on && (on || Routes.decode(it.routesJson).isNotEmpty()) }?.copy(isEnabled = on, updatedAt = now)

    /** Blocking: the store is written, and the machine stops or starts connecting. */
    fun switch(backend: Backend, environmentId: String, on: Boolean) = backend.changeMachine(environmentId) { switched(it, on, System.currentTimeMillis()) }
}
