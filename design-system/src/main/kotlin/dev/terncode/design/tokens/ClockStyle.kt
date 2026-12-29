package dev.terncode.design.tokens

import java.time.format.DateTimeFormatter
import java.util.Locale

/** The time of day as the phone shows it: 24 hours or AM and PM, by the phone's own setting. The app sets [is24]. */
object ClockStyle {
    @Volatile
    var is24 = false

    private val twelve: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val twentyFour: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm", Locale.US)

    /** `9:41 PM` or `21:41`. */
    val format: DateTimeFormatter get() = if (is24) twentyFour else twelve
}
