package dev.terncode.live

import dev.terncode.calls.double
import dev.terncode.calls.list
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.design.tokens.AccentChoice
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.inbox.model.ListFilter
import dev.terncode.feature.inbox.search.SearchHistory
import dev.terncode.feature.settings.DisplaySize
import dev.terncode.feature.settings.Prefs
import dev.terncode.feature.settings.PrefsSource
import dev.terncode.feature.settings.TextScale
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What the user set on this phone. Read before the first frame. */
internal class PhonePrefs(folder: File, private val writer: Executor) : PrefsSource {
    private val file = WholeFile(File(folder, "prefs"))
    private val flow = MutableStateFlow(Prefs())
    override val prefs: StateFlow<Prefs> get() = flow

    /** Where the last new thread began. */
    @Volatile
    var lastProject: ProjectRef? = null
        private set

    /** The last searches of the inbox, the newest first. */
    @Volatile
    var searches: List<String> = emptyList()
        private set

    /** What the home list is narrowed to (T3 `threadListFilters`). */
    @Volatile
    var listFilter: ListFilter = ListFilter()
        private set

    /** The threads behind the app's icon, the latest first: machine, thread, title (T3 recent-thread shortcuts). */
    @Volatile
    var shortcuts: List<Triple<String, String, String>> = emptyList()
        private set

    /** Snoozed and Settled are open on the home screen (T3 `threadListSnoozedShelfExpanded`, `…SettledShelfExpanded`). */
    @Volatile
    var openFolds: Pair<Boolean, Boolean> = false to false
        private set

    fun folded(snoozed: Boolean, settled: Boolean) {
        if (openFolds == snoozed to settled) return
        openFolds = snoozed to settled
        write()
    }

    /** Thread groups that were folded or opened (T3 `toggledThreadGroups`). */
    @Volatile
    var toggledGroups: Set<String> = emptySet()
        private set

    /** Machines whose old permissions the user was told of (T3 `t3code.permission-update.v1`). */
    @Volatile
    var permissionsTold: Set<String> = emptySet()
        private set

    fun permissionsTold(environmentId: String) {
        if (environmentId in permissionsTold) return
        permissionsTold = permissionsTold + environmentId
        write()
    }

    fun groupsToggled(keys: Set<String>) {
        if (toggledGroups == keys) return
        toggledGroups = keys
        write()
    }

