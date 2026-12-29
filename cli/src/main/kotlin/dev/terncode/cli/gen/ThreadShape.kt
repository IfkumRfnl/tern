package dev.terncode.cli.gen

import kotlin.math.exp
import kotlin.random.Random

/** A log-normal length distribution given by its median and 90th percentile, capped at [max] characters. */
data class Lengths(val median: Int, val p90: Int, val max: Int) {
    private val sigma = kotlin.math.ln(p90.toDouble() / median) / 1.2816

    fun draw(random: Random): Int {
        var gauss = 0.0
        repeat(12) { gauss += random.nextDouble() }
        return (median * exp(sigma * (gauss - 6.0))).toInt().coerceIn(1, max)
    }
}

/**
 * What a synthetic thread looks like: how many items of each type, and how long their bodies are.
 * [estimated] says the numbers were not measured on a real thread.
 */
class ThreadShape(val name: String, val seed: Int, val runs: Int, val counts: Map<String, Int>, val estimated: Boolean) {
    var assistantText = Lengths(420, 2600, 60_000)
    var userText = Lengths(160, 900, 20_000)
    var reasoningText = Lengths(350, 1400, 8_000)
    var commandInput = Lengths(60, 220, 4_000)
    var diff = Lengths(500, 4_000, 40_000)

    /** Command output is withheld by the server in snapshots (`outputOmitted`), so it adds nothing. */
    val items: Int get() = counts.values.sum()

    companion object {
        /**
         * The largest snapshot the server's paging policy normally sends is 1 MiB, 10 user turns or 500 rows
         * (`threadHistoryPaging.ts`), so this fixture fills exactly that window.
         */
        val MIB = ThreadShape("snapshot-1mib", seed = 11, runs = 10, estimated = true, counts = mapOf(
            "user_message" to 10, "assistant_message" to 130, "reasoning" to 60, "command_execution" to 150, "file_change" to 70,
            "dynamic_tool" to 40, "file_search" to 20, "checkpoint" to 10, "todo_list" to 6, "web_search" to 4))
            .apply { assistantText = Lengths(620, 4000, 60_000) }

        /** ESTIMATED shape. Replace its numbers with `tern measure` output when the user has run it. */
        val LONGEST = ThreadShape("longest-thread", seed = 29, runs = 160, estimated = true, counts = mapOf(
            "user_message" to 160, "assistant_message" to 1260, "reasoning" to 700, "command_execution" to 1500, "file_change" to 620,
            "dynamic_tool" to 360, "file_search" to 160, "checkpoint" to 160, "todo_list" to 50, "web_search" to 30))

        val ALL = listOf(MIB, LONGEST)
    }
}
