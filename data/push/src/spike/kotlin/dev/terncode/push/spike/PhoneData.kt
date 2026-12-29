package dev.terncode.push.spike

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** One line the phone wrote when a push came in. [wall] and [elapsed] are the phone's clocks. */
@Serializable
data class Arrival(
    val kind: String = "",
    val key: String? = null,
    val at: Long = 0,
    val wall: Long = 0,
    val elapsed: Long = 0,
    val boot: Int = 0,
    val result: String = "",
    val reason: String? = null,
    val bytes: Int = 0,
    val decryptUs: Long? = null,
    val coldProcess: Boolean = false,
    val deep: Boolean = false,
    val light: Boolean = false,
    val interactive: Boolean = false,
    val openedThisBoot: Boolean = false,
    val net: String = "",
)

/** The phone's clock minus the PC's, measured at PC time [pc]. The truth is at most [within] higher. */
@Serializable
data class ClockSample(val pc: Long, val offset: Long, val within: Long)

class Clock(samples: List<ClockSample>) {
    private val samples = samples.sortedBy { it.pc }
    val known get() = samples.isNotEmpty()
    val within get() = samples.maxOfOrNull { it.within } ?: 0
    val drift get() = if (known) samples.last().offset - samples.first().offset else 0
    val lastCollected get() = samples.lastOrNull()?.pc ?: 0

    /** PC time for a time on the phone. Straight line between measurements, flat outside them. */
    fun toPc(wall: Long): Long {
        val after = samples.firstOrNull { it.pc + it.offset >= wall } ?: return wall - samples.last().offset
        val before = samples.lastOrNull { it.pc + it.offset < wall } ?: return wall - after.offset
        val span = (after.pc + after.offset) - (before.pc + before.offset)
        val part = (wall - before.pc - before.offset).toDouble() / span
        return wall - before.offset - Math.round((after.offset - before.offset) * part)
    }
}

/** "Idling history" lines of "dumpsys deviceidle", each dump headed by the PC time it was taken at. */
class DozeHistory(private val dumps: List<Dump>) {
    class Dump(val at: Long, val events: List<Pair<Long, String>>)

    val known get() = dumps.any { it.events.isNotEmpty() }

    /** The state at a PC time, or null where no dump covers it. */
    fun at(pc: Long): String? = dumps.firstNotNullOfOrNull { dump ->
        if (pc > dump.at) null else dump.events.lastOrNull { it.first <= pc }?.second
    }

    companion object {
        private val LINE = Regex("""^\s*(normal|light-idle|light-maint|deep-idle|deep-maint):\s*(\S+)""")
        private val TIME = Regex("""^[-+]?(?:(\d+)d)?(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?(?:(\d+)ms)?$""")

        fun parse(lines: List<String>): DozeHistory {
            val dumps = ArrayList<Dump>()
            var at = 0L
            var events = ArrayList<Pair<Long, String>>()
            fun close() { if (at != 0L) dumps += Dump(at, events.sortedBy { it.first }); events = ArrayList() }
            for (line in lines) {
                if (line.startsWith("# pc=")) { close(); at = line.removePrefix("# pc=").trim().toLong(); continue }
                val match = LINE.find(line) ?: continue
                val ago = duration(match.groupValues[2]) ?: continue
                events += (at - ago) to match.groupValues[1]
            }
            close()
            return DozeHistory(dumps)
        }

        /** Android's TimeUtils.formatDuration, "-1d2h3m4s5ms", as a positive number of milliseconds. */
        fun duration(text: String): Long? {
            if (text == "0") return 0
            val parts = TIME.find(text)?.groupValues?.drop(1) ?: return null
            if (parts.all { it.isEmpty() }) return null
            val units = longArrayOf(86_400_000, 3_600_000, 60_000, 1000, 1)
            return parts.withIndex().sumOf { (i, p) -> (p.toLongOrNull() ?: 0) * units[i] }
        }
    }
}

internal object Lines {
    private val JSON = Json { ignoreUnknownKeys = true }

    fun of(file: Path): List<String> = if (file.exists()) file.readLines() else emptyList()

    fun <T> json(file: Path, serializer: KSerializer<T>): List<T> = of(file).filter { it.isNotBlank() }.mapNotNull {
        try { JSON.decodeFromString(serializer, it) } catch (_: SerializationException) { null }
    }
}
