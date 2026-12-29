// Which models are offered and in which order is ported from T3 Code apps/mobile/src/lib/modelOptions.ts
// (buildModelOptions), how updates are applied from packages/contracts/src/server.ts (applyServerProviderDeltas), both at
// 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.composer.sync

import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.CatalogModel
import dev.terncode.feature.composer.model.ModelCatalog
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OptionChoice
import dev.terncode.feature.composer.model.OptionDescriptor
import dev.terncode.feature.composer.model.OptionRole
import dev.terncode.feature.composer.model.ProviderInstance
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.SelectOption
import dev.terncode.feature.composer.model.Skill
import dev.terncode.feature.composer.model.SlashCommand
import dev.terncode.feature.composer.model.ToggleOption
import dev.terncode.feature.composer.model.UnknownOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.ConcurrentHashMap

/** What a machine offers: its providers with their models, commands and skills, and the settings the composer reads. Immutable. */
class ServerCatalog internal constructor(private val providers: Map<String, JsonObject>, private val settings: JsonObject, private val rest: JsonObject = JsonObject(emptyMap())) {
    /** All of it, in the machine's own words: `providers`, `settings` and what else a configuration says. */
    val whole: JsonObject by lazy { JsonObject(rest + mapOf("providers" to JsonArray(providers.values.toList()), "settings" to settings)) }

    /** Where the machine says it can be reached in its own networks (T3 `directEndpoints`). */
    val directEndpoints: List<String> = rest.list("directEndpoints").mapNotNull { it.text("httpBaseUrl") }

    val catalog: ModelCatalog
    val favorites: List<ModelKey>
    val hidden: Set<ModelKey>
    val defaults: RunSettings

    init {
        val shown = providers.values.filter(::isShown)
        catalog = ModelCatalog(shown.map(::instance), shown.flatMap(::models))
        favorites = settings.list("favorites").mapNotNull { f -> ModelKey(f.text("provider") ?: return@mapNotNull null, f.text("model") ?: return@mapNotNull null) }
        hidden = shown.flatMapTo(LinkedHashSet()) { p ->
            val id = p.text("instanceId").orEmpty()
            // A model the user added by hand is never hidden (T3 modelOptions.ts).
            val custom = p.list("models").filter { it.flag("isCustom") == true }.mapNotNullTo(HashSet()) { it.text("slug") }
            preferences(id).list("hiddenModels").mapNotNull { (it as? JsonPrimitive)?.content }.filter { it !in custom }.map { ModelKey(id, it) }
        }
        defaults = defaults(hidden)
    }

    /** What a new thread starts with where [hidden] models are not offered. */
    fun defaults(hidden: Set<ModelKey>): RunSettings = RunSettings(defaultModel(hidden), Selections.access(settings.text("defaultRuntimeMode")) ?: Access.Full)

    /** T3 `resolveDefaultableModelSelection` (modelOptions.ts at bd8b92385): its provider can run, and it is neither hidden nor of old. */
    fun startsWith(key: ModelKey, hidden: Set<ModelKey> = this.hidden): Boolean {
        if (catalog[key] == null || key in hidden) return false
        val p = providers[key.instanceId]
        if (p.text("driver") == "antigravity") return true
        return p.flag("installed") == true && p?.get("auth").text("status") != "unauthenticated" && !isLegacy(key)
    }

    private fun isLegacy(key: ModelKey) = providers[key.instanceId].list("models").any { it.text("slug") == key.model && it.flag("isLegacy") == true }

    /** A setting of the machine, as it counts for a project: its own word, if it has one, else the machine's. */
    fun setting(name: String, projectId: String? = null): JsonElement? =
        projectId?.let { settings["projectSettingsOverrides"].member(it).member(name) } ?: settings[name]

    /** Whether new threads of the project get a worktree of their own. */
    fun startsInWorktree(projectId: String?): Boolean = (setting("defaultThreadEnvMode", projectId) as? JsonPrimitive)?.content == "worktree"

    fun driver(instanceId: String): String? = providers[instanceId].text("driver")

    // Asked for at every state of a composer, which a run makes 20 times a second.
    private val commands = ConcurrentHashMap<String, List<SlashCommand>>()
    private val skills = ConcurrentHashMap<String, List<Skill>>()

    fun commands(instanceId: String): List<SlashCommand> = commands.getOrPut(instanceId) { readCommands(instanceId) }

    fun skills(instanceId: String): List<Skill> = skills.getOrPut(instanceId) { readSkills(instanceId) }

    private fun readCommands(instanceId: String): List<SlashCommand> = commandsOf(providers[instanceId]?.get("slashCommands"))

    private fun readSkills(instanceId: String): List<Skill> = skillsOf(providers[instanceId]?.get("skills"))

    private fun isShown(p: JsonObject) = p.flag("enabled") == true && p.text("availability") != "unavailable"

