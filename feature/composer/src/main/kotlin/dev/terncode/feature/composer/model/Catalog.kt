package dev.terncode.feature.composer.model

import androidx.compose.runtime.Immutable
import dev.terncode.design.icons.AccountBadge

/** A model under one provider instance. The same model under two instances is two. */
@Immutable
data class ModelKey(val instanceId: String, val model: String)

/** [driver] is the server's word for the kind of agent; [provider] is that kind's name, [name] the instance's own. */
@Immutable
data class ProviderInstance(
    val id: String,
    val driver: String,
    val provider: String,
    val name: String = provider,
    /** Installed, signed in and available: its models can be mentioned. */
    val ready: Boolean = true,
    /** Models it has that need a newer version of it (T3 `updateRequiredModels`). */
    val update: dev.terncode.feature.composer.sync.UpdateRequired? = null,
)

@Immutable
data class CatalogModel(
    val key: ModelKey,
    val name: String,
    val shortName: String? = null,
    val subProvider: String? = null,
    val isDefault: Boolean = false,
    val options: List<OptionDescriptor> = emptyList(),
    /** Null means all. */
    val access: Set<Access>? = null,
    /** Kept because it is chosen somewhere; the machine does not offer it any more. */
    val unavailable: Boolean = false,
    /** It takes recordings (T3 `supportsAudioInput`). */
    val hears: Boolean = false,
) {
    val shown: String get() = shortName ?: name
}

/** What one machine offers, in its own order. */
@Immutable
class ModelCatalog(val instances: List<ProviderInstance> = emptyList(), val models: List<CatalogModel> = emptyList()) {
    private val byKey = models.associateBy { it.key }
    private val byInstance = instances.associateBy { it.id }

    /** The kinds of agent that have models, in order. */
    val drivers: List<ProviderInstance> =
        models.mapNotNull { byInstance[it.key.instanceId] }.distinctBy { it.driver }

    operator fun get(key: ModelKey): CatalogModel? = byKey[key]

    fun instance(id: String): ProviderInstance? = byInstance[id]

    fun driver(key: ModelKey): String = byInstance[key.instanceId]?.driver.orEmpty()

    /** A model that is selected but not offered still has a name. */
    fun orUnknown(key: ModelKey): CatalogModel = byKey[key] ?: CatalogModel(key, key.model, unavailable = true)

    /** Says which instance a row is about, where its kind has more than one: all but the first. */
    fun note(key: ModelKey): String {
        val instance = byInstance[key.instanceId] ?: return ""
        val first = instances.first { it.driver == instance.driver }
        return if (instance.id == first.id) "" else instance.name
    }
}

/** T3's four runtime modes. The order is from least to most. */
enum class Access(val wire: String, val label: String, val says: String) {
    Ask("approval-required", "Ask", "Asks before every command and edit"),
    Edits("auto-accept-edits", "Edits", "Edits files freely, asks before commands"),
    Auto("auto", "Auto", "Asks only when something looks risky"),
    Full("full-access", "Full", "Runs everything without asking"),
}

/** Everything the sheet changes. */
@Immutable
data class RunSettings(
    val model: ModelSelection,
    val access: Access = Access.Full,
)

/** Whether the thread may go to another provider instance. */
enum class ProviderSwitch {
    /** Nothing has run yet. */
    Free,

    /** The new provider starts a session of its own and reads the thread first. */
    Handoff,

    /** The running agent cannot hand over. */
    Blocked,
}

/** [favorites] and [hidden] belong to the machine and are shared with other clients, [recents] to this phone. */
@Immutable
data class Models(
    val catalog: ModelCatalog = ModelCatalog(),
    val favorites: List<ModelKey> = emptyList(),
    val hidden: Set<ModelKey> = emptySet(),
    val recents: List<ModelSelection> = emptyList(),
    val switching: ProviderSwitch = ProviderSwitch.Free,
    /** What the running agent reported about options nobody chose. Display only. */
    val reported: ModelSelection? = null,
    /** Accesses the thread cannot have here, with the reason: shown greyed, and not taken (T3 thread-settings-options.ts). */
    val accessDenied: Map<Access, String> = emptyMap(),
    /** Why the machine would refuse the chosen model here (ModelRules.refusal): nothing is sent with it. */
    val refused: String? = null,
    /** That is because of the model itself: the composer says so and leads to the picker. */
    val modelRefused: Boolean = false,
    /** Which account an instance is, by its id, where its kind alone does not say. */
    val badges: Map<String, AccountBadge> = emptyMap(),
)
