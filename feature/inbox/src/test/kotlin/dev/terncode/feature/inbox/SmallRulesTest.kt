package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.SnoozePreset
import dev.terncode.feature.inbox.model.ago
import dev.terncode.feature.inbox.model.elapsed
import dev.terncode.feature.inbox.model.snoozeLine
import dev.terncode.feature.inbox.row.SwipeRules
import dev.terncode.feature.inbox.row.TickListener
import dev.terncode.feature.inbox.row.Ticker
import dev.terncode.feature.inbox.row.speak
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class TimesTest {
    /** T3 #58011: "Mon" on a Monday could be today. */
    @Test
    fun `a snooze a week away has its date, and two of the same minute are one`() {
        val utc = ZoneId.of("UTC")
        val monday = java.time.Instant.parse("2026-12-14T08:00:00Z").toEpochMilli()
        val hour = dev.terncode.feature.inbox.model.SnoozeRule(60, "", "")
        val rules = listOf(hour.copy(day = "monday", time = "09:00"), hour, hour.copy(day = "today", time = "09:00"))
        val all = dev.terncode.feature.inbox.model.snoozeChoices(rules, monday, utc)
        assertEquals(listOf("In 1 hour", "Monday, 09:00"), all.map { it.label })
        assertTrue(all[1].wake!!.startsWith("Dec 21 "))
    }

    private val zone = ZoneId.of("Europe/Berlin")

    private fun at(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `running time as in the prototype`() {
        assertEquals("0s", elapsed(-5))
        assertEquals("59s", elapsed(59_999))
        assertEquals("1m 00s", elapsed(60_000))
        assertEquals("59m 59s", elapsed(3_599_999))
        assertEquals("1h 00m", elapsed(3_600_000))
    }

    @Test
    fun `age as in the prototype`() {
        assertEquals("now", ago(-5))
        assertEquals("now", ago(59_999))
        assertEquals("1m", ago(60_000))
        assertEquals("1h", ago(3_600_000))
        assertEquals("23h", ago(86_399_999))
        assertEquals("1d", ago(86_400_000))
        assertEquals("1mo", ago(30L * 86_400_000))
    }

    @Test
    fun `a label is told to change exactly when it does`() {
        for (age in longArrayOf(0, 1, 59_999, 60_000, 3_599_999, 3_600_000, 86_399_999, 86_400_000, 50L * 86_400_000)) {
            val now = 1_000_000_000_000L
            val next = Ticker.nextAgo(now - age, now)
            assertTrue(next > now)
            assertEquals(ago(age), ago(next - 1 - (now - age)), "until $age")
        }
        assertEquals(5000, Ticker.nextSecond(4001))
        assertEquals(6000, Ticker.nextSecond(5000))
    }

    @Test
    fun `the clock sleeps until the first label changes`() {
        class L(val due: Long) : TickListener {
            override fun nextChange(now: Long) = due
            override fun onTick(now: Long) = Unit
        }
        assertEquals(70, Ticker.dueAt(listOf(L(900), L(70), L(Long.MAX_VALUE)), 1))
    }

    @Test
    fun `the four times of the snooze menu`() {
        val monday = at(30, 10) // a Monday
        assertEquals(at(30, 12), SnoozePreset.TwoHours.at(monday, zone))
        assertEquals(at(30, 19), SnoozePreset.Evening.at(monday, zone))
        assertEquals(at(30, 9), SnoozePreset.Tomorrow.at(at(29, 23), zone))
        assertEquals(at(30, 9), SnoozePreset.Monday.at(at(29, 23), zone))
        // Not the Monday that is today.
        assertEquals(ZonedDateTime.of(2026, 12, 7, 9, 0, 0, 0, zone).toInstant().toEpochMilli(), SnoozePreset.Monday.at(monday, zone))
        // An evening that has passed is tomorrow's.
        assertEquals(at(30, 19), SnoozePreset.Evening.at(at(29, 20), zone))
    }

    @Test
    fun `a night with a clock change is still nine in the morning`() {
        val before = ZonedDateTime.of(2026, 10, 24, 22, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(ZonedDateTime.of(2026, 10, 25, 9, 0, 0, 0, zone).toInstant().toEpochMilli(), SnoozePreset.Tomorrow.at(before, zone))
    }

    @Test
    fun `the second line of a snoozed row`() {
        assertEquals("Until tomorrow, 9:00 AM", snoozeLine(at(30, 9), at(29, 12), zone))
        assertEquals("Until today, 7:00 PM", snoozeLine(at(29, 19), at(29, 12), zone))
        assertEquals("Until Thursday, 9:00 AM", snoozeLine(at(26, 9), at(23, 12), zone))
        assertEquals("Until Nov 30, 9:00 AM", snoozeLine(at(30, 9), at(20, 12), zone))
    }
}

class SwipeRulesTest {
    @Test
    fun `sideways is a swipe, up and down is not`() {
        assertEquals(SwipeRules.Start.Undecided, SwipeRules.start(9f, 3f))
        assertEquals(SwipeRules.Start.Swipe, SwipeRules.start(-11f, 3f))
        assertEquals(SwipeRules.Start.NotMine, SwipeRules.start(8f, 12f))
        assertEquals(SwipeRules.Start.Swipe, SwipeRules.start(14f, 12f))
    }

    @Test
    fun `it stays open past 42 percent of its buttons, and a full swipe is T3's`() {
        val two = SwipeRules.buttons(2)
        assertFalse(SwipeRules.staysOpen(-48f, 0f, two, wasOpen = false))
        assertTrue(SwipeRules.staysOpen(-49f, 0f, two, wasOpen = false))
        // A flick counts with 5 % of its speed, either way.
        assertTrue(SwipeRules.staysOpen(-20f, -1000f, two, wasOpen = false))
        assertFalse(SwipeRules.staysOpen(-100f, 1000f, two, wasOpen = true))
        assertTrue(SwipeRules.staysOpen(-100f, 0f, two, wasOpen = true))
        // 411 dp wide: 58 % of 379 dp; a narrow list: the buttons and 44 dp.
        assertEquals(219.82f, SwipeRules.fullSwipe(two, 411f), 0.01f)
        assertEquals(160f, SwipeRules.fullSwipe(two, 200f), 0.01f)
    }
}

class SpeechTest {
    private val now = 10_000_000L

    @Test
    fun `everything the row shows, in words`() {
        val row = testRow("a", Bucket.NeedsYou, now - 120_000, "Fix it", request = RowRequest("r", RequestKind.Command, "ls"), line = RowLine(LineKind.Code, "ls"))
        assertEquals("Fix it. Asks to run: ls. 2 minutes ago. harbor-api on Studio", speak(row, "Studio", now))
        assertEquals("Fix it. Asks to run: ls. 2 minutes ago. harbor-api", speak(row, null, now))
    }

    @Test
    fun `numbers and states`() {
        val edits = testRow("a", Bucket.NeedsYou, now, "T", line = RowLine(LineKind.Edits, "", 1, 4, 2))
        assertTrue("Wants to edit 1 file, 4 added, 2 removed. now" in speak(edits, null, now))
        assertTrue("Working for 1 minute" in speak(testRow("w", Bucket.Working, now - 60_000), null, now))
        assertTrue("pinned" in speak(testRow("p", pinned = true), null, now))
        assertTrue("Asks: Why?" in speak(testRow("q", line = RowLine(LineKind.Question, "Why?")), null, now))
    }
}
