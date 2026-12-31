// Cases of T3 Code packages/client-runtime/stories/Authorization.story.ts (T3 Connect outage) at d162d2b47b (MIT, see NOTICE).
package dev.terncode.account.rules

import dev.terncode.account.T3Account
import dev.terncode.connect.fake.Answer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T3 Connect is out: a machine that this phone was let into gives the next token itself. */
class OutageTest {
    private val down = Answer(503, "{}")

    /** Signed in, with a token of [World.machine] whose hour is over. */
    private fun World.wasIn(): Pair<T3Account, String> {
        machine.renewsConnect = { live -> clerk.sessionOf[live]?.takeIf { live in clerk.proofs && clerk.sessions[it] == "active" } }
        val account = signIn(start())
        val token = account.machineToken(one(account)).token.reveal()
        millis += 3_400_000
        return account to token
    }

    private fun World.asks() = machine.seen.filter { it.path == MACHINE_TOKEN }.map { it.form }

    @Test
    fun `a machine lets the phone in again while T3 Connect does not work`() = world {
        val (account, before) = wasIn()
        val known = one(account)
        assertEquals("sess_1", asks().single()["account_session"])
        relay.refuseConnect = down
        relay.refuseExchange = down
        machine.findsRelayOut = true
        val access = account.machineToken(known)
        assertNotEquals(before, access.token.reveal())
        assertEquals(before, asks().last()["subject_token"])
        // The token that acts for the account at T3 Connect is never shown to a machine.
        assertTrue(asks().mapNotNull { it["account_token"] }.let { it.isNotEmpty() && it.all(clerk.proofs::contains) })
        assertEquals(access.token, start().accounts.all().single().machineToken(known).token, "and it is kept")
        // Once more an hour later, from the one the machine gave.
        millis += 3_400_000
        assertNotEquals(access.token, account.machineToken(known).token)
        // T3 Connect is back, and is asked again.
        relay.refuseConnect = null
        relay.refuseExchange = null
        millis += 3_400_000
        val connects = count.connect
        account.machineToken(known)
        assertEquals(1, count.connect - connects)
        assertNull(asks().last()["account_token"])
    }

    @Test
    fun `one that hangs is not waited for`() = world {
        val (account, _) = wasIn()
        val known = one(account)
        machine.findsRelayOut = true
        val open = CountDownLatch(1)
        val inner = relay.handler
        relay.handler = { r ->
            open.await(20, TimeUnit.SECONDS)
            inner(r)
        }
        val from = System.nanoTime()
        account.machineToken(known)
        assertTrue(System.nanoTime() - from < 10_000_000_000)
        open.countDown()
    }

    @Test
    fun `a token the machine refused still renews, and one T3 Connect refused does not`() = world {
        val (account, before) = wasIn()
        val known = one(account)
        machine.findsRelayOut = true
        relay.refuseConnect = down
        account.forget(known.id, account.machineToken(known).token)
        val next = account.machineToken(known).token
        assertNotEquals(before, next.reveal())
        account.forget(known.id, next)
        relay.refuseConnect = Answer(403, """{"code":"environment_connect_not_authorized","reason":"environment_link_not_found"}""")
        failure { account.machineToken(known) }
        assertFalse(disk.of(account.id).keys.any { it.startsWith("machine:") })
        relay.refuseConnect = down
        millis += 60_000
        val asked = count.machineToken
        assertEquals(503, failure { account.machineToken(known) }.status)
        assertEquals(asked, count.machineToken, "an outage after a refusal brings nothing back")
    }

    @Test
    fun `without the machine's help the outage is what is told`() {
        for (what in listOf("machine reaches it", "older machine", "signed out elsewhere", "machine is what failed")) world {
            val (account, _) = wasIn()
            val known = one(account)
            machine.findsRelayOut = true
            relay.refuseConnect = down
            when (what) {
                "machine reaches it" -> machine.findsRelayOut = false
                "older machine" -> machine.renewsConnect = null
                "signed out elsewhere" -> clerk.sessions["sess_1"] = "removed"
                else -> relay.refuseConnect = Answer(502, """{"code":"environment_endpoint_unavailable"}""")
            }
            val asked = clerk.proofs.size
            failure(what) { account.machineToken(known) }
            assertTrue(disk.of(account.id).keys.any { it.startsWith("machine:") }, what)
            if (what != "machine reaches it") assertEquals(asked, clerk.proofs.size, what)
        }
    }
}
