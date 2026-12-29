// What counts and how it is put together follows T3 Code packages/shared/src/usageMerge.ts, usageLimits.ts and usageFormat.ts
// at bd8b92385 (MIT, see NOTICE). Cells that only a newer, partial scan has are left out: the whole scan of the same folder counts.
package dev.terncode.feature.usage

import androidx.compose.runtime.Immutable
import dev.terncode.calls.at
import dev.terncode.calls.double
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.words
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement

@Immutable
data class LimitWindow(
    val label: String, val used: Int, val elapsed: Int?, val resets: String,
    /** As the machine says it: [kind] is session, weekly, monthly or other; [percent] is not rounded; [minutes] is how long the window is. */
    val id: String = "", val kind: String = "other", val percent: Double = used.toDouble(), val resetsAt: Instant? = null, val minutes: Long? = null,
) {
    /** Used up faster than the time goes by. */
    val ahead: Int get() = if (elapsed == null) 0 else used - elapsed
    val isAhead: Boolean get() = ahead > 5
}

/** [credits]: banked resets that can be used now; [instance] names whose. */
@Immutable
data class LimitAccount(val key: String, val driver: String, val title: String, val about: String, val windows: List<LimitWindow>, val words: String, val link: String?, val credits: Int, val environmentId: String, val instance: String,
    /** [name]: the user's own for it, else empty. [accent]: `#rrggbb`, where the user gave it one. */
    val email: String = "", val plan: String = "", val name: String = "", val accent: String = "", val checkedAt: Instant? = null,
)

object Limits {
    /** Of one machine. */
    fun of(environmentId: String, machine: String, config: JsonElement, now: Instant, zone: ZoneId): List<LimitAccount> {
        val own = config.list("providers").filter { it.flag("enabled") && it.flag("installed") && it.text("availability") != "unavailable" && it["usageLimits"] != null }
            .map { p -> account(environmentId, p.words("driver"), p.words("instanceId"), p.text("displayName") ?: kind(p.words("driver")), p.at("auth").text("email") ?: p.at("auth").text("label"), p.at("auth").text("plan") ?: p.at("auth").text("type"), machine, p["usageLimits"], now, zone).copy(email = p.at("auth").text("email").orEmpty(), plan = p.at("auth").text("label").orEmpty(), name = p.text("displayName")?.trim().orEmpty(), accent = p.text("accentColor").orEmpty()) }
        val hubs = config.list("usageLimitSources").flatMap { hub ->
            hub.list("accounts").map { a -> account(environmentId, a.words("driver"), "", kind(a.words("driver")), a.text("email") ?: a.text("id"), a.text("plan"), hub.words("label"), a["usageLimits"], now, zone).copy(email = a.text("email").orEmpty(), plan = a.text("plan").orEmpty()) } +
                hub.list("quotaAccounts").map { a -> account(environmentId, "", "", a.words("label"), null, null, hub.words("label"), a, now, zone) }
        }
        return own + hubs
    }

    /** One account that several machines know is there once: as it was looked at last. */
    fun merged(all: List<Pair<LimitAccount, String>>): List<LimitAccount> = all.groupBy { it.first.key }.values.map { same ->
        val last = same.maxBy { it.second }.first
        last.copy(name = last.name.ifEmpty { same.firstNotNullOfOrNull { (a, _) -> a.name.ifEmpty { null } }.orEmpty() }, accent = last.accent.ifEmpty { same.firstNotNullOfOrNull { (a, _) -> a.accent.ifEmpty { null } }.orEmpty() })
    }

    fun checkedAt(limits: JsonElement?): String = limits.words("checkedAt")

