package dev.terncode.feature.inbox

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** The phone's own pickers, one after the other. */
fun pickMoment(context: Context, from: Long, done: (Long) -> Unit) {
    val zone = ZoneId.systemDefault()
    val start = Instant.ofEpochMilli(from).atZone(zone).plusHours(1).withMinute(0)
    DatePickerDialog(context, { _, year, month, day ->
        TimePickerDialog(context, { _, hour, minute ->
            val at = LocalDateTime.of(year, month + 1, day, hour, minute).atZone(zone)
            // An hour that comes twice when the clock goes back: its second one, once the first has passed (T3 #58981).
            done((if (at.toInstant().toEpochMilli() <= System.currentTimeMillis()) at.withLaterOffsetAtOverlap() else at).toInstant().toEpochMilli())
        }, start.hour, start.minute, DateFormat.is24HourFormat(context)).show()
    }, start.year, start.monthValue - 1, start.dayOfMonth).apply { datePicker.minDate = from }.show()
}
