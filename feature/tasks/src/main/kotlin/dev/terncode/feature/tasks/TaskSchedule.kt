package dev.terncode.feature.tasks

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.at
import dev.terncode.calls.words
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

private val Kinds = listOf(Segment("At a time"), Segment("Every"), Segment("Once"), Segment("Webhook"))
private val Ops = listOf("equals" to "is", "notEquals" to "is not", "startsWith" to "starts with", "in" to "is one of", "exists" to "is there")

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.schedule(theme: Theme, d: TaskDraft, zone: ZoneId, context: Context, overlays: Overlays, kept: MutableMap<Int, Schedule>, set: (Schedule) -> Unit) {
    val s = d.schedule
    item("when") {
        SectionHeader(theme, "When", place = HeaderPlace.Group)
        val at = when (s) {
            is Schedule.Daily -> 0
            is Schedule.Every -> 1
            is Schedule.Once -> 2
            is Schedule.Webhook -> 3
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Segmented(theme, Kinds, at, "When") {
                if (it != at) {
                    kept[at] = s
                    set(kept[it] ?: when (it) {
                        0 -> Schedule.Daily()
                        1 -> Schedule.Every()
                        2 -> Schedule.Once(nextHour(Instant.now(), ZoneId.systemDefault()))
                        else -> Schedule.Webhook()
                    })
                }
            }
        }
    }
    when (s) {
        is Schedule.Daily -> item("daily") {
            CardGroup(theme, Modifier.padding(top = 10.dp)) {
                ListRow(theme, "Time", sub = zone.id, onClick = { pickTime(context, runCatching { LocalTime.parse(s.time) }.getOrDefault(LocalTime.of(9, 0))) { set(s.copy(time = "%02d:%02d".format(it.hour, it.minute))) } }) { OpensEnd(theme, s.time) }
            }
            FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
                for (day in listOf(1, 2, 3, 4, 5, 6, 0)) {
                    val on = s.days.isEmpty() || day in s.days
                    Chip(theme, DAYS[day].take(2), tone = if (on) ChipTone.Accent else ChipTone.Plain) {
                        val all = s.days.ifEmpty { (0..6).toSet() }
                        val next = if (day in all) all - day else all + day
                        if (next.isNotEmpty()) set(s.copy(days = if (next.size == 7) emptySet() else next))
                    }
                }
            }
        }
        is Schedule.Every -> item("every") {
            CardGroup(theme, Modifier.padding(top = 10.dp)) {
                ListRow(theme, "Minutes between runs", onClick = { overlays.ask("Minutes between runs", "Minutes", "Use", s.minutes.toString()) { t -> t.toLongOrNull()?.takeIf { it in 1..525_600 }?.let { set(Schedule.Every(it)) } ?: overlays.toast("A number from 1 on") } }) { OpensEnd(theme, s.words(zone)) }
            }
        }
        is Schedule.Once -> item("once") {
            val t = s.at.atZone(ZoneId.systemDefault())
            CardGroup(theme, Modifier.padding(top = 10.dp)) {
                ListRow(theme, "Day", onClick = { pickDay(context, t.toLocalDate()) { set(Schedule.Once(ZonedDateTime.of(it, t.toLocalTime(), t.zone).toInstant())) } }) { OpensEnd(theme, whenWords(s.at, t.zone).substringBeforeLast(' ')) }
                ListRow(theme, "Time", Modifier.divider(theme, 16.dp), sub = "Of this phone", onClick = { pickTime(context, t.toLocalTime()) { set(Schedule.Once(ZonedDateTime.of(t.toLocalDate(), it, t.zone).toInstant())) } }) { OpensEnd(theme, "%02d:%02d".format(t.hour, t.minute)) }
            }
        }
        is Schedule.Webhook -> webhook(theme, s, overlays, set)
    }
}

