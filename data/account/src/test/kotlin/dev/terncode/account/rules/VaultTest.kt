package dev.terncode.account.rules

import dev.terncode.account.SignInFlow.Step
import dev.terncode.account.T3Account
import dev.terncode.connect.Secret
import dev.terncode.connect.fake.Answer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0601 points 1 and 3: what is on the disk, at any moment somebody could pull the plug. */
class VaultTest {
    private val whole = setOf("device", "client", "session", "email")

    /** Nothing or one whole account, as the next process sees it, and no scrap of a half one is left. */
    private fun World.assertNothingOrWhole(text: String): T3Account? {
        val found = start().accounts.all()
        if (found.isEmpty()) {
            // reading: what a sign-in that died left behind is gone once the accounts have been read.
            assertEquals(emptySet<Any>(), disk.rows.keys.toSet(), "$text: half an account")
            return null
        }
        val account = found.single()
        assertTrue(disk.of(account.id).keys.containsAll(whole), "$text: ${disk.of(account.id).keys}")
        assertEquals(clerk.email, account.email, text)
        return account
    }

    /** How many changes [action] makes on its own, after [ready]. */
    private fun changesOf(ready: World.() -> Unit = {}, action: World.(Process) -> Unit): Int {
        var n = 0
        world { ready(); val process = start(); val before = disk.changes.get(); action(process); n = disk.changes.get() - before }
        assertTrue(n in 1..20, "$n changes")
        return n
    }

    @Test
    fun `a sign-in that dies at any write leaves nothing or a whole account`() {
        for (n in 0 until changesOf { signIn(it) }) for (counts in listOf(false, true)) world {
            val text = "change $n, written: $counts"
            assertTrue(runCatching { signIn(start(FakeVault(disk, dies = n, lastOneCounts = counts))) }.isFailure, text)
            val left = assertNothingOrWhole(text)
            if (left != null) assertEquals(2, left.machines().size, text)
            // And the user can sign in, whatever it was.
            val account = signIn(start())
            assertEquals((left != null).compareTo(false) + 1, start().accounts.all().size, text)
            assertEquals(2, account.machines().size, text)
        }
    }

    @Test
    fun `a sign-in stops at a write that fails and leaves nothing`() {
        for (n in 0 until changesOf { signIn(it) }) for (stays in listOf(false, true)) world {
            val text = "change $n, all after it too: $stays"
            val flow = start(FakeVault(disk, fails = { if (stays) it >= n else it == n })).accounts.flow()
            // reading: no Stop is named for this, so it may be a Stopped step or an exception, but it is not Done.
            val end = runCatching { drive(flow) }.getOrNull()
            assertTrue(end == null || end is Step.Stopped, "$text: ${end?.let { it::class.simpleName }}")
            if (!stays) assertEquals(emptySet<Any>(), disk.rows.keys.toSet(), text)
            assertEquals(null, assertNothingOrWhole(text), text)
        }
    }

    @Test
    fun `a sign-out that dies or fails at any change leaves nothing or a whole account, and can be done again`() {
        val ready: World.() -> Unit = { signIn(start()).apply { machineToken(one(this)) } }
        for (n in 0 until changesOf(ready) { it.accounts.all().single().signOut() }) for (kind in 0..2) world {
            val text = "change $n, kind $kind"
            ready()
            val vault = FakeVault(disk, fails = { kind == 2 && it == n }, dies = n.takeIf { kind < 2 }, lastOneCounts = kind == 1)
            val account = start(vault).accounts.all().single()
            runCatching { account.signOut() }
            assertEquals(1, count.removals, "$text: first the remote session")
            val left = assertNothingOrWhole(text) ?: return@world
            runCatching { left.signOut() }
            assertEquals(emptySet<Any>(), disk.rows.keys.toSet(), text)
            assertTrue(start().accounts.all().isEmpty(), text)
        }
    }

    /** Half accounts that no write order of this version explains: damaged, or from another version. */
    @Test
    fun `an account with a part missing is not an account`() {
        for (missing in listOf("device", "client", "session")) world {
            val account = signIn(start())
            disk.rows.remove(account.id to missing)
            assertNothingSent {
                assertTrue(start().accounts.all().isEmpty(), missing)
                failure(missing) { T3Account(account.id, start().ports).machines() }
            }
            assertTrue(disk.rows.keys.none { it.second in whole }, missing)
        }
    }

    @Test
    fun `each device token is on the disk before the next call uses it`() = world {
        val account = signIn(start())
        val used = ArrayList<Secret?>()
        clerk.before { r -> assertEquals(disk.of(account.id)["device"], r.header("authorization")?.let(::Secret)); used.add(disk.of(account.id)["device"]); null }
        repeat(6) {
            millis += 120_000
            assertEquals(2, account.machines().size)
        }
        assertTrue(used.distinct().size >= 2, "the fake did rotate")
        // The last rotation is what a later process starts with.
        millis += 120_000
        assertEquals(2, start().accounts.all().single().machines().size)
    }

    @Test
    fun `a rotated device token that cannot be written stops the call`() = world {
        val vault = FakeVault(disk)
        val account = signIn(start(vault))
        val before = disk.of(account.id).getValue("device")
        var broken = true
        // Some call rotates; before that the calls just work.
        vault.refuses = { broken && it == "device" }
        val lists = { relay.count(MACHINES) }
        var failed = false
        for (i in 1..4) {
            millis += 120_000
            val known = lists()
            if (runCatching { account.machines() }.isFailure) {
                assertEquals(known, lists(), "nothing goes on with a token that is not kept")
                failed = true
                break
            }
        }
        assertTrue(failed, "the fake did rotate")
        assertEquals(before, disk.of(account.id)["device"])
        assertTrue(disk.of(account.id).keys.containsAll(whole))
        // The disk works again: whatever is sent is on it.
        broken = false
        millis += 120_000
        val unkept = ArrayList<String>()
        clerk.before { r -> if (disk.of(account.id)["device"]?.reveal() != r.header("authorization")) unkept.add(r.path); null }
        repeat(2) { runCatching { account.machines() } }
        assertEquals(emptyList<String>(), unkept)
    }

    @Test
    fun `the device token of a stranger's answer is not adopted`() {
        val stranger = mapOf("authorization" to "device-token-foreign")
        world {
            // In the dialogue: the wrong answer of somebody in between, and the sign-in goes on with its own token.
            val flow = start().accounts.flow()
            flow.start(clerk.email)
            flow.choose("password")
            clerk.rotating = false
            val fault = Fault(clerk, { it.endsWith("attempt_first_factor") }) { Answer(422, """{"errors":[{"code":"form_password_incorrect"}],"client":{"id":"client_9"}}""", stranger) }
            assertTrue((flow.answer(Secret(clerk.password)) as Step.Answer).wrong)
            fault.restore()
            val done = flow.answer(Secret(clerk.password)) as Step.Done
            assertNotEquals(Secret("device-token-foreign"), disk.of(done.account.id)["device"])
            assertEquals(Secret("client_1"), disk.of(done.account.id)["client"])
        }
        for (status in listOf(401, 404, 502)) world {
            val account = signIn(start())
            clerk.rotating = false
            val device = disk.of(account.id).getValue("device")
            millis += 120_000
            val fault = Fault(clerk, { it.endsWith(SESSION_TOKEN) }) { Answer(status, "<html>", stranger) }
            failure { account.machines() }
            assertEquals(device, disk.of(account.id)["device"], "$status")
            fault.restore()
            assertEquals(2, account.machines().size)
        }
    }
}
