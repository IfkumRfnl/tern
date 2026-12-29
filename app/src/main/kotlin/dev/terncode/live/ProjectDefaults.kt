// Follows T3 Code packages/shared/src/projectSettings.ts (resolveProjectOverrides, for defaultModelSelection and
// defaultRuntimeMode) and apps/mobile/src/features/threads/new-task-flow-provider.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.sync.ModelRules
import dev.terncode.feature.composer.sync.Selections
import dev.terncode.feature.composer.sync.ServerCatalog
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What a project says of its new threads, over what its machine and this phone say. */
internal object ProjectDefaults {
    /**
     * The project's own model; null when it has none, or one that cannot start here: turned off, signed out, hidden or of old.
     * [kept]: the one older machines keep with the project. It counts until they have moved it into their settings.
     */
    fun model(catalog: ServerCatalog, projectId: String, kept: JsonElement?, hidden: Set<ModelKey> = catalog.hidden): ModelSelection? {
        val settings = catalog.whole.at("settings")
        val own = settings.at("projectSettingsOverrides", projectId) as? JsonObject
        // A `null` there is the project's word too: none of its own.
        val said = if (own != null && "defaultModelSelection" in own) own["defaultModelSelection"] else kept.takeIf { !settings.flag("projectSettingsFolded") }
        return Selections.of(said)?.takeIf { catalog.startsWith(it.key, hidden) && ModelRules.refusal(catalog.whole, it.instanceId, projectId) == null }
    }

    fun model(backend: Backend, environmentId: String, projectId: String, hidden: Set<ModelKey>? = null): ModelSelection? {
        if (projectId.isEmpty()) return null
        val catalog = backend.catalog(environmentId)
        val kept = backend.projectList.value.firstOrNull { it.environmentId == environmentId && it.id == projectId }?.defaultModel
        return model(catalog, projectId, kept, hidden ?: catalog.hidden)
    }

    /** [usual] with the project's own model and access, where it has them. */
    fun run(backend: Backend, environmentId: String, projectId: String, usual: RunSettings, hidden: Set<ModelKey>): RunSettings {
        val own = backend.catalog(environmentId).whole.at("settings", "projectSettingsOverrides", projectId, "defaultRuntimeMode")
        return RunSettings(model(backend, environmentId, projectId, hidden) ?: usual.model, Selections.access((own as? JsonPrimitive)?.content) ?: usual.access)
    }
}