private fun LazyListScope.webhook(theme: Theme, s: Schedule.Webhook, overlays: Overlays, set: (Schedule) -> Unit) {
    item("hook") {
        PageWords(theme, "The task gets an address when it is saved; each request to it is a run. The prompt can hold {{body.path}}, {{headers.name}}, {{query.name}}, {{body}} or {{request}}.")
        CardGroup(theme) {
            s.filters.forEachIndexed { i, f ->
                ListRow(theme, f.path, if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, sub = "${Ops.firstOrNull { it.first == f.op }?.second ?: f.op} ${if (f.op == "exists") "" else f.value}".trim(), onClick = { filter(overlays, f) { new -> set(s.copy(filters = s.filters.toMutableList().also { it[i] = new })) } }) {
                    IconButton(theme, Icons.Close, "Remove the filter") { set(s.copy(filters = s.filters.filterIndexed { n, _ -> n != i })) }
                }
            }
            if (s.filters.size < 16) ListRow(theme, "Add a filter", if (s.filters.isEmpty()) Modifier else Modifier.divider(theme, 48.dp), Icons.Plus, "Only requests that pass run", { filter(overlays, Filter("body.", "equals", "")) { set(s.copy(filters = s.filters + it)) } })
        }
    }
    item("hookmore") {
        CardGroup(theme, Modifier.padding(top = 14.dp)) {
            ListRow(theme, "Skip old requests", sub = "Minutes they may have waited", onClick = { overlays.ask("Skip requests older than", "Minutes", "Use", s.maxAge?.toString().orEmpty(), mayBeEmpty = true) { t -> set(s.copy(maxAge = t.toIntOrNull()?.coerceIn(1, 1440))) } }) { OpensEnd(theme, s.maxAge?.let { "$it min" } ?: "Run all") }
            ListRow(theme, "Run the same only once", Modifier.divider(theme, 16.dp), sub = "A key such as {{headers.x-delivery}}", onClick = { overlays.ask("Key of a request", "{{headers.x-delivery}}", "Use", s.replayKey, mayBeEmpty = true) { set(s.copy(replayKey = it)) } }) { OpensEnd(theme, s.replayKey.ifEmpty { "Off" }) }
            ListRow(theme, "Join what comes together", Modifier.divider(theme, 16.dp), sub = "Requests with the same key are one run", onClick = { overlays.ask("Key to join by", "{{body.id}}", "Use", s.coalesceKey, mayBeEmpty = true) { set(s.copy(coalesceKey = it)) } }) { OpensEnd(theme, s.coalesceKey.ifEmpty { "Off" }) }
            if (s.coalesceKey.isNotEmpty()) ListRow(theme, "Within", Modifier.divider(theme, 16.dp), onClick = { overlays.ask("Seconds to wait for more", "10 to 3600", "Use", (s.window ?: 120).toString()) { t -> set(s.copy(window = t.toIntOrNull()?.coerceIn(10, 3600))) } }) { OpensEnd(theme, "${s.window ?: 120} s") }
        }
    }
}

private fun filter(overlays: Overlays, f: Filter, done: (Filter) -> Unit) {
    overlays.ask("Filter", "Such as body.action", "Next", f.path) { path ->
        overlays.choose(path, Ops.map { Choice(it.first, it.second, selected = it.first == f.op) }) { op ->
            if (op == "exists") done(Filter(path, op, "")) else overlays.ask(path, if (op == "in") "Values, with commas between" else "Value", "Use", f.value, mayBeEmpty = op != "in") { done(Filter(path, op, it)) }
        }
    }
}

private fun pickTime(context: Context, at: LocalTime, done: (LocalTime) -> Unit) =
    TimePickerDialog(context, { _, h, m -> done(LocalTime.of(h, m)) }, at.hour, at.minute, DateFormat.is24HourFormat(context)).show()

private fun pickDay(context: Context, at: LocalDate, done: (LocalDate) -> Unit) =
    DatePickerDialog(context, { _, y, m, d -> done(LocalDate.of(y, m + 1, d)) }, at.year, at.monthValue - 1, at.dayOfMonth).show()
