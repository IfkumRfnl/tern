package dev.terncode.design.tokens

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Short elapsed time for a past event, then the date after a month. */
fun ago(iso: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val at = runCatching { Instant.parse(iso) }.getOrNull() ?: return ""
    val d = Duration.between(at, now)
    return when {
        d.toMinutes() < 1 -> "now"
        d.toHours() < 1 -> "${d.toMinutes()}m"
        d.toDays() < 1 -> "${d.toHours()}h"
        d.toDays() < 30 -> "${d.toDays()}d"
        else -> DATE.format(at.atZone(zone))
    }
}

private val DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)

/** An absolute time for an upcoming event. A relative age would show every future time as "now". */
fun localDateTime(iso: String, zone: ZoneId = ZoneId.systemDefault()): String? {
    val at = runCatching { Instant.parse(iso).atZone(zone) }.getOrNull() ?: return null
    return "${DATE.format(at)} at ${ClockStyle.format.format(at)}"
}