    private fun account(env: String, driver: String, instance: String, name: String, who: String?, plan: String?, place: String, limits: JsonElement?, now: Instant, zone: ZoneId): LimitAccount {
        val windows = limits.list("windows").map { window(it, now, zone) }
        val key = listOf(driver, who?.lowercase() ?: limits.text("credentialFingerprint") ?: "$env/$instance/$name").joinToString(":")
        val words = limits.at("unavailable").text("message") ?: if (limits.flag("needsUsageAccess")) "T3 may not read this account's limits yet. Allow it in T3 on $place." else if (limits.flag("zeroSpendCap")) "The monthly spend cap is zero" else if (windows.isEmpty()) "No limits reported" else ""
        val title = listOf(name, plan?.replaceFirstChar { it.uppercase() }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")
        return LimitAccount(key, driver, title, listOf(who.orEmpty(), place).filter { it.isNotEmpty() }.joinToString(" · "), windows, words, limits.at("externalUsage").text("url")?.takeIf { it.startsWith("https://") }, limits.at("resetCredits").int("availableCount"), env, instance, checkedAt = instant(checkedAt(limits)))
    }

    private fun instant(iso: String?): Instant? = iso?.let { runCatching { Instant.parse(it) }.getOrNull() }

    private fun window(w: JsonElement, now: Instant, zone: ZoneId): LimitWindow {
        val used = (w.double("usedPercent") ?: 0.0).coerceIn(0.0, 100.0)
        val resets = instant(w.text("resetsAt"))
        val minutes = w.long("windowDurationMins")
        val elapsed = if (resets == null || minutes == null || minutes <= 0) null else {
            val length = minutes * 60_000.0
            ((length - Duration.between(now, resets).toMillis()) / length).coerceIn(0.0, 1.0)
        }
        return LimitWindow(w.words("label"), used.roundToInt(), elapsed?.let { (it * 100).roundToInt() }, resets?.let { resetWords(it, now, zone) }.orEmpty(), w.words("id"), w.text("kind") ?: "other", used, resets, minutes)
    }

    internal fun resetWords(at: Instant, now: Instant, zone: ZoneId): String {
        val left = Duration.between(now, at)
        if (left.isNegative) return "Resets now"
        if (left.toMinutes() < 60) return "Resets in ${maxOf(1, left.toMinutes())} min"
        val there = at.atZone(zone)
        val days = there.toLocalDate().toEpochDay() - now.atZone(zone).toLocalDate().toEpochDay()
        return "Resets " + when {
            days == 0L -> TIME.format(there)
            days < 7 -> DAY.format(there)
            else -> DATE.format(there)
        }
    }

    private val TIME: DateTimeFormatter get() = dev.terncode.design.tokens.ClockStyle.format
    private val DAY = DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH)
    private val DATE = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)

    fun kind(driver: String): String = when {
        driver.startsWith("claude") -> "Claude"
        driver.startsWith("antigravity") || driver.startsWith("gemini") -> "Antigravity"
        driver == "opencode" -> "OpenCode"
        else -> driver.replaceFirstChar { it.uppercase() }
    }
}

/** One machine's answer. */
class Summary(val environmentId: String, val machine: String, val json: JsonElement)

@Immutable
data class Share(val name: String, val provider: String, val cost: Double, val tokens: Long, val priced: Boolean = true, val sessions: Long = 0)

/** [parts] by provider, in the order of [Usage.providers]. */
@Immutable
data class Bar(val label: String, val cost: List<Double>, val tokens: List<Long>)

@Immutable
data class Usage(
    val providers: List<Share>, val models: List<Share>, val bars: List<Bar>, val cost: Double, val tokens: Long, val saved: Double, val sessions: Long, val notes: List<String>,
    /** T3's "By type", "By speed" and its premium, and the tokens by kind. */
    val kinds: UsageKinds = UsageKinds(),
    /** The days it is about: while the next is read, the last one stays. */
    val days: Int = 30,
    val totals: UsageTotals = UsageTotals(),
) {
    companion object {
        val EMPTY = Usage(emptyList(), emptyList(), emptyList(), 0.0, 0, 0.0, 0, emptyList())
    }
}

/** Whether every cached token has a price: what caching saved is unknown where one has not, which is not zero. */
enum class SavingsKnown { All, Some, None }

/** [active]: the days or hours in which anything was used. */
@Immutable
data class UsageTotals(val input: Long = 0, val cacheRead: Long = 0, val cacheWrite: Long = 0, val output: Long = 0, val thinking: Long = 0, val active: Int = 0, val unpriced: Double = 0.0, val savings: SavingsKnown = SavingsKnown.None)

class UsageWindow(val days: Int, val since: LocalDate, val until: LocalDate, val sinceTime: Instant?, val untilTime: Instant?, val zone: ZoneId) {
    val isHours: Boolean get() = sinceTime != null

    companion object {
        fun of(days: Int, now: Instant, zone: ZoneId): UsageWindow {
            val today = now.atZone(zone).toLocalDate()
            if (days > 1) return UsageWindow(days, today.minusDays(days - 1L), today, null, null, zone)
            val until = Instant.ofEpochSecond(now.epochSecond / 60 * 60)
            val since = until.minus(Duration.ofHours(24))
            return UsageWindow(1, since.atZone(zone).toLocalDate(), today, since, until, zone)
        }
    }
}

