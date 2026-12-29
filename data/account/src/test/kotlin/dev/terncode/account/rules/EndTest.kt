package dev.terncode.account.rules

import dev.terncode.account.SignOut
import dev.terncode.account.T3Account
import dev.terncode.connect.RelayMachine
import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import dev.terncode.connect.fake.MiniServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0601 points 9 (signed out elsewhere), 10 (sign out) and 11 (two accounts). */
class EndTest {
    private fun World.tokensOf(account: T3Account) = disk.of(account.id).keys.filter { it == "device" || it == "session" || it.startsWith("machine:") }

    /** reading: "signed out" is told by the failure's code, at the first call and at every later one. */
    private fun assertSignedOut(call: () -> Unit) = assertEquals("signed_out", failure { call() }.code)

    @Test
    fun `removed elsewhere is signed out, its tokens are erased, and another account works on`() {
        val calls = listOf<World.(T3Account) -> Unit>({ it.machines() }, { it.machineToken(RelayMachine(second.id, "x", "none", second.origin.toHttpUrl())) })
        for (call in calls) world {
            val process = start()
            val a = signIn(process)
            val b = signIn(process)
            for (account in listOf(a, b)) account.machineToken(one(account))
            val one = one(b)
            val others = disk.of(b.id)
            // reading: the values of "session" and "client" are Clerk's ids as they are.
            clerk.sessions[disk.of(a.id).getValue("session").reveal()] = "removed"
            millis += 1_900_000
            val before = count.sessionToken
            assertSignedOut { call(a) }
            assertEquals(1, count.sessionToken - before, "not asked again")
            assertEquals(emptyList<String>(), tokensOf(a))
            assertNothingSent { assertSignedOut { a.machines() }; assertSignedOut { a.machineToken(one) } }
            assertEquals(others, disk.of(b.id))
            assertEquals(2, b.machines().size)
            // reading: it may still be listed, as signed out, but never as one that works.
            val later = start().accounts.all()
            assertTrue(b.id in later.map { it.id })
            assertNothingSent { later.filter { it.id == a.id }.forEach { assertSignedOut { it.machines() } } }
        }
    }

    @Test
    fun `two objects of one account use one device token`() = world {
        // reading: a screen and a connection may each hold an object from all(); a rotation seen by one must not sign out the other.
        val process = start()
        val a = signIn(process)
        val b = process.accounts.all().single()
        repeat(4) {
            millis += 120_000
            assertEquals(2, a.machines().size, "first object, round $it")
            millis += 120_000
            assertEquals(2, b.machines().size, "second object, round $it")
        }
    }

    @Test
    fun `sign out removes the remote session first and then everything local`() = world {
        val process = start()
        val account = signIn(process)
        account.machines().forEach { account.machineToken(it) }
        val session = disk.of(account.id).getValue("session").reveal()
        var there: Map<String, Any>? = null
        val inner = clerk.handler
        clerk.handler = { r -> if (r.path.endsWith("/remove")) there = disk.of(account.id); inner(r) }
        val asked = during { assertTrue(account.signOut() is SignOut.Confirmed) }
        assertEquals(listOf("/v1/client/sessions/$session/remove"), asked.map { it.path }.filter { "sessions" in it })
        assertTrue(asked.all { it.path.startsWith("/v1/client") }, "nothing is asked of the relay or a machine")
        assertEquals(listOf("device", "session"), listOf("device", "session").filter { it in there.orEmpty() }, "remote first")
        assertEquals("removed", clerk.sessions[session])
        assertEquals(emptySet<Any>(), disk.rows.keys.toSet())
        assertTrue(process.accounts.all().isEmpty() && start().accounts.all().isEmpty())
        // The object that is left does nothing and writes nothing.
        assertNothingSent { assertSignedOut { account.machines() }; runCatching { account.forget(machine.id, right("totp")) } }
        assertEquals(emptySet<Any>(), disk.rows.keys.toSet())
    }

