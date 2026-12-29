// Ported from T3 Code packages/shared/src/usageLimits.ts (collectLimitPools, displayLimitWindows, elapsedShare, paceOfShares) and
// usageLimitsCopy.ts (formatDuration) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.usage

import androidx.compose.runtime.Immutable
import java.time.Instant
import kotlin.math.roundToInt

enum class Pace(val words: String) { Ahead("Ahead of pace"), On("On pace"), Under("Under pace") }

/** One account's part of a window. [refill]: how much of it comes back when it resets. */
@Immutable
data class PoolMember(val account: LimitAccount, val percent: Double, val resetsAt: Instant?, val minutes: Long?, val refill: Double) {
    val left: Int get() = (100 - percent.coerceIn(0.0, 100.0)).roundToInt()

    /** How much of the window is still to come, 0 to 1. */
    fun timeLeft(now: Instant): Double? = elapsed(resetsAt, minutes, now)?.let { 1 - it }
}

/** A limit that several accounts of one agent have together. [columns] has a place for each account, null where it has no such window. */
@Immutable
data class PoolWindow(val id: String, val kind: String, val label: String, val about: String, val columns: List<PoolMember?>, val left: Int, val pace: Pace?, val next: PoolReset?) {
    val single: PoolMember? get() = columns.singleOrNull()
}

/** When something comes back next, and how much of all accounts' it is. */
@Immutable
data class PoolReset(val at: Instant, val percent: Int)

@Immutable
data class LimitPool(val driver: String, val accounts: List<LimitAccount>, val windows: List<PoolWindow>)

object LimitPools {
    fun of(accounts: List<LimitAccount>, now: Instant): List<LimitPool> = accounts.filter { it.driver.isNotEmpty() && it.windows.isNotEmpty() }.groupBy { it.driver }.map { (driver, members) ->
        val first = members.flatMap { it.windows }.minWithOrNull(order(driver))
        fun reset(a: LimitAccount) = a.windows.firstOrNull { first != null && key(driver, it) == key(driver, first) }?.let { member(a, it, now).resetsAt } ?: Instant.MAX
        val sorted = members.sortedWith(compareBy<LimitAccount> { reset(it) }.thenBy { it.name.ifEmpty { it.email.ifEmpty { it.key } }.lowercase() }.thenBy { it.key })
        LimitPool(driver, sorted, shown(driver, windows(driver, sorted, now)))
    }

    private val KINDS = listOf("session", "weekly", "monthly", "other")
    private fun kindRank(w: LimitWindow) = KINDS.indexOf(w.kind).let { if (it < 0) KINDS.size else it }

    private fun order(driver: String): Comparator<LimitWindow> = if (driver != "antigravity") compareBy { kindRank(it) }
    else compareBy<LimitWindow> { family(it).first }.thenBy { family(it).second }.thenBy { kindRank(it) }.thenBy { it.id }

    /** Antigravity has a limit for its own models and one for the others'. */
    private fun family(w: LimitWindow): Pair<Int, String> {
        val label = w.label.trim().lowercase()
        val group = Regex("^(.+?)(?: · .+| session| weekly)$").find(label)?.groupValues?.get(1)?.trim()
        val prefix = Regex("^(.+)-[^-]+$").find(w.id)?.groupValues?.get(1)?.lowercase()
        if (prefix == "gemini" || prefix?.startsWith("gemini-") == true || label == "session" || label == "weekly" || group?.startsWith("gemini") == true || label.startsWith("gemini ")) return 0 to (prefix ?: "gemini")
        if (prefix == "3p" || prefix?.startsWith("3p-") == true || label.startsWith("claude and gpt ") || group != null && ("claude" in group || "gpt" in group)) return 1 to (prefix ?: "3p")
        return 2 to (prefix ?: group?.takeIf { it != "antigravity" } ?: w.id.lowercase())
    }

    /** Codex's ids name places; its cap for one person is a limit of its own. */
    private fun key(driver: String, w: LimitWindow) = if (driver == "codex" && w.id != "individual") w.kind else "${w.kind}:${w.id}"

    /** What a plan has beside the smallest one, where the makers say it. Claude's numbers are about the session only. */
    private fun capacity(a: LimitAccount, kind: String): Int? = when {
        a.driver == "codex" && (kind == "session" || kind == "weekly") -> mapOf("ChatGPT Plus Subscription" to 1, "ChatGPT Pro 100 Subscription" to 5, "ChatGPT Pro 200 Subscription" to 20)[a.plan]
        a.driver == "claudeAgent" && kind == "session" -> mapOf("Pro" to 1, "Max" to 5, "Ultra" to 20)[a.plan]
        else -> null
    }

