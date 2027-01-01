package dev.terncode.account.rules

import dev.terncode.account.MachineAccess
import dev.terncode.connect.RelayMachine
import dev.terncode.connect.Secret
import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import dev.terncode.connect.fake.FakeMachine
import dev.terncode.connect.fake.MiniServer
import dev.terncode.connect.fake.Seen
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0601 points 5 (where tokens may lie), 6, 8 and 12. */
class TokensTest {
    private val notThere = Answer(401, """{"_tag":"RelayAuthInvalidError","code":"auth_invalid","reason":"invalid_bearer"}""")

    @Test
    fun `calls at the same time share one session token, one relay token and one machine token`() {
        val gates = listOf(
            At({ clerk }) { it.endsWith(SESSION_TOKEN) }, At({ relay }) { it == EXCHANGE }, At({ relay }) { it.endsWith("/connect") }, At({ machine }) { it == MACHINE_TOKEN },
        )
        for ((i, gate) in gates.withIndex()) world {
            val text = "gate $i"
            val account = signIn(start())
            val one = one(account)
            millis += 120_000
            val tokens = count.sessionToken
            val results = Gate(gate.server(this)) { gate.path(it.path) }.run(*Array(8) { { account.machineToken(one) } })
            val access = results.map { it.getOrThrow() }
            assertEquals(1, access.map { it.token }.distinct().size, text)
            // reading: one exchange at the machine too, so that it does not list the phone eight times.
            assertEquals(listOf(1, 1, 1, 1), listOf(count.sessionToken - tokens, count.exchange, count.connect, count.machineToken), text)
        }
    }

    @Test
    fun `lists and two machines at the same time share one session token and one relay token`() = world {
        val account = signIn(start())
        val machines = account.machines()
        millis += 120_000
        val tokens = count.sessionToken
        val gate = Gate(clerk) { it.path.endsWith(SESSION_TOKEN) }
        val calls = List<() -> Any>(3) { { account.machines() } } + machines.map { { account.machineToken(it) } }
        gate.run(*calls.toTypedArray()).forEach { it.getOrThrow() }
        assertEquals(listOf(1, 1, 2), listOf(count.sessionToken - tokens, count.exchange, count.connect))
    }

    @Test
    fun `a relay token refused to several calls at once is renewed once`() = world {
        val account = signIn(start())
        val machines = account.machines()
        machines.forEach { account.forget(it.id, account.machineToken(it).token) }
        assertEquals(1, count.exchange)
        relay.forgetTokens()
        val gate = Gate(relay) { it.path.endsWith("/connect") }
        gate.run(*machines.map { { account.machineToken(it) } }.toTypedArray()).forEach { it.getOrThrow() }
        assertEquals(2, count.exchange)
    }

    @Test
    fun `the relay token lasts its half hour, and needs no session token while it does`() = world {
        val account = signIn(start())
        val machines = account.machines()
        account.machineToken(machines[0])
        val tokens = count.sessionToken
        millis += 1_700_000
        account.machineToken(machines[1])
        assertEquals(1 to tokens, count.exchange to count.sessionToken)
        millis += 96_000 // less than five seconds are left
        account.forget(machines[1].id, account.machineToken(machines[1]).token)
        account.machineToken(machines[1])
        assertEquals(2 to tokens + 1, count.exchange to count.sessionToken)
    }

    @Test
    fun `an expired session token is not used`() = world {
        val account = signIn(start())
        account.machines()
        millis += 61_000
        account.machines()
        val sent = relay.seen.filter { it.path == MACHINES }.map { it.header("authorization") }
        assertEquals(2, sent.distinct().size)
    }

