package dev.terncode.feature.inbox.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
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

private fun two(v: Long) = if (v < 10) "0$v" else v.toString()

/** `now`, `5m`, `3h`, `2d`, `4mo`: `ago` of the prototype's core.js. */
fun ago(ms: Long): String {
    val m = Math.floorDiv(ms, 60_000L)
    return when {
        m < 1 -> "now"
        m < 60 -> "${m}m"
        m < 1440 -> "${m / 60}h"
        m < 43_200 -> "${m / 1440}d"
        else -> "${m / 43_200}mo"
    }
}

/** The four times the snooze menu offers. [label] is the menu's word. */
enum class SnoozePreset(val label: String) {
    TwoHours("In 2 hours"),
    Evening("This evening"),
    Tomorrow("Tomorrow morning"),
    Monday("Monday"),
    ;

    /** In the zone of the phone. An evening that has passed is tomorrow's. */
    fun at(now: Long, zone: ZoneId): Long {
        val here = Instant.ofEpochMilli(now).atZone(zone)
        val time = when (this) {
            TwoHours -> here.plusHours(2)
            Evening -> here.toLocalDate().atTime(19, 0).atZone(zone).let { if (it <= here) it.plusDays(1) else it }
            Tomorrow -> here.toLocalDate().plusDays(1).atTime(MORNING).atZone(zone)
            Monday -> here.toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY)).atTime(MORNING).atZone(zone)
        }
        return time.toInstant().toEpochMilli()
    }

    private companion object {
        val MORNING: LocalTime = LocalTime.of(9, 0)
    }
}

/** A time that the user has set for the snooze menu. [day] is empty for one that is so many [minutes] from now; else it is at [time] of that day. */
data class SnoozeRule(val minutes: Int, val day: String, val time: String) {
    val label: String
        get() = when {
            day.isEmpty() && minutes % 1440 == 0 -> "In " + plural(minutes / 1440, "day")
            day.isEmpty() && minutes % 60 == 0 -> "In " + plural(minutes / 60, "hour")
            day.isEmpty() -> "In " + plural(minutes, "minute")
            else -> day.replaceFirstChar { it.uppercase() } + ", " + time
        }

    private fun plural(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"

    /** 0 when there is no such time any more: a "today" that has passed. A weekday is its next one after today. */
    fun at(now: Long, zone: ZoneId): Long {
        val here = Instant.ofEpochMilli(now).atZone(zone)
        if (day.isEmpty()) return now + minutes * 60_000L
        val date = when (day) {
            "today" -> here.toLocalDate()
            "tomorrow" -> here.toLocalDate().plusDays(1)
            else -> DayOfWeek.entries.firstOrNull { it.name.equals(day, ignoreCase = true) }?.let { here.toLocalDate().with(TemporalAdjusters.next(it)) } ?: return 0
        }
        val t = runCatching { LocalTime.parse(time) }.getOrNull() ?: return 0
        return date.atTime(t).atZone(zone).toInstant().toEpochMilli().takeIf { it > now } ?: 0
    }
}

/** One line of the snooze menu: [wake] is when that is, null when [label] says it. */
data class SnoozeChoice(val label: String, val wake: String?, val until: Long)

/** The soonest first, and one for each minute (T3 `resolveSnoozePresets`); [own]: the user's times, else the usual ones. */
fun snoozeChoices(own: List<SnoozeRule>, now: Long, zone: ZoneId): List<SnoozeChoice> {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    fun wake(until: Long, saysTime: Boolean, saysDay: Boolean): String? {
        val at = Instant.ofEpochMilli(until).atZone(zone)
        val days = ChronoUnit.DAYS.between(today, at.toLocalDate())
        val time = Formats.clock.format(at)
        // A weekday alone says nothing a week or more ahead: then it is the date.
        if (days >= 7) return "${(if (at.year == today.year) Formats.monthDay else Formats.monthDayYear).format(at)} $time"
        return if (days == 0L || saysDay) time.takeIf { !saysTime } else "${Formats.weekdayShort.format(at)} $time"
    }
    val rules = own.map { r -> r.at(now, zone).let { SnoozeChoice(r.label, if (it > 0) wake(it, r.day.isNotEmpty(), r.day.isNotEmpty()) else null, it) } }.filter { it.until > 0 }
    val all = rules.ifEmpty { SnoozePreset.entries.map { p -> p.at(now, zone).let { SnoozeChoice(p.label, wake(it, false, p == SnoozePreset.Tomorrow), it) } } }
    return all.sortedBy { it.until / 60_000 }.distinctBy { it.until / 60_000 }
}

/** Apart from the functions above: every row of the first frame uses those, and none of them needs a formatter. */
private object Formats {
    val clock: DateTimeFormatter get() = dev.terncode.design.tokens.ClockStyle.format
    val weekday: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE", Locale.US)
    val weekdayShort: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE", Locale.US)
    val monthDayYear: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
    val monthDay: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)
}

/**
 * A wake so far out it never comes: the thread stays snoozed until it is woken by hand. T3 `INDEFINITE_SNOOZE_UNTIL`
 * (client-runtime state/threadSettled.ts at 2fe9f932), 9999-12-31T23:59:59Z.
 */
const val INDEFINITE_SNOOZE_UNTIL = 253_402_300_799_000L

/** T3 `isIndefiniteSnooze`. */
fun isIndefiniteSnooze(until: Long): Boolean = until >= INDEFINITE_SNOOZE_UNTIL

/**
 * When a snoozed row wakes, at its end: `∞`, `45m`, `3h`, `2d`, or `now` (T3 `snoozeWakeLabel`, client-runtime
 * state/threadSettled.ts at ec4afc4a9): clock minutes, hours and days rounded up.
 */
fun snoozeWake(until: Long, now: Long): String {
    if (isIndefiniteSnooze(until)) return "∞"
    if (until <= now) return "now"
    val minutes = maxOf(1L, Math.floorDiv(until, 60_000L) - Math.floorDiv(now, 60_000L))
    return when {
        minutes < 60 -> "${minutes}m"
        minutes < 24 * 60 -> "${(minutes + 59) / 60}h"
        else -> "${(minutes + 24 * 60 - 1) / (24 * 60)}d"
    }
}

/** `Until tomorrow, 9:00 AM`, the second line of a snoozed row. */
fun snoozeLine(until: Long, now: Long, zone: ZoneId): String {
    if (isIndefiniteSnooze(until)) return "Until you wake it"
    val wake = Instant.ofEpochMilli(until).atZone(zone)
    return "Until ${dayWord(wake, Instant.ofEpochMilli(now).atZone(zone).toLocalDate())}, ${Formats.clock.format(wake)}"
}

private fun dayWord(wake: ZonedDateTime, today: LocalDate): String =
    when (val days = ChronoUnit.DAYS.between(today, wake.toLocalDate())) {
        0L -> "today"
        1L -> "tomorrow"
        else -> if (days in 2..6) Formats.weekday.format(wake) else Formats.monthDay.format(wake)
    }
