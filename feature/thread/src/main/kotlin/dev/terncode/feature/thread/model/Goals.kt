// Ported from T3 Code packages/client-runtime/src/state/threadExecution.ts (presentProviderGoal, formatGoalTokens),
// packages/shared/src/orchestrationTimingCopy.ts (formatDuration) and the goal pill of
// apps/mobile/src/features/threads/ThreadDetailScreen.tsx, at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToLong

/** A provider's goal for the thread (`OrchestrationV2ProviderGoal`). [tokenBudget] null: none. */
data class Goal(
    val objective: String,
    val status: String,
    val tokensUsed: Long? = null,
    val tokenBudget: Long? = null,
    val timeUsedSeconds: Long? = null,
    val checks: Long? = null,
)

/** What the bar says of a goal: `ProviderGoalPresentation`. */
data class GoalWords(val title: String, val objective: String, val usage: String?, val canResume: Boolean)

/** A text command sent to the thread for the goal, as T3's buttons send them. */
enum class GoalOrder(val label: String, val spoken: String, val command: String) {
    Resume("Resume", "Resume goal", "/goal resume"),
    Clear("Clear", "Clear goal", "/goal clear"),
}

object Goals {
    private val TITLES = mapOf(
        "active" to "Pursuing goal",
        "paused" to "Goal paused",
        "blocked" to "Goal blocked",
        "usage_limited" to "Goal hit a usage limit",
        "budget_limited" to "Goal reached its token budget",
        "complete" to "Goal complete",
    )

    /** The goal of a shell row; null for none, or one that this app cannot read. */
    fun parse(e: JsonElement?): Goal? {
        val o = e as? JsonObject ?: return null
        fun text(name: String) = (o[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        fun number(name: String) = (o[name] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 }
        val objective = text("objective")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val status = text("status")?.takeIf { it in TITLES } ?: return null
        return Goal(objective, status, number("tokensUsed"), number("tokenBudget"), number("timeUsedSeconds"), number("checks"))
    }

    /** `presentProviderGoal`. T3's phone passes [working] false: an active goal is then "Goal set". */
    fun present(goal: Goal, working: Boolean): GoalWords {
        val usage = ArrayList<String>()
        val used = goal.tokensUsed
        if (used != null && used > 0) usage += if (goal.tokenBudget == null) "${tokens(used)} tokens" else "${tokens(used)} / ${tokens(goal.tokenBudget)} tokens"
        val time = goal.timeUsedSeconds
        if (time != null && time >= 60) usage += duration(time * 1000)
        val checks = goal.checks
        if (checks != null && checks > 0) usage += if (checks == 1L) "1 check" else "$checks checks"
        return GoalWords(
            title = if (goal.status == "active" && !working) "Goal set" else TITLES.getValue(goal.status),
            objective = goal.objective,
            usage = usage.joinToString(" · ").ifEmpty { null },
            canResume = goal.status != "active" && goal.status != "complete",
        )
    }

    /**
     * The buttons the pill offers. The server takes no goal orders for Antigravity and no Resume for Claude; Resume would
     * stop other work, so it waits until the thread is quiet.
     */
    fun orders(words: GoalWords, driver: String?, busy: Boolean): List<GoalOrder> = when {
        driver == "antigravity" -> emptyList()
        words.canResume && driver != "claudeAgent" && !busy -> listOf(GoalOrder.Resume, GoalOrder.Clear)
        else -> listOf(GoalOrder.Clear)
    }

    /** `formatGoalTokens`. */
    fun tokens(n: Long): String {
        if (n < 1_000) return n.toString()
        val thousands = jsRound(n / 1_000.0)
        if (thousands < 1_000) return "${thousands}k"
        val millions = jsRound(n / 100_000.0) / 10.0
        return (if (millions % 1.0 == 0.0) millions.toLong().toString() else millions.toString()) + "m"
    }

    /** `formatDuration`. */
    fun duration(ms: Long): String {
        if (ms < 0) return "0ms"
        if (ms < 1_000) return "${maxOf(1, ms)}ms"
        if (ms < 10_000) {
            val tenths = jsRound(ms / 100.0)
            return if (tenths % 10 == 0L) "${tenths / 10}s" else "${tenths / 10}.${tenths % 10}s"
        }
        val total = jsRound(ms / 1_000.0)
        if (total < 60) return "${total}s"
        val h = total / 3_600
        val m = total % 3_600 / 60
        val s = total % 60
        return when {
            h == 0L -> "${m}m ${s}s"
            m > 0 -> "${h}h ${m}m ${s}s"
            s > 0 -> "${h}h ${s}s"
            else -> "${h}h"
        }
    }

    /** JavaScript's `Math.round`: halves go up. */
    private fun jsRound(x: Double): Long = kotlin.math.floor(x + 0.5).roundToLong()
}