object UsageMerge {
    private const val OLDEST = 4
    private const val NEWEST = 6

    private class Cell(val slot: String, val provider: String, val model: String, val cost: Double, val tokens: Long, val records: Long, val unpriced: Long, val saved: Double, val part: KindCell = KindCell(), val known: SavingsKnown? = null)

    /** [hidden]: providers that are left out. */
    fun of(all: List<Summary>, window: UsageWindow, hidden: Set<String> = emptySet()): Usage {
        val notes = ArrayList<String>()
        val usable = all.filter { s ->
            val version = s.json.int("contractVersion")
            (version in OLDEST..NEWEST).also { if (!it) notes += "${s.machine}: ${if (version < OLDEST) "T3 there is too old for this" else "T3 there is newer than this app"}" }
        }
        // A folder that two machines read is counted once, whole scans before parts of them, the latest first.
        val owner = HashMap<String, Pair<Summary, JsonElement>>()
        val ordered = usable.sortedByDescending { it.json.words("readAt") }
        for (status in listOf("ok", "partial", "failed")) for (s in ordered) for (source in s.json.list("sources")) if (source.text("status") == status) owner.putIfAbsent(key(source), s to source)
        for (s in usable) for (source in s.json.list("sources")) if (source.text("status") == "failed" || source.text("status") == "partial") source.takeIf { it.at("fingerprint").words("provider") !in hidden }.text("message")?.let { notes += "${s.machine}, ${Limits.kind(source.at("fingerprint").words("provider"))}: $it" }
        val cells = usable.flatMap { s ->
            val mine = owner.values.filter { it.first === s }.map { it.second }
            val paths = mine.mapTo(HashSet()) { it.at("fingerprint").words("provider") + " " + it.at("fingerprint").words("resolvedHomePath") }
            val providers = mine.mapTo(HashSet()) { it.at("fingerprint").words("provider") }
            s.json.list("buckets").filter { b -> b.text("sourcePath").let { if (it == null) b.words("provider") in providers else "${b.words("provider")} $it" in paths } && b.words("provider") !in hidden }.map { cell(it, window) }
        }
        val sessions = owner.values.groupBy { it.second.at("fingerprint").words("provider") }.filterKeys { it !in hidden }.mapValues { (_, of) -> of.sumOf { it.second.long("distinctSessions") ?: 0 } }
        return put(cells, window, sessions, notes.distinct())
    }

    private fun key(source: JsonElement): String = source.at("fingerprint").let { f -> f.text("physicalSourceId")?.let { "${f.words("provider")} $it" } ?: listOf(f.words("hostId"), f.words("provider"), f.words("resolvedHomePath"), f.words("volumeId")).joinToString(" ") }

    private fun cell(b: JsonElement, window: UsageWindow): Cell {
        val t = b["totals"]
        // Reasoning is a part of the output.
        val tokens = listOf("uncachedInputTokens", "cachedInputTokens", "cacheCreationTokens", "outputTokens").sumOf { t.long(it) ?: 0 }
        val slot = if (window.isHours) b.words("hourStart") else b.words("day")
        return Cell(slot, b.words("provider"), b.words("model"), b.double("costUsd") ?: 0.0, tokens, b.long("records") ?: 0, b.long("unpricedRecords") ?: 0, b.double("cacheSavingsUsd") ?: 0.0, KindCell.of(b), savingsKnown(b))
    }

    /** T3 `CacheSavings`: null where nothing was cached, so there is nothing to know. */
    private fun savingsKnown(b: JsonElement): SavingsKnown? {
        val cached = b["totals"].long("cachedInputTokens") ?: 0
        if (cached == 0L) return null
        b.long("pricedCachedInputTokens")?.let { return if (it >= cached) SavingsKnown.All else if (it > 0) SavingsKnown.Some else SavingsKnown.None }
        // Older machines price savings only for what they split by type.
        val split = b["categoryCostUsd"]
        val known = (b.long("unpricedRecords") ?: 0) == 0L && if (split == null) b.text("costSource") == "modelPriced"
        else (b.double("costUsd") ?: 0.0) - listOf("input", "cacheRead", "cacheWrite", "output").sumOf { split.double(it) ?: 0.0 } < 1e-5
        return if (known) SavingsKnown.All else if ((b.double("cacheSavingsUsd") ?: 0.0) != 0.0) SavingsKnown.Some else SavingsKnown.None
    }

