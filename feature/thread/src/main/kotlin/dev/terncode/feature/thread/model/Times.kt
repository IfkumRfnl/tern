package dev.terncode.feature.thread.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** `4s`, `2m 05s`, `1h 07m`: `elapsed` of the prototype's core.js. */
fun elapsed(ms: Long): String {
    val s = maxOf(0L, ms / 1000)
    val h = s / 3600
    val m = s / 60 % 60
    return when {
        h > 0 -> "${h}h ${two(m)}m"
        m > 0 -> "${m}m ${two(s % 60)}s"
        else -> "${s}s"
    }
}

/** Of a timer that runs: tenths for the first ten seconds, then as [elapsed] (T3 `formatLiveDuration`, orchestrationTimingCopy.ts at 29b539fc0). */
fun liveElapsed(ms: Long): String = if (ms >= LIVE_TENTHS_MS) elapsed(ms) else maxOf(0L, ms / 100).let { "${it / 10}.${it % 10}s" }

/** How long until [liveElapsed] says something else. */
fun liveTick(ms: Long): Long = if (ms < LIVE_TENTHS_MS) 100 - ms.mod(100L) else 1000 - ms.mod(1000L)

private const val LIVE_TENTHS_MS = 10_000L

private fun two(v: Long) = if (v < 10) "0$v" else v.toString()

/** A time of the wire in ms since the epoch; null for what is none. */
fun millis(time: String?): Long? {
    if (time.isNullOrEmpty()) return null
    return try {
        Instant.parse(time).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

private val Clock: DateTimeFormatter get() = dev.terncode.design.tokens.ClockStyle.format

/** `9:41 PM` */
fun clock(ms: Long, zone: ZoneId): String = Clock.format(Instant.ofEpochMilli(ms).atZone(zone))

/** The time alone today, `12/8 8:46 PM` on another day, with its year in another year (T3 `formatMessageTimestamp`). */
fun stamp(ms: Long, zone: ZoneId, today: LocalDate): String {
    val at = Instant.ofEpochMilli(ms).atZone(zone)
    val time = Clock.format(at)
    val day = at.toLocalDate()
    if (day == today) return time
    return "${(if (day.year == today.year) DayMonth else DayMonthYear).format(day)} $time"
}

/** Day and month in the order of the phone's language. */
private val DayMonthYear: DateTimeFormatter by lazy(LazyThreadSafetyMode.PUBLICATION) { DateTimeFormatter.ofPattern(datePattern().replace(Regex("y+"), "yyyy"), Locale.getDefault()) }
private val DayMonth: DateTimeFormatter by lazy(LazyThreadSafetyMode.PUBLICATION) { DateTimeFormatter.ofPattern(datePattern().replace(Regex("""[^\p{L}']*y+[^\p{L}']*"""), "").ifEmpty { "M/d" }, Locale.getDefault()) }

private fun datePattern(): String =
    java.time.format.DateTimeFormatterBuilder.getLocalizedDateTimePattern(java.time.format.FormatStyle.SHORT, null, java.time.chrono.IsoChronology.INSTANCE, Locale.getDefault())
        .takeIf { p -> p.all { it in "yMd" || !it.isLetter() } } ?: "M/d/yy"
