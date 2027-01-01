package dev.terncode.live

import dev.terncode.account.AccountPorts
import dev.terncode.account.Accounts
import dev.terncode.connect.ConnectConfig
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.ConnectHttp
import dev.terncode.connect.ConnectIdentity
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.HostPolicy
import dev.terncode.connect.ServerClock
import dev.terncode.connect.SoftwareProofKey
import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import dev.terncode.connect.fake.FakeMachine
import dev.terncode.connect.fake.FakeRelay
import dev.terncode.feature.account.AccountState
import dev.terncode.net.KnownRoute
import dev.terncode.net.Routes
import dev.terncode.store.EnvironmentRecord
import dev.terncode.store.SecretVault
import dev.terncode.store.UserStore
import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxRow
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.util.ArrayDeque
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The screen's desk, the account and the machines' records, over the fakes of T3's services on loopback. */
class T3ConnectTest {
    @TempDir
    lateinit var directory: Path

    private val clerk = FakeClerk()
    private val machine = FakeMachine()
    private val second = FakeMachine("env-synthetic-2")
    private val relay = FakeRelay(clerk, machine).apply { others = listOf(second) }
    private val file = lazy { UserStore(JvmStoreFiles(directory.toFile()).openUser()) }
    private val store by file
    private val changed = ArrayList<EnvironmentRecord>()
    private val problems = ArrayList<String>()
    private var isBusy = false
    private val key = SoftwareProofKey.generate()

    /** What is to happen later, while the app is open. */
    private val later = ArrayList<Pair<Long, () -> Unit>>()

    /** What the desk wants done; the test does it. */
    private val tasks = ArrayDeque<() -> Unit>()

    private inner class Run {
        /** Read from its file anew, as after a restart. */
        val marks = MachineMarks(WholeFile(directory.resolve("marks").toFile()))
        val connect = T3Connect(ConnectPorts(::accounts, { store }, { changed += it }, marks, { millis, work -> later += millis to work }))
        val desk = AccountDesk(connect, { tasks.add(it) }, { what, _ -> problems += what })

        private fun accounts(): Accounts {
            val config = ConnectConfig(clerk.publishableKey, "t3-relay", relay.origin)
            val clock = ServerClock()
            val http = ConnectHttp(ConnectIdentity("test", "test"), HostPolicy(true), clock)
            val vault = StoredAccounts(store, SecretVault(store) { if (isBusy) throw GeneralSecurityException("busy") else SecretKeySpec(ByteArray(32) { 7 }, "AES") })
            return Accounts(AccountPorts(config, http, DpopProofs(key, clock), vault, "device-1", System::currentTimeMillis, { UUID.randomUUID().toString() }))
        }

        fun now(what: AccountDesk.() -> Unit): AccountState {
            desk.what()
            while (tasks.isNotEmpty()) tasks.poll()()
            return desk.state.value
        }

        /** With no machine added by itself: for what is not about that. */
        fun signInBare(): AccountState.SignedIn {
            val listed = relay.handler
            relay.handler = { Answer(503, "{}") }
            val at = signIn()
            relay.handler = listed
            return at
        }

        fun signIn(): AccountState.SignedIn {
            now { opened() }
            now { start(clerk.email) }
            now { choose("password") }
            return now { answer(clerk.password) } as AccountState.SignedIn
        }

        val source get() = "connect:${connect.signedIn().single().id}"

        fun token() = connect.token(source, machine.id, machine.origin.toHttpUrl(), { false }) { null }
    }

    /** What T3 lists is the tunnel's address; the machine's token is good at its other addresses too. */
    @Test
    fun `an address in the machine's own network is entered with the token of its tunnel`() {
        val run = Run()
        run.signIn()
        val near = run.connect.token(run.source, machine.id, "http://192.168.1.9:3773/".toHttpUrl(), { false }) { null }
        assertEquals(run.token()!!.secret.reveal(), near!!.secret.reveal())
        assertEquals(listOf(run.source to "${machine.origin}/"), routes(machine.id), "the tunnel stays where it is")
    }

    private fun record(id: String) = store.environments().single { it.id == id }

    private fun routes(id: String) = Routes.decode(record(id).routesJson).map { it.source to it.address }

    private fun put(id: String, vararg routes: KnownRoute) = store.putEnvironment(EnvironmentRecord(id, "Studio", Routes.encode(routes.toList()), tint = 3))

