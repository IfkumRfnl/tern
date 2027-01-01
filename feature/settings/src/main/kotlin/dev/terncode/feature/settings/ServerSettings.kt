package dev.terncode.feature.settings

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.fields
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.maybe
import dev.terncode.calls.texts
import dev.terncode.calls.trouble
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A project that can have settings of its own. */
data class ScopeProject(val environmentId: String, val id: String, val name: String)

/** Of one machine, as it says it. [scope] is the machine's object, or a project's own words about it. */
internal fun settingOf(config: JsonElement?, key: String, projectId: String?): JsonElement? {
    val settings = config["settings"]
    val path = key.split('.').toTypedArray()
    if (projectId != null) settings.at("projectSettingsOverrides", projectId).fields[key]?.let { return it }
    return path.fold(settings) { at, name -> at[name] }
}

/** The patch that sets [key]. A project's words are sent whole: that is how a machine takes them. */
internal fun patchOf(config: JsonElement?, key: String, value: JsonElement, projectId: String?): JsonObject = buildJsonObject {
    if (projectId == null) {
        val path = key.split('.')
        if (path.size == 1) put(key, value) else putJsonObject(path[0]) { put(path[1], value) }
        return@buildJsonObject
    }
    val own = config["settings"].at("projectSettingsOverrides", projectId).fields
    put("projectSettingsOverrides", JsonObject(mapOf(projectId to JsonObject(own + (key to value)))))
}

/** Takes back what a project says of [keys]. */
internal fun clearOf(config: JsonElement?, keys: Set<String>, projectId: String): JsonObject {
    val own = config["settings"].at("projectSettingsOverrides", projectId).fields
    return buildJsonObject { put("projectSettingsOverrides", JsonObject(mapOf(projectId to JsonObject(own - keys)))) }
}

/** Whether a policy locks [path], what it is in, or something in it (T3 `isManagedSettingPath`). */
internal fun isManaged(config: JsonElement?, path: String): Boolean = config["managedPolicy"].texts("lockedSettings").any { it == path || it.startsWith("$path.") || path.startsWith("$it.") }

/** Whether an organization's policy switches [capability] off. Only a plain no counts (T3's `managedCapabilityDenial`). */
internal fun isDenied(config: JsonElement?, capability: String): Boolean = config.at("managedPolicy", "limits").maybe(capability) == false

/** Whether a machine has [spec]: by its capability, or because its settings name it. */
internal fun has(config: JsonElement?, spec: Spec): Boolean {
    val c = spec.capability ?: return true
    return config.at("environment", "capabilities").flag(c) || spec.key in config["settings"].fields
}

/** The settings of the machines: of all that are there, of one, or of one project. Main thread. */
@Stable
class ServerSettings(private val scope: CoroutineScope, private val machines: () -> List<MachineCalls>, val projects: () -> List<ScopeProject>, private val tell: (String) -> Unit, private val connecting: Flow<Set<String>> = flowOf(emptySet())) {
    /** Null: all of them. */
    var environmentId by mutableStateOf<String?>(null)
        private set
    var project by mutableStateOf<ScopeProject?>(null)
        private set
    var all by mutableStateOf<List<MachineCalls>>(emptyList())
        private set
    private var configs by mutableStateOf<Map<String, JsonObject>>(emptyMap())
    private var pending by mutableStateOf<Set<String>>(emptySet())
    private var work by mutableIntStateOf(0)
    val busy: Boolean get() = work > 0
    private var watching: Job? = null

    fun shown() {
        watching?.cancel()
        all = machines()
        if (all.isEmpty()) return
        watching = scope.launch {
            combine(combine(all.map { m -> combine(m.config, m.online) { c, on -> if (on) c else null } }) { it.toList() }, connecting) { now, those -> now to those }.collect { (now, those) ->
                configs = all.zip(now).mapNotNull { (m, c) -> c?.takeIf { it.isNotEmpty() }?.let { m.environmentId to it } }.toMap()
                // Connected without its settings yet, or on the way there: neither is a machine that is not there.
                pending = those + all.zip(now).filter { (_, c) -> c != null && c.isEmpty() }.map { it.first.environmentId }
            }
        }
    }

    fun rest() {
        watching?.cancel()
        watching = null
    }

    fun choose(id: String?, of: ScopeProject?) {
        environmentId = of?.environmentId ?: id
        project = of
    }

    /** Those that are there and are meant. */
    internal val targets: List<Pair<MachineCalls, JsonObject>> get() = all.mapNotNull { m -> configs[m.environmentId]?.let { m to it } }.filter { environmentId == null || it.first.environmentId == environmentId }
    val isThere: Boolean get() = targets.isNotEmpty()

    /** Its settings are still to come (T3 `scopeConfigPending`). */
    val isPending: Boolean get() = !isThere && pending.any { environmentId == null || it == environmentId }
    val title: String get() = project?.name ?: all.firstOrNull { it.environmentId == environmentId }?.name ?: if (all.size == 1) all[0].name else "All machines"

    fun config(id: String): JsonObject? = configs[id]

    internal class Value(val json: JsonElement?, val isMixed: Boolean, val isOwn: Boolean)

    internal fun value(spec: Spec): Value = value(spec.key, targets.filter { has(it.second, spec) })

    internal fun value(key: String, targets: List<Pair<MachineCalls, JsonObject>> = this.targets): Value {
        val values = targets.map { (_, c) -> settingOf(c, key, project?.id) ?: JsonNull }
        val own = project?.let { p -> targets.any { (_, c) -> key in c["settings"].at("projectSettingsOverrides", p.id).fields } } == true
        return Value(values.firstOrNull(), values.distinct().size > 1, own)
    }

    /** Null when it may be set; else who decides. */
    internal fun lock(spec: Spec): String? {
        if (project != null && !spec.scoped) return "For the whole machine"
        val by = targets.firstOrNull { (_, c) -> isManaged(c, spec.key) } ?: return null
        return "Managed by ${(by.second["managedPolicy"]["organization"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "your organization"}"
    }

    internal fun offers(spec: Spec): Boolean = spec.capability == null || targets.any { (_, config) -> has(config, spec) }

    /** Goes only to the machines that have it: another one would refuse the word. */
    internal fun set(spec: Spec, value: JsonElement) = send(targets.filter { has(it.second, spec) }.map { (m, c) -> m to patchOf(c, spec.key, value, project?.id) })

    internal fun clear(specs: List<Spec>) {
        val p = project ?: return
        send(targets.map { (m, c) -> m to clearOf(c, specs.mapTo(HashSet()) { it.key }, p.id) })
    }

    internal fun send(patches: List<Pair<MachineCalls, JsonObject>>) {
        scope.launch {
            work++
            try {
                patches.map { (m, patch) -> launch { m.ask("server.updateSettings", buildJsonObject { put("patch", patch) }).trouble(m.name)?.let { tell(if (patches.size > 1) "${m.name}: $it" else it) } } }.joinAll()
            } finally {
                work--
            }
        }
    }
}
