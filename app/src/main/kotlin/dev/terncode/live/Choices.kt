package dev.terncode.live

import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.Models
import dev.terncode.feature.composer.model.ProviderSwitch
import dev.terncode.feature.composer.model.RECENTS
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.sync.Selections
import dev.terncode.feature.composer.sync.ServerCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the user chose on this phone. Per machine: recent models, the default for new threads, and hidden models that differ
 * from the machine's own. For all machines and projects: the stars, the last one first. T3 keeps stars in each machine's
 * settings: a change is laid over what the machines say until each of them was told ([untold], [told]). From then on they
 * decide, so a star that is taken away elsewhere is gone here too. [machines]: those of the phone.
 */
class Choices(private val folder: File, private val writer: Executor, private val machines: () -> Map<String, ServerCatalog> = { emptyMap() }) {
    /** [told]: the machines that know it. */
    private data class Star(val on: Boolean, val told: Set<String> = emptySet())

    /** [stars] and [hidden]: what the user turned on or off here, in that order. Stars are under [ALL] only. */
    private data class Own(
        val recents: List<ModelSelection> = emptyList(),
        val default: RunSettings? = null,
        val stars: Map<ModelKey, Star> = emptyMap(),
        val hidden: Map<ModelKey, Boolean> = emptyMap(),
    )

    private val own = HashMap<String, Own>()
    private val file = WholeFile(File(folder, "choices"))
    private val watchers = CopyOnWriteArrayList<() -> Unit>()
    private val isWriting = AtomicBoolean()

    /** Off the main thread. */
    fun load() {
        val text = file.read { it.text() } ?: return
        val json = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return
        synchronized(own) {
            for ((id, o) in json) if (id !in own && o is JsonObject) own[id] = decode(o)
            // Before they were one list for all.
            val old = own.filter { it.key != ALL && it.value.stars.isNotEmpty() }
            for ((id, o) in old) {
                own[ALL] = (own[ALL] ?: Own()).let { all -> all.copy(stars = o.stars + all.stars) }
                own[id] = o.copy(stars = emptyMap())
            }
        }
        watchers.forEach { it() }
    }

    fun observe(changed: () -> Unit): AutoCloseable {
        watchers += changed
        return AutoCloseable { watchers -= changed }
    }

    private fun get(id: String) = synchronized(own) { own[id] ?: Own() }

    private fun change(id: String, f: (Own) -> Own) {
        synchronized(own) { own[id] = f(own[id] ?: Own()) }
        // The text is made by the writer: a tap makes one object.
        if (!isWriting.getAndSet(true)) writer.execute {
            isWriting.set(false)
            write()
        }
        watchers.forEach { it() }
    }

    private fun write() {
        val all = synchronized(own) { HashMap(own) }
        encoding()
        val text = buildJsonObject { for ((key, value) in all) put(key, encode(value)) }.toString()
        file.write { it.text(text) }
    }

    /** For the tests: told on the thread that makes the text. */
    internal var encoding: () -> Unit = {}

    /** Never a model that is hidden, nor one whose provider cannot run: the machine's own choice comes then, or its first that can. */
    fun defaults(id: String, server: ServerCatalog): RunSettings {
        val mine = get(id)
        val hidden = hidden(mine, server)
        return mine.default?.takeIf { server.catalog.models.isEmpty() || server.startsWith(it.model.key, hidden) }
            ?: server.defaults.takeIf { it.model.key !in hidden } ?: server.defaults(hidden)
    }

    private fun hidden(mine: Own, server: ServerCatalog): Set<ModelKey> =
        if (mine.hidden.isEmpty()) server.hidden else server.hidden.filterTo(LinkedHashSet()) { mine.hidden[it] != false }.apply { addAll(mine.hidden.filter { it.value }.keys) }

    fun models(id: String, server: ServerCatalog, switching: ProviderSwitch, reported: ModelSelection? = null): Models {
        val mine = get(id)
        val all = machines()
        val set = get(ALL).stars
        val theirs = (server.favorites + all.values.flatMap { it.favorites }).distinct()
        val open = set.filter { (_, star) -> all.isEmpty() || all.keys.any { it !in star.told } }
        val stars = set.filter { (key, star) -> if (key in open) star.on else key in theirs }.keys.reversed() + theirs.filter { it !in set }
        return Models(server.catalog, stars, hidden(mine, server), mine.recents, switching, reported, badges = accounts(id, server))
    }

