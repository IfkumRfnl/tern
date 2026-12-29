package dev.terncode.feature.usage

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class UsageTab { Limits, Cost, Tokens }

/** What the usage screen shows. What was read stays and is shown at once the next time. Main thread. */
@Stable
class UsageModel(private val scope: CoroutineScope, private val machines: () -> List<MachineCalls>) {
    var tab by mutableStateOf(UsageTab.Limits)
        private set
    var days by mutableIntStateOf(30)
        private set
    var limits by mutableStateOf<List<LimitAccount>>(emptyList())
        private set
    var usage by mutableStateOf<Usage?>(null)
        private set
    var words by mutableStateOf("")
        private set
    private var work by mutableIntStateOf(0)
    val busy: Boolean get() = work > 0
    private var watching: Job? = null
    private var reading: Job? = null
    private var showing: Job? = null

    /** What the machines answered, by the days that were asked for. */
    private val read = HashMap<Int, Reading>()
    private var refreshedAt = 0L

    private class Reading(val window: UsageWindow, val found: HashMap<String, Summary> = HashMap())

    /** The machines that count, or null for all of them, also those that come later (T3 `toggleUsageEnvironment`). */
    var selected by mutableStateOf<Set<String>?>(null)
        private set

    /** Providers that are left out of cost and tokens (T3 `toggleUsageProvider`). */
    var hidden by mutableStateOf<Set<String>>(emptySet())
        private set
    val isFiltered: Boolean get() = selected != null || tab != UsageTab.Limits && hidden.isNotEmpty()

    /** Agents whose usage T3 asks to read, on the machines shown (T3 `UsageAccessCard`). */
    var asks by mutableStateOf<List<AccessAsk>>(emptyList())
        private set
    private val summaries = HashMap<String, JsonElement>()

    /** The machines to choose from: their ids and names. */
    val choices: List<Pair<String, String>> get() = machines().map { it.environmentId to it.name }

    private fun shownMachines(): List<MachineCalls> = machines().filter { m -> selected.let { it == null || m.environmentId in it } }

    fun shown() {
        watch()
        if (System.currentTimeMillis() - refreshedAt > FRESH) refreshLimits()
        if (tab != UsageTab.Limits) read()
    }

    fun rest() {
        watching?.cancel()
        watching = null
    }

    fun show(next: UsageTab) {
        tab = next
        if (next != UsageTab.Limits && days !in read) read()
    }

    fun range(next: Int) {
        days = next
        put()
        read()
    }

    /** Null: every machine. */
    fun pick(environmentId: String?) {
        val all = choices.map { it.first }
        val now = selected ?: all.toSet()
        val next = if (environmentId == null) null else (if (environmentId in now) now - environmentId else now + environmentId).takeIf { !it.containsAll(all) }
        if (next == selected) return
        selected = next
        watch()
        put()
        if (tab != UsageTab.Limits && shownMachines().any { it.environmentId !in read[days]?.found.orEmpty() }) read()
        askAgain()
    }

    /** Null: every provider, or none when all of them are shown. */
    fun provider(name: String?) {
        hidden = if (name == null) (if (hidden.isEmpty()) PROVIDERS.keys else emptySet()) else if (name in hidden) hidden - name else hidden + name
        put()
    }

    fun unfilter() {
        hidden = emptySet()
        pick(null)
        put()
    }

    /** What was read, as it is filtered now. */
    private fun put() {
        val from = read[days] ?: return
        val here = shownMachines().mapNotNull { from.found[it.environmentId] }
        val without = hidden
        showing?.cancel()
        showing = scope.launch { usage = withContext(Dispatchers.Default) { UsageMerge.of(here, from.window, without) } }
    }

    /** The user's answer for every agent asked about; [declined] keeps their keys. The summaries are read again after. */
    fun answer(allow: Boolean, declined: Set<String>, tell: (String) -> Unit) {
        val all = asks
        run {
            val troubles = all.mapNotNull { a ->
                val m = machines().firstOrNull { it.environmentId == a.environmentId } ?: return@mapNotNull null
                m.ask("server.updateSettings", UsageAccess.update(a, m.config.value, allow && a.key !in declined)).trouble(m.name)
            }
            if (troubles.isNotEmpty()) tell("Could not save usage access. ${troubles.first()}")
            summaries.clear()
            asks = emptyList()
            read(fresh = true)
        }
    }

    private fun askAgain() {
        asks = shownMachines().flatMap { m -> UsageAccess.asks(m.environmentId, m.name, summaries[m.environmentId], m.config.value) }
    }