    /** Off the main thread. */
    fun load() {
        val json = file.read { it.text() }?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } ?: return
        flow.value = decode(json)
        searches = SearchHistory.read(json.list("searches").map { (it as? JsonPrimitive)?.content })
        val env = json.text("lastMachine")
        val project = json.text("lastProject")
        if (env != null && project != null) lastProject = ProjectRef(env, project)
        listFilter = ListFilter(json.text("filterMachine"), json.text("filterProject"))
        openFolds = (json.maybe("snoozedOpen") ?: false) to (json.maybe("settledOpen") ?: false)
        toggledGroups = json.list("toggledGroups").mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.content }
        permissionsTold = json.list("permissionsTold").mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.content }
        shortcuts = json.list("shortcuts").mapNotNull { o -> Triple(o.text("machine") ?: return@mapNotNull null, o.text("thread") ?: return@mapNotNull null, o.words("title")) }
    }

    fun filtered(filter: ListFilter) {
        if (listFilter == filter) return
        listFilter = filter
        write()
    }

    fun shortcuts(last: List<Triple<String, String, String>>) {
        if (shortcuts == last) return
        shortcuts = last
        write()
    }

    override fun change(f: (Prefs) -> Prefs) {
        flow.value = f(flow.value)
        write()
    }

    fun began(project: ProjectRef) {
        if (lastProject == project) return
        lastProject = project
        write()
    }

    fun searched(history: List<String>) {
        searches = history
        write()
    }

    private fun write() = writer.execute {
        val p = flow.value
        val last = lastProject
        file.write { out ->
            out.text(buildJsonObject {
                put("theme", p.theme.name)
                put("display", p.display.name)
                put("text", p.text.name)
                put("steers", p.steers)
                put("resizesImages", p.resizesImages)
                put("useLast", p.lastProject)
                put("enterSends", p.enterSends)
                put("voice", p.voice)
                put("terminalText", p.terminalText)
                put("voiceLanguage", p.voiceLanguage)
                put("accent", p.accent.name)
                put("codeText", p.codeText)
                put("wraps", p.wraps)
                put("draws", p.draws)
                put("tools", p.tools)
                put("compactRows", p.compactRows)
                put("workingSection", p.workingSection)
                put("dictates", p.dictates)
                put("limitsUsed", p.limitsUsed)
                put("labsSeen", p.labsSeen)
                put("opensAtLast", p.opensAtLast)
                put("streamTicks", p.streamTicks)
                put("microphones", p.microphones)
                put("readAloud", p.readAloud)
                put("rawAudio", p.rawAudio)
                put("notifies", p.notifies)
                put("notifiesNeedsOnly", p.notifiesNeedsOnly)
                put("updates", p.updates)
                put("hiddenUpdate", p.hiddenUpdate)
                put("rowLayout", p.rowLayout)
                put("rowLayoutSetAt", p.rowLayoutSetAt)
                put("swipes", p.swipes)
                put("groupTint", p.groupTint)
                putJsonArray("hiddenScopes") { p.hiddenScopes.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("hiddenStrains") { p.hiddenStrains.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("views") {
                    for ((kind, name, filter) in p.views) add(buildJsonObject {
                        put("kind", kind)
                        put("name", name)
                        put("filter", filter)
                    })
                }
                putJsonArray("searches") { searches.forEach { add(JsonPrimitive(it)) } }
                put("snoozedOpen", openFolds.first)
                put("settledOpen", openFolds.second)
                putJsonArray("toggledGroups") { toggledGroups.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("permissionsTold") { permissionsTold.forEach { add(JsonPrimitive(it)) } }
                listFilter.environmentId?.let { put("filterMachine", it) }
                listFilter.projectKey?.let { put("filterProject", it) }
                putJsonArray("shortcuts") {
                    for ((machine, thread, title) in shortcuts) add(buildJsonObject {
                        put("machine", machine)
                        put("thread", thread)
                        put("title", title)
                    })
                }
                last?.let {
                    put("lastMachine", it.environmentId)
                    put("lastProject", it.projectId)
                }
            }.toString())
        }
    }

    companion object {
        fun decode(json: JsonElement): Prefs = Prefs(
            ThemeMode.entries.firstOrNull { it.name == json.text("theme") } ?: ThemeMode.System,
            DisplaySize.entries.firstOrNull { it.name == json.text("display") } ?: DisplaySize.Default,
            TextScale.entries.firstOrNull { it.name == json.text("text") } ?: TextScale.Default,
            json.maybe("steers") ?: true, json.maybe("useLast") ?: true, json.maybe("enterSends") ?: true, resizesImages = json.maybe("resizesImages") ?: true, voice = json.text("voice").orEmpty(),
            terminalText = json.double("terminalText")?.toFloat()?.coerceIn(6f, 28f) ?: 12f, voiceLanguage = json.text("voiceLanguage") ?: "auto",
            accent = AccentChoice.entries.firstOrNull { it.name == json.text("accent") } ?: AccentChoice.Blue, codeText = json.double("codeText")?.toFloat()?.coerceIn(0.7f, 1.6f) ?: 1f,
            wraps = json.maybe("wraps") ?: false, draws = json.maybe("draws") ?: true, tools = json.text("tools") ?: "All", compactRows = json.maybe("compactRows") ?: false, workingSection = json.maybe("workingSection") ?: true, hiddenScopes = json.list("hiddenScopes").mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.content },
            dictates = json.maybe("dictates") ?: true, limitsUsed = json.maybe("limitsUsed") ?: false, labsSeen = json.maybe("labsSeen") ?: false, opensAtLast = json.maybe("opensAtLast") ?: false, streamTicks = json.maybe("streamTicks") ?: false,
            hiddenStrains = json.list("hiddenStrains").mapNotNull { (it as? JsonPrimitive)?.content }, views = json.list("views").map { Triple(it.words("kind"), it.words("name"), it.words("filter")) },
            rowLayout = json.words("rowLayout"), rowLayoutSetAt = json.words("rowLayoutSetAt"), swipes = json.words("swipes"), groupTint = json.maybe("groupTint") ?: false,
            microphones = json.words("microphones"), readAloud = json.words("readAloud"), rawAudio = json.words("rawAudio"),
            notifies = json.maybe("notifies") ?: false, notifiesNeedsOnly = json.maybe("notifiesNeedsOnly") ?: false,
            updates = json.maybe("updates") ?: true, hiddenUpdate = json.words("hiddenUpdate"),
        )
    }
}