    @AfterEach
    fun close() {
        listOf(clerk, relay, machine, second).forEach { it.close() }
        if (file.isInitialized()) store.close()
    }

    @Test
    fun `signed in, the machines are listed, and only one that is added is the phone's`() {
        val run = Run()
        assertEquals(AccountState.SignedOut(), run.now { opened() })
        relay.others = emptyList()
        val at = run.signIn()
        assertEquals(clerk.email, at.email)
        assertEquals(listOf(machine.id to true), at.machines.map { it.id to it.added }, "what there is when somebody signs in appears on its own")
        assertEquals(listOf(machine.id), changed.map { it.id })
        assertNull(run.connect.token("connect:other", machine.id, machine.origin.toHttpUrl(), { false }) { null })
        // One that appears later is put on the phone by the next listing too (T3 6ae7dc614).
        relay.others = listOf(second)
        val later = run.now { refresh() } as AccountState.SignedIn
        assertEquals(listOf(true, true), later.machines.map { it.added })
        assertEquals(listOf(run.source to "${machine.origin}/"), routes(machine.id))
        assertNotNull(run.token())
        // After a restart it is all there, with nothing asked of the user.
        val next = Run()
        val again = next.now { opened() } as AccountState.SignedIn
        assertEquals(listOf(true, true), again.machines.map { it.added })
        assertNotNull(next.token())
        assertTrue(problems.isEmpty())
    }

    @Test
    fun `a machine taken off stays off until it is added by hand or the account signs in anew, and a paired one gets no account route`() {
        val run = Run()
        put(second.id, KnownRoute("http://192.168.1.7:8080/"))
        run.signIn()
        assertEquals(listOf(KnownRoute.DIRECT to "http://192.168.1.7:8080/"), routes(second.id), "saved over another way: no T3 Connect route")
        // As the machine's page takes it off.
        store.removeEnvironment(machine.id, emptyList())
        run.marks.remove(machine.id)
        run.now { refresh() }
        Run().connect.listAll()
        assertTrue(store.environments().none { it.id == machine.id }, "T3 Connect does not add it back, also after a restart")
        val hand = Run()
        assertFalse((hand.now { opened() } as AccountState.SignedIn).machines.first { it.id == machine.id }.added)
        assertTrue((hand.now { add(machine.id) } as AccountState.SignedIn).machines.first { it.id == machine.id }.added)
        assertEquals(emptySet<String>(), hand.marks.removed(), "added by hand, it is the user's again")
        // Taken off once more, then a new sign-in brings it back.
        store.removeEnvironment(machine.id, emptyList())
        hand.marks.remove(machine.id)
        hand.now { signOut() }
        hand.signIn()
        assertEquals(listOf(hand.source to "${machine.origin}/"), routes(machine.id))
    }

    @Test
    fun `an address that T3 moved is followed, and no token goes to the old one`() {
        val run = Run()
        run.signInBare()
        val old = "https://old.example.test/"
        put(machine.id, KnownRoute(old, run.source), KnownRoute("http://192.168.1.5:3773/"))
        assertEquals("moved", assertThrows(ConnectFailure::class.java) { run.connect.token(run.source, machine.id, old.toHttpUrl(), { false }) { null } }.code)
        assertEquals(setOf(KnownRoute.DIRECT to "http://192.168.1.5:3773/", run.source to "${machine.origin}/"), routes(machine.id).toSet())
        assertEquals("Studio" to 3L, record(machine.id).let { it.label to it.tint })
        assertNotNull(run.token())
        // The list tells it too.
        put(machine.id, KnownRoute(old, run.source))
        run.now { refresh() }
        assertEquals(listOf(run.source to "${machine.origin}/"), routes(machine.id))
    }

    @Test
    fun `signing out takes the account's routes and nothing else`() {
        val run = Run()
        run.signIn()
        put(machine.id, KnownRoute("http://192.168.1.5:3773/"))
        run.now { add(machine.id) }
        run.now { add(second.id) }
        assertEquals(2, routes(machine.id).size)
        val source = run.source
        assertEquals(AccountState.SignedOut(), run.now { signOut() })
        assertEquals(listOf(KnownRoute.DIRECT to "http://192.168.1.5:3773/"), routes(machine.id))
        assertTrue(record(machine.id).isEnabled)
        assertFalse(record(second.id).isEnabled, "no way to it is left")
        assertTrue(store.secretKeys(StoredAccounts.PREFIX).isEmpty())
        assertNull(run.connect.token(source, machine.id, machine.origin.toHttpUrl(), { false }) { null })
        // Signed in anew: the account has another id, and no old route is left beside it.
        run.signIn()
        run.now { add(second.id) }
        assertEquals(listOf(run.source to "${second.origin}/"), routes(second.id))
        assertTrue(record(second.id).isEnabled)
    }