    private fun instance(p: JsonObject): ProviderInstance {
        val id = p.text("instanceId").orEmpty()
        val driver = p.text("driver").orEmpty()
        val name = p.text("displayName") ?: KINDS[driver] ?: driver
        val isReady = p.flag("installed") == true && p.text("status") == "ready" && p["auth"].text("status") != "unauthenticated"
        return ProviderInstance(id, driver, KINDS[driver] ?: name, name, isReady, updateOf(driver, p))
    }

    private fun updateOf(driver: String, p: JsonObject): UpdateRequired? {
        val models = p.list("updateRequiredModels").mapNotNull { m ->
            NeedsUpdate(m.text("slug") ?: return@mapNotNull null, m.text("name") ?: return@mapNotNull null, m.text("minVersion") ?: return@mapNotNull null)
        }
        if (models.isEmpty()) return null
        return UpdateRequired(driver, models, p["versionAdvisory"].text("latestVersion"), p["versionAdvisory"].text("updateCommand"))
    }

    /**
     * [base] with the models a folder's own snapshot lists for [instanceId] in place of the machine's: a project's provider
     * configuration can add models only it has (T3 providerSkills.ts resolveProvidersForCwd). Null [models]: as it is.
     */
    fun withFolderModels(base: ModelCatalog, instanceId: String, models: JsonElement?): ModelCatalog {
        val p = providers[instanceId] ?: return base
        if (models !is JsonArray || base.instance(instanceId) == null) return base
        val own = models(JsonObject(p + ("models" to models)))
        val at = base.models.indexOfFirst { it.key.instanceId == instanceId }.let { if (it < 0) base.models.size else it }
        val rest = base.models.filter { it.key.instanceId != instanceId }
        val before = base.models.take(at).count { it.key.instanceId != instanceId }
        return ModelCatalog(base.instances, rest.take(before) + own + rest.drop(before))
    }

    private fun preferences(instanceId: String) = settings["providerModelPreferences"].member(instanceId)

    private fun models(p: JsonObject): List<CatalogModel> {
        val id = p.text("instanceId").orEmpty()
        val access = (p["supportedRuntimeModes"] as? JsonArray)?.mapNotNull { Selections.access((it as? JsonPrimitive)?.content) }?.toSet()?.ifEmpty { null }
        val order = preferences(id).list("modelOrder").mapNotNull { (it as? JsonPrimitive)?.content }.withIndex().associate { it.value to it.index }
        return p.list("models").mapNotNull { model(id, it, access) }.sortedBy { order[it.key.model] ?: Int.MAX_VALUE }
    }

    private fun model(instanceId: String, m: JsonElement, access: Set<Access>?): CatalogModel? {
        val slug = m.text("slug") ?: return null
        val options = m.member("capabilities").list("optionDescriptors").mapNotNull(::option)
        return CatalogModel(
            ModelKey(instanceId, slug), m.text("name") ?: slug, m.text("shortName"), m.text("subProvider"), m.flag("isDefault") == true, options, access, hears = m.flag("supportsAudioInput") == true,
        )
    }

    private fun option(o: JsonElement): OptionDescriptor? {
        val id = o.text("id") ?: return null
        val label = o.text("label") ?: id
        val role = when (o.text("role")) {
            "reasoning" -> OptionRole.Reasoning
            "mode" -> OptionRole.Mode
            else -> null
        }
        return when (o.text("type")) {
            "select" -> SelectOption(id, label, o.list("options").mapNotNull(::choice), o.text("currentValue"), o.list("promptInjectedValues").mapNotNull { (it as? JsonPrimitive)?.content }, role)
            "boolean" -> ToggleOption(id, label, o.flag("currentValue"), role)
            else -> UnknownOption(id, label, o.text("currentValue"))
        }
    }

    private fun choice(c: JsonElement): OptionChoice? = c.text("id")?.let { OptionChoice(it, short(c.text("label") ?: it), c.text("description"), c.flag("isDefault") == true) }

    /** The user's word: the long one takes half the row. */
    private fun short(label: String) = if (label.equals("Extra High", ignoreCase = true) || label == "xhigh") "xHigh" else label

    /** The setting, else the first model of the first provider that is ready, as T3 does. */
    private fun defaultModel(hidden: Set<ModelKey>): ModelSelection {
        Selections.of(settings["defaultModelSelection"])?.takeIf { startsWith(it.key, hidden) }?.let { return it }
        val ready = catalog.instances.filter { it.ready }.ifEmpty { catalog.instances }.map { it.id }
        val offered = catalog.models.filter { it.key !in hidden }
        val first = ready.firstNotNullOfOrNull { id -> offered.filter { it.key.instanceId == id }.let { own -> own.firstOrNull { it.isDefault } ?: own.firstOrNull { !isLegacy(it.key) } ?: own.firstOrNull() } }
        return first?.let { ModelSelection(it.key.instanceId, it.key.model) } ?: ModelSelection("", NO_MODEL)
    }

    /** For the next start, so that the models are there at once and offline: only what is read here, no other setting of the machine. */
    fun encode(): String = buildJsonObject {
        put("type", "snapshot")
        putJsonObject("config") {
            put("providers", JsonArray(providers.values.map { p -> JsonObject(p.filterKeys { it in PROVIDER }) }))
            put("settings", JsonObject(settings.filterKeys { it in SETTINGS }))
            // The way there is known before the machine has said a word.
            rest["directEndpoints"]?.let { put("directEndpoints", it) }
        }
    }.toString()