    @Test
    fun `a refused session token is renewed once and never in a loop`() = world {
        val account = signIn(start())
        account.machines()
        // The relay does not take the old ones any more.
        val old = clerk.issued.map { "Bearer $it" }.toSet()
        val inner = relay.handler
        relay.handler = { r -> if (r.header("authorization") in old) notThere else inner(r) }
        assertEquals(2, account.machines().size)
        assertTrue(count.machines <= 3)
        // It takes none at all.
        relay.handler = { notThere }
        val before = listOf(count.machines, count.sessionToken, count.exchange)
        failure { account.machines() }
        assertTrue(count.machines - before[0] <= 2 && count.sessionToken - before[1] <= 2, "list")
        val known = count.sessionToken
        failure { account.machineToken(RelayMachine(machine.id, "x", "none", machine.origin.toHttpUrl())) }
        assertTrue(count.exchange - before[2] <= 2 && count.sessionToken - known <= 2, "exchange")
        assertEquals(0, count.connect)
        assertTrue(disk.of(account.id).containsKey("session"), "the relay does not sign anybody out")
        relay.handler = inner
        assertEquals(2, account.machines().size)
    }

    @Test
    fun `a refused relay token is renewed once and never in a loop`() = world {
        val account = signIn(start())
        val one = one(account)
        account.forget(one.id, account.machineToken(one).token)
        relay.refuseConnect = notThere
        val before = count.connect to count.exchange
        failure { account.machineToken(one) }
        assertTrue(count.connect - before.first <= 2 && count.exchange - before.second <= 1)
        relay.refuseConnect = null
        millis += 5_000 // not asked again at once (finding 5 of T-0601r)
        account.machineToken(one)
    }

    /** Each request on the way to a machine meets each trouble: asked once, the account stays, and it works afterwards. */
    @Test
    fun `nothing that may have taken effect is sent again by itself`() {
        val requests = listOf(At({ clerk }) { it.endsWith(SESSION_TOKEN) }, At({ relay }) { it == EXCHANGE }, At({ relay }) { it.endsWith("/connect") }, At({ machine }) { it == MACHINE_TOKEN }, At({ machine }) { it.startsWith("/.well-known") })
        val troubles = listOf<(Answer) -> Answer>({ it.lost() }, { Answer(502, "<html>") }, { Answer(503, "{}", mapOf("retry-after" to "0")) }, { Answer(429, "{}", mapOf("retry-after" to "30")) }, { Answer(401, "<html>") })
        for ((n, request) in requests.withIndex()) for ((i, trouble) in troubles.withIndex()) world {
            val text = "request $n, trouble $i"
            val account = signIn(start())
            clerk.rotating = false // a rotation that is lost with its answer is another matter
            val one = one(account)
            millis += 120_000
            val at = request.server(this)
            val asked = { at.seen.count { request.path(it.path) } }
            val before = asked()
            val fault = Fault(at, request.path, trouble)
            failure(text) { account.machineToken(one) }
            assertEquals(1, asked() - before, text)
            fault.restore()
            if (i == 3) {
                assertEquals("wait_first", failure(text) { account.machineToken(one) }.code, text)
                assertEquals(1, asked() - before, text)
                millis += 31_000
            }
            assertTrue(disk.of(account.id).containsKey("session"), "$text: the account stays")
            assertEquals(one.id, machineOf(account.machineToken(one)), text)
        }
    }

    private fun World.machineOf(access: MachineAccess) = servers.filterIsInstance<FakeMachine>().single { it.origin == access.base.toString().trimEnd('/') }.id

    @Test
    fun `a machine token is kept for its hour less five minutes, under its machine, also after a restart`() = world {
        val account = signIn(start())
        val (first, other) = account.machines()
        val began = millis
        val access = account.machineToken(first)
        assertEquals(began + 3_300_000, access.expiresAtMillis)
        assertEquals(listOf(access.token.reveal()), machine.issued.filter { it.startsWith("machine-token") })
        assertNotEquals(access.token, account.machineToken(other).token)
        assertEquals(setOf("machine:${machine.id}", "machine:${second.id}"), disk.of(account.id).keys.filter { it.startsWith("machine:") }.toSet())
        millis = began + 3_299_000
        assertNothingSent { assertEquals(access.token, account.machineToken(first).token) }
        assertNothingSent {
            val later = start()
            val kept = later.accounts.all().single().machineToken(first)
            assertEquals(Triple(access.token, access.base, access.expiresAtMillis), Triple(kept.token, kept.base, kept.expiresAtMillis))
            // reading: the address it is for can be contacted again without asking the relay.
            assertTrue(later.policy.permits(kept.base))
        }
        millis = began + 3_300_001
        assertNotEquals(access.token, account.machineToken(first).token)
    }

