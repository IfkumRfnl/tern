// Why an access is not to be had follows T3 Code packages/client-runtime/src/contractLabels.ts (managedRuntimeModeDenial,
// managedRuntimeModeCeilingMessage, providerRuntimeModeLimitMessage) and apps/mobile/src/features/threads/thread-settings-options.ts
// (withManagedRuntimeModeLimits, withProviderRuntimeModeLimits) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.RunSettings
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The accesses a thread cannot have, with the reason: above the organisation's ceiling, or refused by the provider in this
 * folder. The picker shows them greyed with the reason and does not take them (T3 #thread-settings-options).
 */
internal object AccessLimits {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The provider's own limits by instance and folder, once asked; asked again after a new process. */
    private val limits = ConcurrentHashMap<String, Map<Access, String>>()
    private val asking = ConcurrentHashMap.newKeySet<String>()

    /** T3's words for a ceiling (managedRuntimeModeCeilingMessage). */
    fun ceilingWords(organization: String, ceiling: Access): String = "$organization limits threads to ${T3_LABELS.getValue(ceiling)}."

    /** Modes above the managed ceiling, with its reason. [policy] is the machine's `managedPolicy`. */
    fun managed(policy: JsonElement?): Map<Access, String> {
        val ceiling = policy.at("limits").text("maxRuntimeMode")?.let { w -> Access.entries.firstOrNull { it.wire == w } } ?: return emptyMap()
        val words = ceilingWords(policy.text("organization") ?: "Your organization", ceiling)
        return Access.entries.filter { it > ceiling }.associateWith { words }
    }

    /** Why a provider cannot run [mode] here; only Claude's auto mode reports limits today. */
    fun providerWords(reason: String?): String? = when (reason) {
        null -> null
        "managed-settings" -> "Your organization's Claude settings turn auto mode off."
        "user-settings" -> "Your Claude settings turn auto mode off."
        "project-settings" -> "This project's Claude settings turn auto mode off."
        else -> "Claude's settings turn auto mode off."
    }

    /**
     * What is denied now for [instanceId] in [folder]: the ceiling's reason first, then the provider's. The provider's limits are
     * asked for once in the background; [changed] hears when they come.
     */
    fun denied(backend: Backend, environmentId: String, instanceId: String, folder: String, changed: () -> Unit): Map<Access, String> {
        val calls = backend.calls(environmentId)
        val managed = managed(calls.config.value["managedPolicy"])
        if (instanceId.isEmpty() || folder.isEmpty()) return managed
        val key = "$environmentId\u0000$instanceId\u0000$folder"
        val provider = limits[key]
        if (provider == null && asking.add(key)) scope.launch {
            val found = calls.ask("server.getProviderRuntimeModeLimits", buildJsonObject {
                put("instanceId", instanceId)
                put("cwd", folder)
            }).value.list("limits").mapNotNull { l ->
                val mode = Access.entries.firstOrNull { it.wire == l.text("mode") } ?: return@mapNotNull null
                // Without a reason it is denied all the same.
                providerWords(l.words("reason"))?.let { mode to it }
            }.toMap()
            limits[key] = found
            asking.remove(key)
            if (found.isNotEmpty()) changed()
        }
        return (provider.orEmpty() + managed)
    }

    /** After a pick: says so when the access cannot be had where the thread works, which the picker could not know yet. */
    fun look(backend: Backend, environmentId: String, run: RunSettings, folder: String) {
        denied(backend, environmentId, run.model.instanceId, folder) {}[run.access]?.let(backend::notice)
    }

    private val T3_LABELS = mapOf(Access.Ask to "Supervised", Access.Edits to "Auto-accept edits", Access.Auto to "Auto", Access.Full to "Full access")
}