    private val accounts = java.util.concurrent.ConcurrentHashMap<String, Pair<ServerCatalog, Map<String, dev.terncode.design.icons.AccountBadge>>>()

    /** Which account an instance of machine [id] is, by the instance's id. Any thread; made once per catalog. */
    fun accounts(id: String, server: ServerCatalog): Map<String, dev.terncode.design.icons.AccountBadge> {
        accounts[id]?.let { (of, all) -> if (of === server) return all }
        val all = ProviderBadges.all(server.whole).mapValues { (_, b) -> dev.terncode.design.icons.AccountBadge(b.initials, b.accent) }
        accounts[id] = server to all
        return all
    }

    fun recents(id: String, all: List<ModelSelection>) {
        if (all != get(id).recents) change(id) { it.copy(recents = all.take(RECENTS)) }
    }

    fun default(id: String, run: RunSettings) = change(id) { it.copy(default = run) }

    /** Everywhere. The last one that was starred is the first. */
    fun star(key: ModelKey, on: Boolean) = change(ALL) { it.copy(stars = it.stars - key + (key to Star(on))) }

    /** What a machine does not know yet. */
    fun untold(id: String): Map<ModelKey, Boolean> = get(ALL).stars.filter { id !in it.value.told }.mapValues { it.value.on }

    /** [id] knows [what] now, or has no such model. A star that was changed meanwhile is not told. */
    fun told(id: String, what: Map<ModelKey, Boolean>) {
        if (what.isNotEmpty()) change(ALL) { o -> o.copy(stars = o.stars.mapValues { (key, star) -> if (what[key] == star.on) star.copy(told = star.told + id) else star }) }
    }

    fun hide(id: String, key: ModelKey, on: Boolean) = change(id) { it.copy(hidden = it.hidden + (key to on)) }

    private companion object {
        /** No machine is called that. */
        const val ALL = "*"
    }

    private fun encode(o: Own) = buildJsonObject {
        put("recents", buildJsonArray { o.recents.forEach { add(Selections.json(it)) } })
        o.default?.let {
            put("model", Selections.json(it.model))
            put("access", it.access.wire)
        }
        put("stars", buildJsonArray {
            for ((key, star) in o.stars) add(buildJsonObject {
                flag(key, star.on)
                if (star.told.isNotEmpty()) put("told", buildJsonArray { star.told.forEach { add(JsonPrimitive(it)) } })
            })
        })
        put("hidden", flags(o.hidden))
    }

    private fun flags(all: Map<ModelKey, Boolean>) = buildJsonArray {
        for ((key, on) in all) add(buildJsonObject { flag(key, on) })
    }

    private fun JsonObjectBuilder.flag(key: ModelKey, on: Boolean) {
        put("provider", key.instanceId)
        put("model", key.model)
        put("on", on)
    }

    private fun decode(o: JsonObject): Own {
        val model = Selections.of(o["model"])
        val access = Selections.access((o["access"] as? JsonPrimitive)?.content)
        return Own(
            (o["recents"] as? JsonArray).orEmpty().mapNotNull { Selections.of(it) }.take(RECENTS),
            if (model != null && access != null) RunSettings(model, access) else null, stars(o["stars"]), flags(o["hidden"]),
        )
    }

    private fun flags(json: JsonElement?): Map<ModelKey, Boolean> = stars(json).mapValues { it.value.on }

    private fun stars(json: JsonElement?): Map<ModelKey, Star> = (json as? JsonArray).orEmpty().mapNotNull { f ->
        val o = f as? JsonObject ?: return@mapNotNull null
        fun s(key: String) = (o[key] as? JsonPrimitive)?.content
        val key = ModelKey(s("provider") ?: return@mapNotNull null, s("model") ?: return@mapNotNull null)
        key to Star(s("on") == "true", (o["told"] as? JsonArray).orEmpty().mapNotNullTo(HashSet()) { (it as? JsonPrimitive)?.content })
    }.toMap()
}
