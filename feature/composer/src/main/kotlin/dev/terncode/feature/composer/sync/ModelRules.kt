// Ported from T3 Code apps/mobile/src/lib/modelOptions.ts (isProjectDisabledOverride, isDriverDisallowed, buildModelOptions,
// isModelSelectionUnavailable, describeUnavailableModelSelection, disallowedProviderText) and packages/contracts/src/managedPolicy.ts (isManagedDriverAllowed)
// at 2fe9f932, and settings.ts (resolveReportedProviderEnabled) at cc4b68b9 (MIT, see NOTICE).
package dev.terncode.feature.composer.sync

import dev.terncode.feature.composer.model.ModelCatalog
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Which providers a project may use: the organisation's allowed drivers, and the project's own switch per provider. */
object ModelRules {
    /** The configuration's words for why [model] of [instanceId] cannot run in [projectId], or null when it can. */
    fun refusal(whole: JsonObject, instanceId: String, projectId: String?, model: String? = null): String? {
        barred(whole, instanceId, projectId)?.let { return it }
        val provider = providerOf(whole, instanceId)
        // T3 lets the machine answer for every other driver.
        if (driverOf(whole, provider, instanceId) != "antigravity" || isReady(provider, model)) return null
        return "Antigravity model unavailable. Set up Antigravity on web or desktop, or choose another model."
    }

    private fun isReady(provider: JsonObject?, model: String?): Boolean {
        if (provider == null || (provider["installed"] as? JsonPrimitive)?.booleanOrNull != true) return false
        if (provider["auth"].str("status") == "unauthenticated" || provider.str("availability") == "unavailable") return false
        return model == null || (provider["models"] as? JsonArray).orEmpty().any { m ->
            m.str("slug") == model || ((m as? JsonObject)?.get("aliases") as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.content == model }
        }
    }

    private fun providerOf(whole: JsonObject, instanceId: String) = (whole["providers"] as? JsonArray)?.firstOrNull { it.str("instanceId") == instanceId } as? JsonObject

    private fun driverOf(whole: JsonObject, provider: JsonObject?, instanceId: String): String? =
        provider.str("driver") ?: whole["settings"].obj("providerInstances").obj(instanceId).str("driver")

    /** Not for this project, or for nobody of the organisation. */
    private fun barred(whole: JsonObject, instanceId: String, projectId: String?): String? {
        val provider = providerOf(whole, instanceId)
        val configured = whole["settings"].obj("providerInstances").obj(instanceId)
        val driver = driverOf(whole, provider, instanceId)
        if (!driverAllowed(whole["managedPolicy"], driver)) {
            val label = provider.str("displayName") ?: configured.str("displayName") ?: driver?.let { ServerCatalog.KINDS[it] ?: it } ?: instanceId
            val organization = whole["managedPolicy"].str("organization")
            val why = if (organization == null) "Your organization policy does not allow the $label provider." else "$organization's policy does not allow the $label provider."
            return "$why Choose another model."
        }
        if (turnedOff(whole, provider, instanceId, projectId)) return "Model turned off for this project. Turn it back on from web or desktop, or choose another model."
        return null
    }

    /** The catalog a project's picker offers: providers it may not use are left out, as T3's buildModelOptions does. */
    fun forProject(catalog: ModelCatalog, whole: JsonObject, projectId: String?): ModelCatalog {
        val out = catalog.instances.filter { barred(whole, it.id, projectId) != null }.mapTo(HashSet()) { it.id }
        if (out.isEmpty()) return catalog
        return ModelCatalog(catalog.instances.filter { it.id !in out }, catalog.models.filter { it.key.instanceId !in out })
    }

    /** As isManagedDriverAllowed: without a list every driver is allowed. */
    fun driverAllowed(policy: JsonElement?, driver: String?): Boolean {
        val allowed = policy.obj("limits").obj("providers")?.get("allowedDrivers") as? JsonArray ?: return true
        return driver == null || allowed.any { (it as? JsonPrimitive)?.content == driver }
    }

    /** By the project's own word, or for the whole machine; a provider the machine does not name at all is its own to refuse. */
    private fun turnedOff(whole: JsonObject, provider: JsonObject?, instanceId: String, projectId: String?): Boolean {
        val settings = whole["settings"] as? JsonObject
        if (!projectId.isNullOrEmpty()) settings.obj("projectSettingsOverrides").obj(projectId).obj("providerInstances").obj(instanceId).flag("enabled")?.let { own ->
            if (!own || provider != null) return !own
        }
        if (provider == null) return false
        if (settings == null) return provider.flag("enabled") == false
        val instance = settings.obj("providerInstances").obj(instanceId)
        val inConfig = instance.obj("config").flag("enabled")
        if (provider.str("driver") == "grok" && oldGrokRuns(provider)) return instance.flag("enabled") == false || inConfig == false
        if (instance == null) return instanceId !in ON_BY_THEMSELVES
        if (instance.str("driver") == "grok" || instance.flag("enabled") == false || inConfig == false) return true
        return !(instance.flag("enabled") ?: inConfig ?: (instance.str("driver") !in OFF_UNTIL_ASKED))
    }

    /** A machine of before Grok's retirement can still run it. */
    private fun oldGrokRuns(p: JsonObject) =
        p.flag("enabled") == true && p.flag("installed") == true && p.str("availability") != "unavailable" && p["auth"].str("status") != "unauthenticated"

    private val ON_BY_THEMSELVES = setOf("codex", "claudeAgent")
    private val OFF_UNTIL_ASKED = setOf("cursor", "githubCopilot", "fx", "kiro", "muse", "pi", "opencode", "antigravity")

    private fun JsonElement?.flag(name: String): Boolean? = ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.booleanOrNull

    private fun JsonElement?.obj(name: String): JsonObject? = (this as? JsonObject)?.get(name) as? JsonObject
    private fun JsonElement?.str(name: String): String? = ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