    /** reading: five minutes less than the machine says when that is less than an hour, and never more than an hour less five minutes. */
    @Test
    fun `a machine that gives less time is believed`() = world {
        val account = signIn(start())
        for ((says, kept) in listOf(1800L to 1500L, 86_400L to 3300L)) {
            machine.lifetime = says
            val access = account.machineToken(one(account))
            assertEquals(millis + kept * 1000, access.expiresAtMillis)
            account.forget(machine.id, access.token)
        }
        // Nothing left after the five minutes: it is given out or refused, but not asked for in a loop.
        machine.lifetime = 200
        val before = count.machineToken
        runCatching { account.machineToken(one(account)) }
        assertEquals(1, count.machineToken - before)
    }

    @Test
    fun `forget takes only the token it is told`() = world {
        val account = signIn(start())
        val one = one(account)
        val first = account.machineToken(one).token
        account.forget(one.id, Secret("another-token"))
        account.forget("env-synthetic-2", first)
        assertNothingSent { assertEquals(first, account.machineToken(one).token) }
        account.forget(one.id, first)
        assertTrue(disk.of(account.id).getValue("machine:${one.id}").reveal().startsWith("0 "), "kept as one that is over")
        val next = account.machineToken(one).token
        assertNotEquals(first, next)
        account.forget(one.id, first)
        assertNothingSent { assertEquals(next, account.machineToken(one).token) }
    }

    @Test
    fun `waiting for approval is told as such and is no failure of the account`() = world {
        val account = signIn(start())
        val one = one(account)
        machine.approvalRequired = true
        val pending = failure { account.machineToken(one) }
        assertTrue(pending.isApprovalPending)
        assertEquals(1, count.machineToken)
        assertFalse(disk.of(account.id).keys.any { it.startsWith("machine:") })
        assertEquals(2, account.machines().size)
        val (_, other) = account.machines()
        account.machineToken(other)
        machine.approvalRequired = false
        millis += 5_000 // not asked again at once (finding 5 of T-0601r)
        assertEquals(one.id, machineOf(account.machineToken(one)))
        assertEquals(1, start().accounts.all().size)
    }

    @Test
    fun `clocks off by more than five minutes`() {
        for (offset in listOf(-3600L, -600L, 600L, 3600L)) world {
            servers.forEach { it.clockOffsetSeconds = offset }
            val account = signIn(start())
            millis += 120_000
            val tokens = count.sessionToken
            assertEquals(one(account).id, machineOf(account.machineToken(one(account))), "$offset")
            assertTrue(count.exchange <= 2 && count.connect <= 2 && count.machineToken <= 2, "$offset: repeated once")
            assertTrue(count.sessionToken - tokens <= 4, "$offset: ${count.sessionToken - tokens} session tokens")
        }
        world {
            // Refused for its time again and again: no loop.
            relay.refuseExchange = Answer(401, """{"code":"auth_invalid","reason":"invalid_dpop","dpopFailureReason":"time_window"}""")
            relay.clockOffsetSeconds = 600
            val account = signIn(start())
            failure { account.machineToken(one(account)) }
            assertTrue(count.exchange <= 2)
            assertTrue(disk.of(account.id).containsKey("session"))
        }
    }

    @Test
    fun `session tokens, credentials and answers are never on the disk`() = world {
        clerk.afterFirst = "needs_second_factor"
        clerk.secondFactors = listOf("totp")
        val account = signIn(start())
        repeat(3) { millis += 3_400_000; account.machines().forEach(account::machineToken) }
        val written = disk.written.map { it.third.reveal() }
        val memoryOnly = clerk.sessionOf.keys + (machine.issued + second.issued).filter { it.startsWith("relay-credential") } + listOf(clerk.password, clerk.emailCode, clerk.totp)
        assertTrue(memoryOnly.size > 10)
        for (secret in memoryOnly) assertTrue(written.none { secret in it }, "a ${secret.substringBefore('-').take(8)} was written")
        // Each of the others under its own key only.
        for ((_, key, value) in disk.written) {
            if ("device-token" in value.reveal()) assertEquals("device", key)
            if ("machine-token" in value.reveal()) assertTrue(key.startsWith("machine:"))
            if ("relay-token" in value.reveal()) assertEquals("relay", key)
            if (clerk.email in value.reveal()) assertEquals("email", key)
        }
        assertTrue(disk.written.map { it.second }.toSet() == setOf("device", "client", "session", "email", "relay", "machine:${machine.id}", "machine:${second.id}"))
    }