    /** What this catalog is after a value of the configuration stream. Throws for text that is no JSON object. */
    fun after(value: JsonObject): ServerCatalog = when (value.text("type")) {
        "snapshot" -> (value["config"] as? JsonObject)?.let { ServerCatalog(held(it.list("providers")), it["settings"] as? JsonObject ?: EMPTY_OBJECT, JsonObject(it - DROPPED)) } ?: this
        "providerStatuses" -> ServerCatalog(held(value["payload"].list("providers")), settings, rest)
        "providerStatusDeltas" -> ServerCatalog(rebuilt(value["payload"].list("providers")), settings, rest)
        "settingsUpdated" -> (value["payload"].member("settings") as? JsonObject)?.let { ServerCatalog(providers, it, rest) } ?: this
        "usageLimitSourcesUpdated" -> value["payload"].member("sources")?.let { ServerCatalog(providers, settings, JsonObject(rest + ("usageLimitSources" to it))) } ?: this
        // Only what was found out since: it came with the whole configuration, some hundred kilobytes, up to three times a connection.
        "discoveryUpdated" -> (value["payload"] as? JsonObject)?.let { ServerCatalog(providers, settings, JsonObject(rest + it)) } ?: this
        "hostPressureUpdated" -> value["payload"]?.let { ServerCatalog(providers, settings, JsonObject(rest + ("hostPressure" to it))) } ?: this
        else -> this
    }

    private fun held(list: List<JsonElement>): Map<String, JsonObject> = list.filterIsInstance<JsonObject>().mapNotNull { p -> p.text("instanceId")?.let { it to p } }.toMap(LinkedHashMap())

    /** A provider comes without the lists that did not change; one that was never held cannot be rebuilt and is left out. */
    private fun rebuilt(list: List<JsonElement>): Map<String, JsonObject> = held(list).mapNotNull { (id, delta) ->
        val base = providers[id]
        val lists = LISTS.associateWith { delta[it] ?: base?.get(it) }
        if (lists.values.any { it == null }) null else id to JsonObject(delta + lists.mapValues { checkNotNull(it.value) })
    }.toMap(LinkedHashMap())

    companion object {
        /** A provider's `slashCommands`, from the configuration or from a folder's snapshot. */
        fun commandsOf(list: JsonElement?): List<SlashCommand> = (list as? JsonArray).orEmpty().mapNotNull { c -> SlashCommand(c.text("name") ?: return@mapNotNull null, c.text("description").orEmpty()) }

        fun skillsOf(list: JsonElement?): List<Skill> = (list as? JsonArray).orEmpty().mapNotNull { s ->
            Skill(
                s.text("name") ?: return@mapNotNull null, s.text("displayName"), s.text("shortDescription"), s.text("description"),
                s.flag("enabled") != false, s.flag("userInvocable") != false, s.text("path"),
            )
        }

        private val LISTS = listOf("models", "slashCommands", "skills")
        private val PROVIDER = LISTS.toSet() + setOf(
            "instanceId", "driver", "displayName", "enabled", "installed", "status", "availability", "supportedRuntimeModes", "updateRequiredModels", "versionAdvisory", "accentColor",
        )
        private val SETTINGS = setOf(
            "favorites", "providerModelPreferences", "defaultModelSelection", "defaultRuntimeMode", "defaultThreadEnvMode", "newWorktreesStartFromOrigin", "projectSettingsOverrides", "projectSettingsFolded",
            // The inbox hides tagged threads from the first frame on.
            "hideTaggedThreads", "hiddenThreadTags",
        )
        /** Kept elsewhere, or of no use here and large. */
        private val DROPPED = setOf("providers", "settings", "keybindings")
        private val EMPTY_OBJECT = JsonObject(emptyMap())
        private const val NO_MODEL = "No model"

        /** Nothing is known. */
        val EMPTY = ServerCatalog(emptyMap(), EMPTY_OBJECT)

        /** The kinds of agent T3 knows; another goes by the instance's own name. */
        internal val KINDS = mapOf(
            "claudeAgent" to "Claude", "codex" to "Codex", "cursor" to "Cursor", "opencode" to "OpenCode", "grok" to "Grok",
            "antigravity" to "Antigravity", "fx" to "fx", "kiro" to "Kiro", "muse" to "Muse", "pi" to "Pi",
        )

        /** What a kind of agent is called; null for one T3 does not know. */
        fun nameOfKind(driver: String): String? = KINDS[driver]

        fun parse(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject
    }
}

internal fun JsonElement?.member(key: String): JsonElement? = (this as? JsonObject)?.get(key)

internal fun JsonElement?.text(key: String): String? = (member(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonElement?.flag(key: String): Boolean? = (member(key) as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

internal fun JsonElement?.list(key: String): List<JsonElement> = (member(key) as? JsonArray).orEmpty()