    @Test
    fun `a sign-in that T3 ended says so, and its routes have no token any more`() {
        val run = Run()
        run.signIn()
        run.now { add(machine.id) }
        val source = run.source
        clerk.sessions.keys.toList().forEach { clerk.sessions[it] = "removed" }
        val next = Run()
        val at = next.now { opened() } as AccountState.SignedOut
        assertTrue("ended" in at.words)
        assertNull(next.connect.token(source, machine.id, machine.origin.toHttpUrl(), { false }) { null })
    }

    @Test
    fun `signed in again after T3 ended the sign-in, its machines are there again, and one that is switched off stays off`() {
        val old = Run().run {
            signIn()
            source
        }
        // This one has an address of its own too.
        put(second.id, KnownRoute("http://192.168.1.5:3773/"), KnownRoute("${second.origin}/", old))
        clerk.sessions.keys.toList().forEach { clerk.sessions[it] = "removed" }
        val run = Run()
        assertTrue(run.now { opened() } is AccountState.SignedOut)
        assertEquals(listOf(old to "${machine.origin}/"), routes(machine.id), "kept, with what is on the phone of it")
        changed.clear()
        val at = run.signIn()
        assertEquals(listOf(true, true), at.machines.map { it.added })
        assertEquals(setOf(machine.id, second.id), changed.map { it.id }.toSet(), "whoever connects to them is told")
        assertEquals(listOf(run.source to "${machine.origin}/"), routes(machine.id))
        assertEquals(setOf(KnownRoute.DIRECT to "http://192.168.1.5:3773/", run.source to "${second.origin}/"), routes(second.id).toSet())
        assertNotNull(run.token())
        // A phone that an earlier version left with the old route: the next start puts it right.
        store.putEnvironment(MachineSwitch.switched(record(second.id), on = false, now = 1)!!)
        for (id in listOf(machine.id, second.id)) store.changeEnvironment(id) { r, _ -> r!!.copy(routesJson = Routes.encode(listOf(KnownRoute("https://old.example.test/", old)))) }
        val next = Run()
        next.connect.listAll()
        assertNotNull(next.token())
        assertEquals(listOf(next.source to "${second.origin}/"), routes(second.id))
        assertTrue(record(machine.id).isEnabled)
        assertFalse(record(second.id).isEnabled, "the user switched it off")
    }

    @Test
    fun `a rotation does not end a sign-in, start again does, and a second tap does nothing`() {
        val run = Run()
        run.now { opened() }
        run.desk.start(clerk.email)
        run.desk.start("other@example.test")
        assertEquals(1, tasks.size)
        run.now { opened() }
        assertTrue(run.desk.state.value is AccountState.Choose)
        run.now { choose("password") }
        assertTrue(run.now { opened() } is AccountState.Enter)
        assertEquals(2, (run.now { answer("wrong") } as AccountState.Enter).left)
        assertEquals(AccountState.SignedOut(), run.now { cancel() })
        assertEquals(AccountState.SignedOut(), run.now { answer(clerk.password) }, "it is over")
        assertTrue(store.secretKeys(StoredAccounts.PREFIX).isEmpty())
    }

    @Test
    fun `an open app asks for the next token before the hour is over, and for none of a machine that is gone`() {
        val run = Run()
        run.signIn()
        run.now { add(machine.id) }
        val first = checkNotNull(run.token())
        assertEquals(first.secret, run.token()?.secret)
        val (millis, work) = later.first()
        assertTrue(millis in 54 * 60_000L..56 * 60_000L, "$millis")
        assertTrue(later.last().first in 29 * 60_000L..31 * 60_000L, "and ahead of it halfway")
        later.toList().forEach { it.second() }
        assertEquals(2, later.size, "it was good still: nothing new was asked for")
        run.connect.refused(run.source, machine.id, first)
        work()
        assertEquals(4, later.size, "a new one, and the next times after it")
        assertTrue(run.token()?.secret != first.secret)
        val asked = relay.seen.size
        run.now { signOut() }
        val after = relay.seen.size
        later.forEach { it.second() }
        assertEquals(after, relay.seen.size)
        assertTrue(after >= asked)
    }