    private fun totals(cells: List<Cell>): UsageTotals {
        val t = LongArray(5)
        for (c in cells) c.part.tokens.forEachIndexed { i, v -> t[i] += v }
        val records = cells.sumOf { it.records }
        val known = cells.mapNotNull { it.known }
        val savings = if (records == 0L) SavingsKnown.None else if (known.all { it == SavingsKnown.All }) SavingsKnown.All else if (known.all { it == SavingsKnown.None }) SavingsKnown.None else SavingsKnown.Some
        return UsageTotals(t[0], t[1], t[2], t[3], minOf(t[3], t[4]), cells.filter { it.tokens > 0 }.distinctBy { it.slot }.size, if (records == 0L) 0.0 else cells.sumOf { it.unpriced }.toDouble() / records, savings)
    }

    private fun put(cells: List<Cell>, window: UsageWindow, sessions: Map<String, Long>, notes: List<String>): Usage {
        val providers = cells.groupBy { it.provider }.map { (p, c) -> Share(if (p == "claude") "Claude Code" else if (p == "muse") "Muse Code" else Limits.kind(p), p, c.sumOf { it.cost }, c.sumOf { it.tokens }, sessions = sessions[p] ?: 0) }.sortedByDescending { it.cost }
        val models = cells.groupBy { it.provider to it.model }.map { (k, c) -> Share(k.second, k.first, c.sumOf { it.cost }, c.sumOf { it.tokens }, c.sumOf { it.unpriced } < c.sumOf { it.records }) }.sortedByDescending { it.cost }
        val bySlot = cells.groupBy { if (window.isHours) hour(it.slot) else it.slot }
        val slots = slots(window)
        // A quarter of a year has too many days for this width: it is shown by weeks.
        val grouped = if (window.days > 45) slots.chunked(7) else slots.map { listOf(it) }
        val bars = grouped.map { group ->
            val here = group.flatMap { bySlot[it.first].orEmpty() }
            Bar(group.first().second, providers.map { p -> here.filter { it.provider == p.provider }.sumOf { it.cost } }, providers.map { p -> here.filter { it.provider == p.provider }.sumOf { it.tokens } })
        }
        return Usage(providers, models, bars, cells.sumOf { it.cost }, cells.sumOf { it.tokens }, cells.sumOf { it.saved }, sessions.values.sum(), notes, UsageKinds.of(cells.map { it.part }, cells.sumOf { it.cost }), window.days, totals(cells))
    }

    private fun hour(iso: String): String = runCatching { Instant.parse(iso).let { it.minusSeconds(it.epochSecond % 3600).toString() } }.getOrDefault(iso)

    private fun slots(w: UsageWindow): List<Pair<String, String>> {
        if (w.sinceTime == null) return generateSequence(w.since) { it.plusDays(1) }.takeWhile { it <= w.until }.map { it.toString() to DAY.format(it) }.toList()
        val first = w.sinceTime.minusSeconds(w.sinceTime.epochSecond % 3600)
        return generateSequence(first) { it.plusSeconds(3600) }.takeWhile { it < w.untilTime }.map { it.toString() to HOUR.format(it.atZone(w.zone)) }.toList()
    }

    private val DAY = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
    private val HOUR = DateTimeFormatter.ofPattern("h a", Locale.ENGLISH)
}

object UsageWords {
    fun sessions(n: Long): String = if (n == 1L) "1 session" else String.format(Locale.ENGLISH, "%,d sessions", n)

    fun money(v: Double): String = if (v >= 1000) String.format(Locale.ENGLISH, "$%,.0f", v) else String.format(Locale.ENGLISH, "$%.2f", v)

    fun tokens(v: Long): String {
        if (abs(v) < 1000) return v.toString()
        var scaled = v / 1000.0
        var unit = 0
        while (abs(trim(scaled).toDouble()) >= 1000 && unit < 3) {
            scaled /= 1000
            unit++
        }
        return trim(scaled) + "KMBT"[unit]
    }

    private fun trim(v: Double): String = String.format(Locale.ENGLISH, if (abs(v) >= 100) "%.0f" else if (abs(v) >= 10) "%.1f" else "%.2f", v).let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it }
}
