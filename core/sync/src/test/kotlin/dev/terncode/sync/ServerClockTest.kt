package dev.terncode.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ServerClockTest {
    /** A machine whose clock runs ahead shows a run just started as just started, not as minutes old (T3 `recordServerClock`). */
    @Test
    fun `the offset is the part of the skew outside the round trip, and gone when the machine does not say`() {
        ServerClock.record("ahead", serverMs = 200_000, askedMs = 1_000, receivedMs = 1_400)
        assertEquals(198_600L, ServerClock.offset("ahead"))
        assertEquals(1_400L, ServerClock.toPhone("ahead", 200_000))
        ServerClock.record("same", serverMs = 1_200, askedMs = 1_000, receivedMs = 1_400)
        assertEquals(0L, ServerClock.offset("same"), "within the round trip the clocks agree")
        ServerClock.record("behind", serverMs = 500, askedMs = 1_000, receivedMs = 1_400)
        assertEquals(-500L, ServerClock.offset("behind"))
        ServerClock.record("ahead", serverMs = null, askedMs = 0, receivedMs = 0)
        assertEquals(0L, ServerClock.offset("ahead"))
        assertEquals(0L, ServerClock.toPhone("behind", 0), "no time stays no time")
    }
}
