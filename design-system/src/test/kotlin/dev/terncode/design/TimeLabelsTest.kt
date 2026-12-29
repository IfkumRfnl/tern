package dev.terncode.design

import dev.terncode.design.tokens.ClockStyle
import dev.terncode.design.tokens.ago
import dev.terncode.design.tokens.localDateTime
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TimeLabelsTest {
    @Test
    fun `past events use elapsed time and scheduled events use the local calendar day`() {
        val now = Instant.parse("2026-12-01T12:00:00Z")
        assertEquals(listOf("now", "5m", "3h", "2d", "Jan 1, 2026"), listOf("2026-12-01T11:59:40Z", "2026-12-01T11:55:00Z", "2026-12-01T09:00:00Z", "2026-11-29T12:00:00Z", "2026-01-01T00:00:00Z").map { ago(it, now, ZoneId.of("UTC")) })
        val clock = ClockStyle.format.format(LocalTime.of(1, 30))
        assertEquals("Jan 1, 2027 at $clock", localDateTime("2026-12-31T21:30:00Z", ZoneId.of("+04:00")))
        assertNull(localDateTime("unknown"))
    }
}