    /** With the week used up a session is of no use, whatever it says: it comes back when both do. */
    private fun member(a: LimitAccount, w: LimitWindow, now: Instant): PoolMember {
        val week = if (w.kind != "session") null else a.windows.firstOrNull { it.percent >= 100 && if (a.driver == "claudeAgent") it.id == "seven_day" else a.driver == "codex" && it.kind == "weekly" }
        if (week == null) return PoolMember(a, w.percent, w.resetsAt, w.minutes, w.percent)
        val cutoff = maxOf(now, a.checkedAt ?: now)
        val byWeek = week.resetsAt
        val bySession = w.resetsAt
        if (byWeek == null || bySession == null || byWeek <= cutoff || bySession <= cutoff) return PoolMember(a, 100.0, null, null, 0.0)
        return if (bySession <= byWeek) PoolMember(a, 100.0, byWeek, null, 100.0)
        else if (w.percent >= 100) PoolMember(a, 100.0, bySession, null, 100.0)
        else PoolMember(a, 100.0, byWeek, null, 100 - w.percent)
    }

    private fun windows(driver: String, accounts: List<LimitAccount>, now: Instant): List<Pair<LimitWindow, PoolWindow>> {
        val byKey = LinkedHashMap<String, MutableList<Pair<LimitWindow, PoolMember>>>()
        for (a in accounts) for (w in a.windows) {
            val pooled = key(driver, w)
            val at = if (byKey[pooled]?.any { it.second.account === a } == true) "${w.kind}:${w.id}" else pooled
            byKey.getOrPut(at) { ArrayList() } += w to member(a, w, now)
        }
        return byKey.map { (_, of) ->
            val first = of[0].first
            val members = of.map { it.second }
            // One plan that is not known makes them incomparable: each counts once then.
            val known = members.map { capacity(it.account, first.kind) }
            val weights = if (known.all { it != null }) known.map { it!!.toDouble() } else members.map { 1.0 }
            val all = weights.sum()
            val used = (members.indices.map { members[it].percent * weights[it] }.sorted().sum() / all).coerceIn(0.0, 100.0)
            // Pace is only of those with a clock.
            val timed = members.indices.mapNotNull { i -> elapsed(members[i].resetsAt, members[i].minutes, now)?.let { Triple(members[i].percent, it, weights[i]) } }
            val pace = if (timed.isEmpty()) null else timed.sumOf { it.third }.let { sum -> paceOf(timed.sumOf { it.first * it.third } / sum, timed.sumOf { it.second * it.third } / sum) }
            val next = members.indices.mapNotNull { i -> members[i].resetsAt?.let { PoolReset(it, (members[i].refill * weights[i] / all).roundToInt()) } }.filter { it.at > now && it.percent > 0 }.minByOrNull { it.at }
            val byAccount = members.associateBy { it.account.key }
            first to PoolWindow(first.id, first.kind, first.label, "", accounts.map { byAccount[it.key] }, (100 - used).roundToInt(), pace, next)
        }.sortedWith { a, b -> order(driver).compare(a.first, b.first) }
    }

    private val CURSOR = listOf(
        Triple("totalPercentUsed", "Overall", "All usage on your plan this billing cycle."),
        Triple("autoPercentUsed", "Cursor Models", "Grok, Composer, and Auto use this allowance."),
        Triple("apiPercentUsed", "Other Models", "Usage allowance for third-party models such as Claude, GPT, and Gemini."),
    )

    /** Cursor says a total and its parts: the total is left out when it says nothing more. */
    private fun shown(driver: String, all: List<Pair<LimitWindow, PoolWindow>>): List<PoolWindow> {
        val windows = all.map { it.second }
        if (driver != "cursor") return windows
        val total = windows.firstOrNull { it.id == "totalPercentUsed" }
        val auto = windows.firstOrNull { it.id == "autoPercentUsed" }
        val isTwice = windows.size == 2 && total != null && auto != null && total.columns.map { it?.percent to it?.resetsAt } == auto.columns.map { it?.percent to it?.resetsAt }
        val hides = isTwice || auto != null && windows.any { it.id == "apiPercentUsed" }
        return windows.filter { !hides || it !== total }.map { w ->
            val said = CURSOR.firstOrNull { it.first == w.id }
            if (said == null || isTwice) w else w.copy(label = said.second, about = if (windows.size == 1) "" else said.third)
        }.sortedBy { w -> CURSOR.indexOfFirst { it.first == w.id }.let { if (it < 0) CURSOR.size else it } }
    }

    /** "2d 4h", "3h 5m", "12m". Less than a minute is still one. */
    fun duration(from: Instant, to: Instant): String {
        val left = maxOf(0, to.toEpochMilli() - from.toEpochMilli())
        val minutes = left / 60_000
        return if (minutes >= 1440) "${minutes / 1440}d ${minutes % 1440 / 60}h" else if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${if (left > 0) maxOf(1, minutes) else 0}m"
    }

    /** The letters of an address: its first and its domain's first. */
    fun initials(email: String): String = (email.substringBefore('@').take(1) + email.substringAfter('@', "").take(1)).uppercase()
}

internal fun elapsed(resetsAt: Instant?, minutes: Long?, now: Instant): Double? {
    if (resetsAt == null || minutes == null || minutes <= 0) return null
    val length = minutes * 60_000.0
    return ((length - (resetsAt.toEpochMilli() - now.toEpochMilli())) / length).coerceIn(0.0, 1.0)
}

internal fun paceOf(used: Double, elapsed: Double): Pace = (used - elapsed * 100).let { if (it > 5) Pace.Ahead else if (it < -5) Pace.Under else Pace.On }
