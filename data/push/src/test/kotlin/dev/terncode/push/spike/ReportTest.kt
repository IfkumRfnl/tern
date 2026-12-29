package dev.terncode.push.spike

import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Synthetic nights with a known truth; the phone's clock runs [OFFSET] ms ahead of the PC's. */
class ReportTest {
    @TempDir lateinit var dir: Path

    private val start = 1_790_000_000_000
    private val end = start + 10 * HOUR

    private fun night(clockDrift: Long = 0) {
        dir.resolve("clock.jsonl").writeText(
            """{"pc":$start,"offset":$OFFSET,"within":20}""" + "\n" + """{"pc":$end,"offset":${OFFSET + clockDrift},"within":30}""" + "\n",
        )
    }

    private fun sent(part: Part, i: Int, at: Long, status: Int = 200, result: Boolean = true) {
        val log = RunLog(dir.resolve("sends.jsonl"))
        log.add(SendRecord.Try(part.id, i, "${part.id}-$i", at, 512))
        if (result) log.add(SendRecord.Result(part.id, i, status, 150))
    }

    private fun arrived(
        part: Part, i: Int, sentAt: Long, latency: Long, deep: Boolean = false, interactive: Boolean = false,
        boot: Int = 7, opened: Boolean = false, offset: Long = OFFSET, result: String = "accepted",
    ) {
        val wall = sentAt + latency + offset
        dir.resolve("arrivals.jsonl").appendTextOrCreate(
            """{"spike":"S5","kind":"push","key":"${part.id}-$i","at":$sentAt,"wall":$wall,"elapsed":${wall - start},"boot":$boot,""" +
                """"result":"$result","bytes":512,"decryptUs":3000,"deep":$deep,"interactive":$interactive,"openedThisBoot":$opened,"net":"cellular"}""" + "\n",
        )
    }

    private fun Path.appendTextOrCreate(text: String) = toFile().appendText(text)

    private fun history(vararg lines: String) =
        dir.resolve("doze.txt").writeText("# pc=$end\n" + lines.joinToString("\n") { "    $it" } + "\n")

    private fun row(part: String) = Report.of(dir).rows.first { it.name == part }

    @Test fun `latency is corrected by the clock offset`() {
        night()
        for (i in 0 until 40) { sent(Part.IDLE, i, start + i * 60_000L); arrived(Part.IDLE, i, start + i * 60_000L, 1000L + i) }
        val idle = row("idle")
        assertEquals(40, idle.counted)
        assertEquals(1019, idle.p50)
        assertEquals(1039, idle.max)
        assertEquals(Verdict.MET, idle.verdict)
    }

    @Test fun `a drifting clock is interpolated between the two measurements`() {
        night(clockDrift = 2000)
        for (i in 0 until 40) {
            val at = start + i * HOUR / 4
            sent(Part.IDLE, i, at)
            arrived(Part.IDLE, i, at, 100, offset = OFFSET + 2000 * (at - start) / (10 * HOUR))
        }
        assertTrue(row("idle").max!! in 95..105, "${row("idle").max}")
    }

    @Test fun `before the first and after the last measurement the nearest one holds`() {
        val clock = Clock(listOf(ClockSample(1000, 50, 0), ClockSample(2000, 70, 0)))
        assertEquals(listOf(450L, 1000L, 1500L, 2000L, 9000L), listOf(500L, 1050L, 1560L, 2070L, 9070L).map(clock::toPc))
    }

    @Test fun `one slow push out of forty misses the idle target`() {
        night()
        for (i in 0 until 40) { sent(Part.IDLE, i, start + i * 60_000L); arrived(Part.IDLE, i, start + i * 60_000L, if (i == 9) 5001 else 900) }
        assertEquals(Verdict.MISSED, row("idle").verdict)
    }

    @Test fun `a missing push is a miss, a failed or skipped send is not`() {
        night()
        for (i in 0 until 34) { sent(Part.IDLE, i, start + i * 60_000L); arrived(Part.IDLE, i, start + i * 60_000L, 900) }
        sent(Part.IDLE, 34, start + HOUR, status = 429)
        RunLog(dir.resolve("sends.jsonl")).add(SendRecord.Skip("idle", 35, "pc-was-not-running"))
        assertEquals(Verdict.MET, row("idle").verdict)
        assertEquals(1, row("idle").failed)
        assertEquals(1, row("idle").skipped)
        sent(Part.IDLE, 36, start + 2 * HOUR)
        assertEquals(Verdict.MISSED, row("idle").verdict)
        assertEquals(1, row("idle").missing)
    }