    /** The local part happens all the same, the removal is asked for once, and the answer says what is left. */
    @Test
    fun `sign out that is not confirmed`() {
        val troubles = listOf<World.() -> Unit>(
            { clerk.close() },
            { clerk.loses = { it.path.endsWith("/remove") } },
            { clerk.before { r -> if (r.path.endsWith("/remove")) Answer(502, "<html>") else null } },
            { clerk.before { r -> if (r.path.endsWith("/remove")) FakeClerk.error(401, "authentication_invalid") else null } },
            { clerk.before { r -> if (r.path.endsWith("/remove")) FakeClerk.error(429, "too_many_requests", mapOf("retry-after" to "30")) else null } },
            { clerk.before { r -> if (r.path.endsWith("/remove")) Answer(302, "", mapOf("location" to relay.origin)) else null } },
        )
        for ((i, trouble) in troubles.withIndex()) world {
            val process = start()
            val keeps = signIn(process)
            val account = signIn(process)
            account.machineToken(one(account))
            val others = disk.of(keeps.id)
            disk.touched.clear()
            trouble()
            val end = account.signOut()
            assertTrue(end is SignOut.NotConfirmed, "trouble $i")
            assertTrue(count.removals <= 1, "trouble $i: not repeated")
            assertEquals(emptyMap<String, Any>(), disk.of(account.id), "trouble $i")
            assertEquals(others, disk.of(keeps.id), "trouble $i")
            assertEquals(setOf(account.id), disk.touched.toSet(), "trouble $i")
            // reading: it carries something to show, whatever its property is called.
            val told = end.javaClass.declaredFields.onEach { it.isAccessible = true }.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.get(end)?.toString().orEmpty() }
            assertTrue(told.any { it.isNotBlank() }, "trouble $i: says what to end by hand")
        }
    }

    @Test
    fun `sign out while calls are on their way leaves nothing behind`() {
        val gates = listOf(At({ clerk }) { it.endsWith(SESSION_TOKEN) }, At({ relay }) { it.endsWith("/connect") }, At({ machine }) { it == MACHINE_TOKEN })
        for ((i, gate) in gates.withIndex()) world {
            val account = signIn(start())
            val one = one(account)
            millis += 120_000
            val results = Gate(gate.server(this)) { gate.path(it.path) }.run<Any>({ account.machineToken(one) }, { account.signOut() })
            assertTrue(results[1].isSuccess, "gate $i: ${results[1].exceptionOrNull()?.javaClass?.simpleName}")
            assertEquals(emptySet<Any>(), disk.rows.keys.toSet(), "gate $i")
            assertEquals(1, count.removals, "gate $i")
            assertNothingSent("gate $i") { assertSignedOut { account.machineToken(one) } }
        }
    }

    @Test
    fun `two accounts share no client, device token, relay token or machine token`() = world {
        val process = start()
        val a = signIn(process)
        val b = signIn(process)
        val sessions = listOf(a, b).map { disk.of(it.id).getValue("session").reveal() }
        assertEquals(2, sessions.distinct().size)
        for (key in listOf("device", "client")) assertNotEquals(disk.of(a.id)[key], disk.of(b.id)[key], key)
        val tokens = listOf(a, b).map { account ->
            val seen = during { account.machineToken(one(account)) }
            val session = disk.of(account.id).getValue("session").reveal()
            for (r in seen) {
                val auth = r.header("authorization").orEmpty()
                if (r.path == MACHINES) assertEquals(session, clerk.sessionOf[auth.removePrefix("Bearer ")])
                if (r.path == EXCHANGE) assertEquals(session, clerk.sessionOf[r.form.getValue("subject_token")])
                if (r.path.endsWith("/connect")) assertEquals(session, relay.sessionOf[auth.removePrefix("DPoP ")])
            }
            assertTrue(seen.any { it.path.endsWith("/connect") } && seen.any { it.path == EXCHANGE } && seen.any { it.path == MACHINE_TOKEN })
            account.machineToken(one(account)).token
        }
        assertNotEquals(tokens[0], tokens[1])
        // What one forgets or loses, the other still has.
        a.forget(machine.id, tokens[0])
        b.forget(machine.id, tokens[0])
        assertEquals(tokens[1], b.machineToken(one(b)).token)
        assertTrue(a.signOut() is SignOut.Confirmed)
        assertEquals(tokens[1], b.machineToken(one(b)).token)
        assertEquals(listOf("removed", "active"), sessions.map { clerk.sessions[it] })
        assertFalse(disk.of(b.id).isEmpty())
    }
}
