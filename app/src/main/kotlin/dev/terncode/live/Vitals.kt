// What strains a machine follows T3 Code packages/contracts/src/resourceTelemetry.ts and apps/mobile/src/features/home/HostPressurePill.tsx
// at 58a4e59 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.double
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.feature.inbox.model.HeavyAgent
import dev.terncode.feature.inbox.model.Strain
import dev.terncode.feature.inbox.model.UsageChip
import dev.terncode.feature.usage.LimitAccount
import dev.terncode.feature.usage.Limits
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The accounts' limits and the machines' strain, out of what the machines say of themselves. */
internal class Vitals(private val backend: Backend, private val scope: CoroutineScope, private val told: (List<LimitAccount>) -> Unit) {
    @OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun follow() {
        scope.launch {
            backend.inbox.state.map { s -> s.environments.map { it.id } }.distinctUntilChanged().flatMapLatest { ids ->
                val all = ids.map(backend::calls)
                if (all.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyList())
                else combine(all.map { m -> combine(m.config, m.online) { c, on -> Triple(m, c, on) } }) { it.toList() }
            }.debounce(700).collect { all -> look(all.map { Triple(it.first, it.second as JsonElement, it.third) }) }
        }
    }

    private fun look(all: List<Triple<MachineCalls, JsonElement, Boolean>>) {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val accounts = Limits.merged(all.flatMap { (m, config, _) -> Limits.of(m.environmentId, m.name, config, now, zone).map { a -> a to config.list("providers").firstOrNull { it.text("instanceId") == a.instance }?.let { Limits.checkedAt(it["usageLimits"]) }.orEmpty() } })
        told(accounts)
        // What a machine that is away said last is no warning now.
        backend.inbox.vitals(meters(accounts), all.filter { it.third }.mapNotNull { (m, config, _) -> strain(m.environmentId, m.name, config["hostPressure"]) { id -> backend.inbox.row(dev.terncode.feature.inbox.model.ThreadKey(m.environmentId, id))?.title } })
    }

    companion object {
        /** The fullest limit of each kind of agent: one meter for Claude, one for Codex, however many accounts and machines. */
        fun meters(accounts: List<LimitAccount>): List<UsageChip> = accounts.groupBy { family(it.driver) }.mapNotNull { (_, of) ->
            val (a, w) = of.flatMap { a -> a.windows.map { a to it } }.maxByOrNull { it.second.used } ?: return@mapNotNull null
            val short = w.label.split(' ').let { p -> if (p.size >= 2 && p[0].toIntOrNull() != null) p[0] + p[1].take(1).lowercase() else w.label.take(6) }
            UsageChip(short, w.used, "${spoken(a.driver, a.title)}, ${w.label.lowercase()} limit", a.driver)
        }

        private fun spoken(driver: String, title: String) = when (family(driver)) {
            "claude" -> "Claude"
            "codex" -> "Codex"
            "gemini" -> "Gemini"
            else -> title
        }

        /** Accounts of one maker share a meter: Claude through T3 Connect and on the machine are the same. */
        private fun family(driver: String) = when {
            driver.startsWith("claude") -> "claude"
            driver.startsWith("codex") || driver == "openai" -> "codex"
            driver.startsWith("gemini") || driver.startsWith("antigravity") -> "gemini"
            else -> driver
        }

        private val WARNED = setOf("elevated", "severe")
        private val KINDS = listOf("memory", "disk", "cpu", "io")

        fun strain(environmentId: String, name: String, p: JsonElement?, title: (String) -> String?): Strain? {
            // A Mac says itself when it warns of memory; that decides, where it is told (T3 `hostPressureWarningKinds`).
            val said = (p as? JsonObject)?.get("macOSMemory")
            val mac = said as? JsonObject
            val kinds = KINDS.filter { k -> if (k != "memory" || said == null) p.text(k) == "severe" else mac != null && p.text(k) in WARNED }
            if (kinds.isEmpty()) return null
            val byCpu = p.text("cpu") == "severe" && p.text("memory") != "severe"
            val agents = p.list("heaviestAgents").take(5).map { a ->
                val id = a.text("threadId").orEmpty()
                val cores = a.double("cpuCores")
                HeavyAgent(id, title(id) ?: a.words("agent").replaceFirstChar { it.uppercase() }, if (byCpu && cores != null) "%.1f cores".format(Locale.ENGLISH, cores) else size(a.long("memoryBytes") ?: 0))
            }
            return Strain(environmentId, name, kinds, kinds.associateWith { (if (it == "memory" && mac != null) mac.long("since") else p["severeSince"].long(it)) ?: -1 }, kinds.map { if (it == "memory" && mac != null) macWords(mac.long("agentBytes")) else words(it, p.long("diskFreeBytes")) }, agents)
        }

        private fun macWords(agents: Long?) =
            if (agents == null) "macOS can include local agents and their tools in T3 Code’s memory total."
            else "Local agents and their tools use about ${size(agents)}. macOS can include this in T3 Code’s memory total."

        private fun words(kind: String, free: Long?) = when (kind) {
            "memory" -> "Agents keep waiting while the system frees up memory, so they may stop responding. Stopping the largest agent helps the rest."
            "disk" -> (free?.let { "${size(it)} left where T3 Code keeps its data and worktrees. Agents fail once it is full." } ?: "Agents fail once the disk is full.") + " Remove worktrees you no longer need."
            "cpu" -> "Some tasks are waiting for a free CPU."
            else -> "Some tasks are waiting for disk reads or writes."
        }

        private fun size(bytes: Long) = if (bytes >= 1L shl 30) "%.1f GB".format(Locale.ENGLISH, bytes / (1L shl 30).toDouble()) else "${bytes shr 20} MB"
    }
}
