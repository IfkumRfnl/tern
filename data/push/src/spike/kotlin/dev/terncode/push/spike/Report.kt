package dev.terncode.push.spike

import java.nio.file.Path

enum class Verdict(val text: String) { MET("met"), MISSED("missed"), NOT_ENOUGH("not enough data") }

/** One line of the table. Latencies in milliseconds, on the PC's clock, over the arrivals that count. */
class Row(
    val name: String,
    val target: String,
    val counted: Int,
    val missing: Int,
    /** Sent less than 15 minutes before the last collection and not there yet. */
    val open: Int,
    val failed: Int,
    val skipped: Int,
    /** Arrived, but the phone was not in this condition when the push was sent. */
    val otherState: Int,
    latencies: List<Long>,
    val verdict: Verdict,
) {
    private val sorted = latencies.sorted()
    val p50 = percentile(50)
    val p95 = percentile(95)
    val max = sorted.lastOrNull()

    private fun percentile(p: Int): Long? = if (sorted.isEmpty()) null else sorted[(sorted.size * p + 99) / 100 - 1]
}

/** Joins what the PC sent with what the phone received and holds it against the targets of plan 4.5.2. */
class Report private constructor(
    private val sends: List<SendRecord>,
    private val arrivals: List<Arrival>,
    private val clock: Clock,
    private val doze: DozeHistory,
) {
    private enum class Fits { YES, NO }
    private class Push(val sentAt: Long, val arrival: Arrival?, val latency: Long?)

    /** The first arrival of each event decides; repeats are only counted. */
    private val first = arrivals.filter { it.result == "accepted" && it.key != null }
        .groupBy { it.key!! }.mapValues { (_, same) -> same.minBy { it.wall } }

    val rows: List<Row> = listOf(idle(), dozing(), reboot())

    private fun idle() = row("idle", "99% within 5 s", listOf(Part.IDLE), 30, ::idleFits) { it.share(5_000) >= 0.99 }

    private fun dozing() = row("doze", "95% within 30 s, 100% within 15 min", listOf(Part.DOZE), 20, ::dozeFits) {
        it.share(30_000) >= 0.95 && it.share(900_000) >= 1.0
    }

    private fun reboot() = row("reboot", "delivered once unlocked, app not opened", listOf(Part.REBOOT_LOCKED, Part.REBOOT_UNLOCKED), 5, ::rebootFits) {
        it.share(Long.MAX_VALUE) >= 1.0
    }

    private fun idleFits(p: Push): Fits {
        val state = doze.at(p.sentAt)
        val awake = state == null || state == "normal"
        return if (awake && p.arrival?.interactive != true) Fits.YES else Fits.NO
    }

    /** By the state when it was sent: a push held back until a maintenance window arrives in a phone that is awake. */
    private fun dozeFits(p: Push): Fits {
        val state = doze.at(p.sentAt)
        val deep = if (state != null) state == "deep-idle" else p.arrival == null || p.arrival.deep
        return if (deep) Fits.YES else Fits.NO
    }

    private fun rebootFits(p: Push) = if (p.arrival?.openedThisBoot == true) Fits.NO else Fits.YES

    /** Null for a push that never came. */
    private fun List<Long?>.share(limit: Long) = if (isEmpty()) 0.0 else count { it != null && it <= limit }.toDouble() / size

    private fun row(name: String, target: String, parts: List<Part>, minimum: Int, fits: (Push) -> Fits, met: (List<Long?>) -> Boolean): Row {
        val mine = sends.filter { s -> parts.any { it.id == s.part } }
        val results = mine.filterIsInstance<SendRecord.Result>().associateBy { it.part to it.index }
        val tries = mine.filterIsInstance<SendRecord.Try>()
        val accepted = tries.filter { results[it.part to it.index]?.status in 200..299 || it.key in first }
        val (fitting, other) = accepted.map(::push).partition { fits(it) == Fits.YES }
        val (arrived, absent) = fitting.partition { it.arrival != null }
        val (missing, open) = absent.partition { it.sentAt <= clock.lastCollected - OPEN_MS }
        val judged = arrived.map { it.latency } + missing.map { null }
        val verdict = when {
            !clock.known || open.isNotEmpty() || judged.size < minimum -> Verdict.NOT_ENOUGH
            met(judged) -> Verdict.MET
            else -> Verdict.MISSED
        }
        return Row(
            name, target, arrived.size, missing.size, open.size, tries.size - accepted.size,
            mine.count { it is SendRecord.Skip }, other.size, arrived.mapNotNull { it.latency }, verdict,
        )
    }

    private fun push(sent: SendRecord.Try): Push {
        val arrival = first[sent.key]
        return Push(sent.at, arrival, if (arrival != null && clock.known) clock.toPc(arrival.wall) - sent.at else null)
    }

    fun markdown(): String = buildString {
        appendLine("| Condition | Target | Arrived | Missing | Open | Not accepted | Skipped | Other state | p50 ms | p95 ms | Max ms | Result |")
        appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|")
        for (r in rows) {
            appendLine(
                "| ${r.name} | ${r.target} | ${r.counted} | ${r.missing} | ${r.open} | ${r.failed} | ${r.skipped} | ${r.otherState} " +
                    "| ${r.p50 ?: ""} | ${r.p95 ?: ""} | ${r.max ?: ""} | ${r.verdict.text} |",
            )
        }
        appendLine()
        notes().forEach { appendLine("- $it") }
    }

    private fun notes(): List<String> = buildList {
        if (!clock.known) add("The clock offset was never measured, so there are no latencies.")
        else add("Clock offset measured to within ${clock.within} ms; it moved by ${clock.drift} ms between the first and last measurement.")
        if (!doze.known) add("There is no doze history; dozing is judged by what the phone said on arrival, which leaves out pushes that waited.")
        afterUnlock()?.let { add("Sent while locked after a reboot, arrived ${it.first} to ${it.last} ms after unlocking (as marked by hand).") }
        jump()?.let { add("The phone's clock jumped by $it ms during one boot. Latencies may be off by that much.") }
        val tries = sends.filterIsInstance<SendRecord.Try>()
        val early = tries.count { (push(it).latency ?: 0) < -clock.within }
        if (early > 0) add("$early arrived before it was sent: the clock offset is wrong.")
        add("${arrivals.count { it.result == "duplicate" }} duplicate, ${arrivals.count { it.coldProcess }} with the app's process not running before.")
        val refused = arrivals.filter { it.result == "refused" }.groupingBy { it.reason ?: "unknown" }.eachCount()
        if (refused.isNotEmpty()) add("Refused: " + refused.entries.joinToString { "${it.key}: ${it.value}" })
        val sizes = tries.filter { it.key in first }.groupingBy { it.bytes }.eachCount().toSortedMap()
        if (sizes.isNotEmpty()) add("Arrived by body size: " + sizes.entries.joinToString { "${it.key}: ${it.value}" })
        val nets = first.values.groupingBy { it.net }.eachCount()
        if (nets.isNotEmpty()) add("Network on arrival: " + nets.entries.joinToString { "${it.key.ifEmpty { "unknown" }}: ${it.value}" })
        val decrypt = first.values.mapNotNull { it.decryptUs }.sorted()
        if (decrypt.isNotEmpty()) add("Decryption on the phone: median ${decrypt[decrypt.size / 2] / 1000.0} ms, slowest ${decrypt.last() / 1000.0} ms.")
        val codes = sends.filterIsInstance<SendRecord.Result>().groupingBy { it.error ?: "${it.status}" }.eachCount()
        if (codes.isNotEmpty()) add("Server answers: " + codes.entries.joinToString { "${it.key}: ${it.value}" })
    }

    private fun afterUnlock(): LongRange? {
        val unlocked = sends.firstNotNullOfOrNull { s -> (s as? SendRecord.Start)?.takeIf { it.part == Part.REBOOT_UNLOCKED.id } } ?: return null
        val tries = sends.filterIsInstance<SendRecord.Try>().filter { it.part == Part.REBOOT_LOCKED.id }
        val delays = tries.mapNotNull { t -> push(t).latency?.let { t.at + it - unlocked.at } }
        return if (delays.isEmpty()) null else delays.min()..delays.max()
    }

    private fun jump(): Long? = arrivals.filter { it.wall > 0 && it.result != "refused" }.groupBy { it.boot }.values
        .map { same -> same.maxOf { it.wall - it.elapsed } - same.minOf { it.wall - it.elapsed } }
        .maxOrNull()?.takeIf { it > 1000 }

    companion object {
        private const val OPEN_MS = 900_000L

        fun of(dir: Path) = Report(
            RunLog(dir.resolve("sends.jsonl")).read(),
            Lines.json(dir.resolve("arrivals.jsonl"), Arrival.serializer()).filter { it.kind == "push" },
            Clock(Lines.json(dir.resolve("clock.jsonl"), ClockSample.serializer())),
            DozeHistory.parse(Lines.of(dir.resolve("doze.txt"))),
        )
    }
}