    @Test
    fun `a machine with messages that were not delivered stays listed after a sign-out`() {
        val run = Run()
        run.signIn()
        run.now { add(machine.id) }
        run.now { add(second.id) }
        store.outbox(machine.id).writeAll(listOf(OutboxRow(OutboxCommand("c", "t", "m", "{}"), "s")))
        run.now { signOut() }
        assertEquals(listOf(machine.id), store.environments().filter { it.isEnabled }.map { it.id })
        assertTrue(routes(machine.id).isEmpty())
    }

    @Test
    fun `there is one account, and signing out waits for what is under way`() {
        val run = Run()
        run.signIn()
        val sessions = clerk.sessions.size
        assertTrue(run.now { start(clerk.email) } is AccountState.SignedIn)
        assertEquals(sessions, clerk.sessions.size)
        // The list is being asked for when sign out is tapped.
        run.desk.refresh()
        run.desk.signOut()
        assertEquals(1, tasks.size)
        assertEquals(AccountState.SignedOut(), run.now { })
        assertTrue(store.secretKeys(StoredAccounts.PREFIX).isEmpty())
        assertTrue(clerk.sessions.values.all { it == "removed" })
    }

    @Test
    fun `a sign-out that waits is not lost for what comes after it`() {
        val run = Run()
        run.signIn()
        run.desk.refresh()
        run.desk.signOut()
        run.desk.add(machine.id)
        assertTrue(run.now { } is AccountState.SignedOut)
        assertTrue(store.secretKeys(StoredAccounts.PREFIX).isEmpty())
        assertTrue(store.environments().none { it.isEnabled })
    }

    @Test
    fun `new keys end the account, and nothing is added for it any more`() {
        val run = Run()
        run.signInBare()
        run.connect.keysAreNew()
        assertTrue(run.now { add(machine.id) } is AccountState.SignedOut)
        assertTrue(store.environments().isEmpty())
    }

    @Test
    fun `a storage that fails for now shows no form, and the same account is there afterwards`() {
        Run().signIn()
        val run = Run()
        isBusy = true
        assertTrue(run.now { opened() } is AccountState.Unavailable)
        assertTrue(run.now { start(clerk.email) } is AccountState.Unavailable)
        isBusy = false
        assertTrue(run.now { refresh() } is AccountState.SignedIn)
        assertEquals(1, clerk.sessions.size)
    }

    @Test
    fun `the way that was asked for is taken at once, and the machines appear when T3 answers`() {
        val run = Run()
        run.now { opened() }
        val asked = run.now { start(clerk.email, "email_code") } as AccountState.Enter
        assertEquals("email_code" to listOf("password"), asked.strategy to asked.others)
        assertEquals(1, clerk.seen.count { it.path.endsWith("prepare_first_factor") })
        assertTrue(run.now { choose("email_code") } is AccountState.Enter)
        assertEquals(2, clerk.seen.count { it.path.endsWith("prepare_first_factor") }, "a new code")
        val other = run.now { choose("password") } as AccountState.Enter
        assertEquals("password" to listOf("email_code"), other.strategy to other.others)
        val relayed = relay.handler
        relay.handler = { Answer(503, "{}") }
        assertTrue(run.now { answer(clerk.password) } is AccountState.SignedIn)
        assertTrue(store.environments().isEmpty())
        relay.handler = relayed
        run.now { refresh() }
        assertEquals(setOf(machine.id, second.id), store.environments().map { it.id }.toSet())
    }

    @Test
    fun `a code is taken as it was pasted`() {
        val run = Run()
        run.now { opened() }
        run.now { start(clerk.email) }
        val asked = run.now { choose("email_code") } as AccountState.Enter
        assertEquals(asked, run.now { answer(" \r\n") })
        assertTrue(run.now { answer(" ${clerk.emailCode.take(3)} ${clerk.emailCode.drop(3)}\n") } is AccountState.SignedIn)
    }

    @Test
    fun `T3 that does not answer leaves the sign-in and what was listed`() {
        val run = Run()
        run.signIn()
        relay.handler = { Answer(503, "{}") }
        val at = run.now { refresh() } as AccountState.SignedIn
        assertEquals(2, at.machines.size)
        assertTrue(at.words.isNotEmpty())
    }
}
