// Ported from T3 Code packages/client-runtime/src/connection/registry.ts (`followServerLabel`) and connection/routes.ts
// (`routesWithLabel`) at 8623a6c9c (#49799) (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.store.EnvironmentRecord
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A machine's name is the one it gives itself (its `environmentName` setting, else its host name). Pure. */
internal object MachineNames {
    /** The descriptor's `label` in a configuration, as it is shown; null when it says none. */
    fun reported(config: JsonObject): String? {
        val label = ((config["environment"] as? JsonObject)?.get("label") as? JsonPrimitive)?.takeIf { it.isString }?.content
        return label?.takeIf { it.isNotBlank() }?.let(PairingDesk::shown)
    }

    /** The record under the name its machine reports; null when it has that one already. */
    fun renamed(record: EnvironmentRecord, name: String): EnvironmentRecord? =
        record.takeIf { it.label != name }?.copy(label = name, updatedAt = System.currentTimeMillis())
}