    @Test fun `a send with unknown outcome counts only if it arrived`() {
        night()
        sent(Part.IDLE, 0, start, result = false)
        sent(Part.IDLE, 1, start + 1000, result = false)
        arrived(Part.IDLE, 1, start + 1000, 500)
        assertEquals(1, row("idle").counted)
        assertEquals(0, row("idle").missing)
    }

    @Test fun `too few pushes give no verdict`() {
        night()
        for (i in 0 until 29) { sent(Part.IDLE, i, start + i * 60_000L); arrived(Part.IDLE, i, start + i * 60_000L, 900) }
        assertEquals(Verdict.NOT_ENOUGH, row("idle").verdict)
    }

    @Test fun `screen on or dozing does not count as idle`() {
        night()
        history("normal: -11h0m0s0ms", "deep-idle: -5h0m0s0ms")
        for (i in 0 until 40) { sent(Part.IDLE, i, start + i * 60_000L); arrived(Part.IDLE, i, start + i * 60_000L, 900, interactive = i < 5) }
        sent(Part.IDLE, 41, start + 6 * HOUR)
        arrived(Part.IDLE, 41, start + 6 * HOUR, 60_000)
        assertEquals(35, row("idle").counted)
        assertEquals(6, row("idle").otherState)
        assertEquals(Verdict.MET, row("idle").verdict)
    }

    /** A push that waits for a maintenance window arrives when the phone says it is not dozing. It still counts. */
    @Test fun `dozing is judged by the state when the push was sent`() {
        night()
        history("normal: -10h30m0s0ms", "deep-idle: -9h0m0s0ms", "deep-maint: -2h0m0s0ms", "deep-idle: -1h55m0s0ms (x)")
        for (i in 0 until 20) { val at = start + 2 * HOUR + i * 600_000L; sent(Part.DOZE, i, at); arrived(Part.DOZE, i, at, 2000, deep = true) }
        val late = end - 2 * HOUR - 600_000
        sent(Part.DOZE, 30, late)
        arrived(Part.DOZE, 30, late, 600_000, deep = false)
        val doze = row("doze")
        assertEquals(21, doze.counted)
        assertEquals(600_000, doze.max)
        assertEquals(Verdict.MET, doze.verdict, "20 of 21 within 30 s is 95.2%, all within 15 minutes")
        sent(Part.DOZE, 31, start + 10_000)
        arrived(Part.DOZE, 31, start + 10_000, 500)
        assertEquals(21, row("doze").counted, "sent before the phone dozed")
        assertEquals(1, row("doze").otherState)
    }

    @Test fun `later than 15 minutes misses the doze target`() {
        night()
        history("deep-idle: -10h0m0s0ms")
        for (i in 0 until 30) { val at = start + i * 600_000L; sent(Part.DOZE, i, at); arrived(Part.DOZE, i, at, if (i == 3) 900_001 else 2000, deep = true) }
        assertEquals(Verdict.MISSED, row("doze").verdict)
    }

    @Test fun `without a history the phone's own word is used and a missing push counts`() {
        night()
        for (i in 0 until 25) { val at = start + i * 600_000L; sent(Part.DOZE, i, at); arrived(Part.DOZE, i, at, 2000, deep = i != 4) }
        sent(Part.DOZE, 26, start + 8 * HOUR)
        val doze = row("doze")
        assertEquals(24, doze.counted)
        assertEquals(1, doze.otherState)
        assertEquals(1, doze.missing)
        assertTrue(Report.of(dir).markdown().contains("no doze history"))
    }

    @Test fun `a push sent just before collecting is still open`() {
        night()
        for (i in 0 until 40) { sent(Part.IDLE, i, start + i * 60_000L); arrived(Part.IDLE, i, start + i * 60_000L, 900) }
        sent(Part.IDLE, 50, end - 60_000)
        assertEquals(1, row("idle").open)
        assertEquals(Verdict.NOT_ENOUGH, row("idle").verdict)
    }

