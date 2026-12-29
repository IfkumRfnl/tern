package dev.terncode.account

import dev.terncode.account.rules.world
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.fake.Answer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A machine that says no, or not yet, is not asked at the pace of a connection. */
class PauseTest {
    @Test
    fun `an approval that is waited for is asked about after 5, 10, 20 and then 30 seconds, and at once when the user asks`() = world {
        val account = signIn(start())
        val one = one(account)
        val inner = machine.handler
        machine.handler = { r -> if (r.path == "/oauth/token") Answer(403, """{"code":"connect_approval_pending"}""") else inner(r) }
        for (wait in listOf(5_000, 10_000, 20_000, 30_000, 30_000)) {
            val before = count.connect
            repeat(5) { assertTrue(assertThrows(ConnectFailure::class.java) { account.machineToken(one) }.isApprovalPending) }
            assertEquals(1, count.connect - before)
            millis += wait - 1L
            assertThrows(ConnectFailure::class.java) { account.machineToken(one) }
            assertEquals(1, count.connect - before, "before $wait")
            millis += 1
        }
        assertThrows(ConnectFailure::class.java) { account.machineToken(one) }
        machine.handler = inner
        assertThrows(ConnectFailure::class.java) { account.machineToken(one) }
        account.insist(one.id)
        account.machineToken(one)
    }

    @Test
    fun `one who does not want it any more is let go, and what was asked serves the next`() = world {
        val account = signIn(start())
        val one = one(account)
        val inner = machine.handler
        val gate = java.util.concurrent.CountDownLatch(1)
        machine.handler = { r -> if (r.path == "/oauth/token") gate.await(); inner(r) }
        val first = java.util.concurrent.CompletableFuture.supplyAsync { account.machineToken(one) }
        val end = System.currentTimeMillis() + 10_000
        while (machine.count("/oauth/token") == 0 && count.connect == 0) check(System.currentTimeMillis() < end) { "never asked" }
        assertEquals("cancelled", assertThrows(ConnectFailure::class.java) { account.machineToken(one) { true } }.code)
        gate.countDown()
        assertEquals(first.get(10, java.util.concurrent.TimeUnit.SECONDS).token, account.machineToken(one).token)
        assertEquals(1, count.connect)
    }
}