    @Test
    fun `after a restart the relay's token is used while it is good, and one it no longer takes is exchanged`() = world {
        val one = one(signIn(start()).also { it.machineToken(one(it)) })
        val other = RelayMachine(second.id, "", "", second.origin.toHttpUrl())
        fun asked(at: RelayMachine) = during { assertEquals(at.id, machineOf(start().accounts.all().single().machineToken(at))) }.map { it.path }.filter { it == EXCHANGE || it.endsWith(SESSION_TOKEN) }
        millis += 20 * 60_000
        assertEquals(emptyList<String>(), asked(other), "neither Clerk nor the exchange is asked")
        millis += 45 * 60_000
        assertEquals(1, asked(one).count { it == EXCHANGE }, "its half hour is over")
        relay.forgetTokens()
        disk.rows.keys.removeAll { it.second.startsWith("machine:") }
        assertEquals(1, asked(one).count { it == EXCHANGE }, "the relay forgot it")
        start().accounts.all().single().signOut()
        assertTrue(disk.rows.isEmpty())
    }

    @Test
    fun `the relay's connection is opened while Clerk is asked, with nothing of the user's in it`() = world {
        opensAhead = true
        var early: Seen? = null
        clerk.before { r ->
            if (r.path.endsWith(SESSION_TOKEN) && early == null) {
                val until = System.nanoTime() + 10_000_000_000
                while (early == null && System.nanoTime() < until) { early = relay.seen.firstOrNull(); Thread.sleep(5) }
            }
            null
        }
        one(signIn(start()))
        assertEquals(listOf("HEAD", "/", ""), listOf(early?.method, early?.path, early?.body))
        assertTrue(early?.header("authorization") == null && early?.header("dpop") == null)
    }

    @Test
    fun `a machine's token is renewed ahead only late in its hour, and a failure leaves the one there is`() = world {
        val account = signIn(start())
        val one = one(account)
        val first = account.machineToken(one).token
        assertNothingSent { account.renewAhead(one) }
        millis += 40 * 60_000
        relay.refuseConnect = Answer(503, "{}")
        failure { account.renewAhead(one) }
        assertEquals(first, account.machineToken(one).token)
        relay.refuseConnect = null
        account.renewAhead(one)
        val next = account.machineToken(one).token
        assertTrue(next != first)
        millis += 30 * 60_000
        assertNothingSent { assertEquals(next, start().accounts.all().single().machineToken(one).token) }
    }

    /** The device's own name and key are in what the relay is asked, and Clerk's refusals do not come as a block of the account. */
    @Test
    fun `the relay is told the device and never a secret of Clerk's`() = world {
        val account = signIn(start())
        account.machineToken(one(account))
        val connect = relay.seen.last { it.path.endsWith("/connect") }
        assertTrue("\"deviceId\":\"device-install-1\"" in connect.body)
        val devices = clerk.issued.filter { it.startsWith("device-token") }
        for (seen in relay.seen + machine.seen) for (secret in devices + clerk.email) assertFalse(secret in seen.body || secret in seen.headers.values.toString(), seen.path)
        for (seen in machine.seen) assertFalse((clerk.sessionOf.keys + relay.issued).any { it in seen.body || it in seen.headers.values.toString() }, seen.path)
        clerk.refuseAll = FakeClerk.error(404, "resource_not_found")
        millis += 120_000
        failure { account.machines() }
        assertTrue(disk.of(account.id).containsKey("session"))
    }
}
