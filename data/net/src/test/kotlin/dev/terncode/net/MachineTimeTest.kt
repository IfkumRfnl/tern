package dev.terncode.net

import java.time.Instant
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What the machine's clock is taken for: never later than it is (docs/decisions/011.1). Nothing is sent anywhere here. */
class MachineTimeTest {
    private var nanos = 5_000_000_000L
    private val time = MachineTime { nanos }
    private val date = "Sat, 20 Jun 2026 10:00:00 GMT"
    private val millis = Instant.parse("2026-06-20T10:00:00Z").toEpochMilli()

    @Test
    fun `it is not known before an answer, and not from one without a date`() {
        assertNull(time.millis())
        for (bad in listOf(null, "", "now", "2026-06-20T10:00:00Z")) time.learn("http://127.0.0.1:9/".toHttpUrl(), bad)
        assertNull(time.millis())
    }

    @Test
    fun `it goes on by the clock of the process`() {
        time.learn("http://127.0.0.1:9/".toHttpUrl(), date)
        assertEquals(millis, time.millis())
        nanos += 61_500_000_000L
        assertEquals(millis + 61_500, time.millis())
    }

    @Test
    fun `where something between may have written it, as much is taken off as a proof may be wrong`() {
        for (address in listOf("http://192.168.1.2/", "http://100.64.1.2/", "https://desk.example.com/", "https://x.ts.net/")) {
            time.learn(address.toHttpUrl(), date)
            assertTrue(time.millis()!! <= millis - 300_000, address)
        }
    }

    @Test
    fun `a proof that was taken says it as loosely, and nothing more exact is lost for it`() {
        time.tookProof(millis / 1_000)
        assertEquals(millis - 330_000, time.millis())
        time.learn("http://127.0.0.1:9/".toHttpUrl(), date)
        time.tookProof(millis / 1_000)
        assertEquals(millis, time.millis())
    }

    @Test
    fun `the last answer counts, also when it is earlier`() {
        time.learn("http://127.0.0.1:9/".toHttpUrl(), date)
        nanos += 1_000_000_000L
        time.learn("http://127.0.0.1:9/".toHttpUrl(), "Sat, 20 Jun 2026 09:00:00 GMT")
        assertEquals(millis - 3_600_000, time.millis())
    }
}