    fun refresh() = if (tab == UsageTab.Limits) refreshLimits() else read(fresh = true)

    /** The machines say what has changed; what is shown follows. */
    private fun watch() {
        watching?.cancel()
        val all = shownMachines()
        if (all.isEmpty()) return let { limits = emptyList() }
        watching = scope.launch {
            combine(all.map { it.config }) { it.toList() }.collect { configs ->
                limits = withContext(Dispatchers.Default) { limitsOf(all, configs) }
                askAgain()
            }
        }
    }

    private fun limitsOf(all: List<MachineCalls>, configs: List<JsonObject>): List<LimitAccount> {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val found = all.zip(configs).flatMap { (m, config) -> Limits.of(m.environmentId, m.name, config, now, zone).map { it to checked(config, it) } }
        return Limits.merged(found)
    }

    private fun checked(config: JsonElement, account: LimitAccount): String =
        config.list("providers").firstOrNull { it.text("instanceId") == account.instance }?.let { Limits.checkedAt(it.at("usageLimits")) }.orEmpty()

    private fun refreshLimits() {
        refreshedAt = System.currentTimeMillis()
        run {
            machines().filter { it.online.value }.map { m -> scope.launch { m.ask("server.refreshProviders", buildJsonObject { put("fresh", true) }, LONG) } }.joinAll()
        }
    }

    private fun run(job: suspend () -> Unit): Job = scope.launch {
        work++
        try {
            job()
        } finally {
            work--
        }
    }

    /** First what the machines have at hand, then what they find when they look. */
    private fun read(fresh: Boolean = false) {
        reading?.cancel()
        val of = days
        reading = run {
            val online = shownMachines().filter { it.online.value }
            if (online.isEmpty()) {
                words = "No machine is there"
                return@run
            }
            val now = Reading(UsageWindow.of(of, Instant.now(), ZoneId.systemDefault()))
            val window = now.window
            val troubles = ArrayList<String>()
            online.map { m ->
                scope.launch {
                    var answer = m.ask("server.getUsageSummary", payload(window) { if (!fresh) put("provisional", true) }, LONG)
                    take(m, answer, now, of)
                    if (fresh || answer !is Answer.Given || answer.value.list("sources").any { it.flag("refreshing") }) {
                        answer = m.ask("server.getUsageSummary", payload(window) { put("awaitRefresh", true) }, LONG)
                        take(m, answer, now, of)
                    }
                    answer.trouble(m.name)?.let { troubles += if (answer is Answer.None) it else "${m.name}: $it" }
                }
            }.joinAll()
            words = if (now.found.isEmpty()) troubles.joinToString("\n") else ""
        }
    }

    private fun take(m: MachineCalls, answer: Answer, now: Reading, of: Int) {
        val json = answer.value ?: return
        now.found[m.environmentId] = Summary(m.environmentId, m.name, json)
        read[of] = now
        summaries[m.environmentId] = json
        askAgain()
        if (days == of) put()
    }

    private fun payload(w: UsageWindow, more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("sinceDay", w.since.toString())
        put("untilDay", w.until.toString())
        put("timeZone", w.zone.id)
        put("resolution", if (w.isHours) "hour" else "day")
        w.sinceTime?.let { put("sinceTime", it.toString()) }
        w.untilTime?.let { put("untilTime", it.toString()) }
        more()
    }

    /** A banked reset. The answer is for the user. */
    fun useCredit(account: LimitAccount, tell: (String) -> Unit) {
        val m = machines().firstOrNull { it.environmentId == account.environmentId } ?: return
        run {
            val answer = m.ask("provider.consumeResetCredit", buildJsonObject { put("instanceId", account.instance) }, LONG)
            tell(
                answer.trouble(m.name) ?: when (answer.value.text("outcome")) {
                    "reset" -> "The limit is reset"
                    "nothingToReset" -> "There is nothing to reset"
                    "noCredit" -> "No reset is left"
                    else -> "That reset was used before"
                },
            )
            delay(500)
            refreshLimits()
        }
    }

    private companion object {
        /** T3 looks again by itself after five minutes, too. */
        const val FRESH = 5 * 60_000L
        const val LONG = 90_000L
    }
}

/** What T3 reads the usage of, in its order. */
internal val PROVIDERS = linkedMapOf("codex" to "Codex", "claude" to "Claude Code", "grok" to "Grok", "cursor" to "Cursor", "opencode" to "OpenCode", "antigravity" to "Antigravity", "pi" to "Pi", "muse" to "Muse Code")