    @Test fun `after reboot every push must arrive before the app is opened`() {
        night()
        for (i in 0 until 3) { sent(Part.REBOOT_LOCKED, i, end - 2 * HOUR); arrived(Part.REBOOT_LOCKED, i, end - 2 * HOUR, 95_000, boot = 8) }
        for (i in 0 until 3) { sent(Part.REBOOT_UNLOCKED, i, end - HOUR); arrived(Part.REBOOT_UNLOCKED, i, end - HOUR, 1500, boot = 8) }
        assertEquals(Verdict.MET, row("reboot").verdict)
        RunLog(dir.resolve("sends.jsonl")).add(SendRecord.Start("reboot-unlocked", end - 2 * HOUR + 90_000))
        assertTrue(Report.of(dir).markdown().contains("5000 to 5000 ms after unlocking"))
        sent(Part.REBOOT_UNLOCKED, 4, end - HOUR)
        assertEquals(Verdict.MISSED, row("reboot").verdict)
    }

    @Test fun `a reboot test with the app opened does not count`() {
        night()
        for (i in 0 until 3) { sent(Part.REBOOT_LOCKED, i, end - 2 * HOUR); arrived(Part.REBOOT_LOCKED, i, end - 2 * HOUR, 9000, opened = true) }
        assertEquals(Verdict.NOT_ENOUGH, row("reboot").verdict)
    }

    @Test fun `duplicates are counted once, refused ones are reported, junk lines are survived`() {
        night()
        sent(Part.IDLE, 0, start)
        arrived(Part.IDLE, 0, start, 900)
        arrived(Part.IDLE, 0, start, 60_000, result = "duplicate")
        dir.resolve("arrivals.jsonl").appendText("""{"spike":"S5","kind":"push","result":"refused","reason":"TAG","wall":1,"elapsed":1,"boot":7}""" + "\n{\"torn\n")
        val report = Report.of(dir)
        assertEquals(900, report.rows.first { it.name == "idle" }.max)
        assertTrue(report.markdown().contains("1 duplicate") && report.markdown().contains("TAG: 1"))
    }

    @Test fun `no clock measurement, no verdict`() {
        sent(Part.IDLE, 0, start)
        arrived(Part.IDLE, 0, start, 900)
        val report = Report.of(dir)
        assertTrue(report.rows.all { it.verdict == Verdict.NOT_ENOUGH })
        assertTrue(report.markdown().contains("clock offset was never measured"))
    }

    @Test fun `an arrival before its sending is pointed out`() {
        night()
        sent(Part.IDLE, 0, start)
        arrived(Part.IDLE, 0, start, -500)
        assertTrue(Report.of(dir).markdown().contains("before it was sent"))
    }

    @Test fun `a clock that jumps during a boot is pointed out`() {
        night()
        for (i in 0 until 3) { sent(Part.IDLE, i, start + i * 1000L); arrived(Part.IDLE, i, start + i * 1000L, 900) }
        assertFalse(Report.of(dir).markdown().contains("jumped"))
        val wall = start + OFFSET + 9000
        dir.resolve("arrivals.jsonl").appendText(
            """{"spike":"S5","kind":"push","key":"z","at":1,"wall":$wall,"elapsed":${wall - start - 3000},"boot":7,"result":"accepted"}""" + "\n",
        )
        assertTrue(Report.of(dir).markdown().contains("jumped by 3000 ms"))
    }

    @Test fun `durations in the history`() {
        assertEquals(0, DozeHistory.duration("0"))
        assertEquals(24_532, DozeHistory.duration("-24s532ms"))
        assertEquals(((1 * 24 + 2) * 60 + 3) * 60_000L + 4_005, DozeHistory.duration("-1d2h3m4s5ms"))
        assertEquals(null, DozeHistory.duration("soon"))
    }

    @Test fun `an empty folder gives the empty table`() {
        val text = Report.of(dir).markdown()
        assertTrue(text.contains("| idle |") && text.contains("| doze |") && text.contains("| reboot |"))
    }

    private companion object {
        const val OFFSET = 123_456L
        const val HOUR = 3_600_000L
    }
}
