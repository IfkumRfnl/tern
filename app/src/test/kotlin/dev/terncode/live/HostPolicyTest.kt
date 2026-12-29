package dev.terncode.live

import dev.terncode.connect.ConnectFailure
import dev.terncode.store.EnvironmentRecord
import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.Machine
import dev.terncode.sync.Cancellable
import dev.terncode.sync.EnvironmentLink
import dev.terncode.sync.LinkSocket
import dev.terncode.sync.Route
import dev.terncode.sync.SocketEvents
import dev.terncode.sync.SocketTicket
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

/** The user's real server is refused, and everything else that is not the isolated one. */
class HostPolicyTest {
    @TempDir
    lateinit var directory: Path

    private val refused = listOf(
        "http://127.0.0.1:9/", "http://127.0.0.1:9", "http://127.0.0.1/", "http://127.0.0.1:80/", "https://127.0.0.1:4783/", "https://127.0.0.1:9/",
        "http://localhost:4783/", "http://localhost:9/", "http://[::1]:4783/", "http://127.0.0.2:4783/", "http://0.0.0.0:4783/", "http://10.0.2.2:4783/",
        "http://192.168.1.20:4783/", "http://100.64.0.1:4783/", "http://desk:4783/", "http://desk.local:4783/", "http://desk.tailnet.ts.net:4783/",
        "https://app.t3.codes/", "https://example.com:4783/", "http://127.0.0.1.example.com:4783/", "http://user@127.0.0.1:4783/", "http://127.0.0.1:4783@example.com/",
        "ws://127.0.0.1:4783/", "", "127.0.0.1:4783", "http://127.0.0.1:47830/", "http://127.0.0.1:478/",
    )

    @Test
    fun `one address and no other`() {
        assertTrue(HostPolicy.Sandbox.allows("http://127.0.0.1:4783/"))
        assertTrue(HostPolicy.Sandbox.allows("http://127.0.0.1:4783"))
        for (address in refused) assertFalse(HostPolicy.Sandbox.allows(address), address)
    }

    /** Pure: none of these addresses may ever be reached from a test, not even when the check is broken on purpose. */
    @Test
    fun `a typed link to anywhere else is refused`() {
        for (address in refused.filter { "://" in it && !it.startsWith("ws") && "@" !in it }) {
            assertThrows(HostRefused::class.java, { HostPolicy.Sandbox.link("${address.trimEnd('/')}/pair#token=ABCD-EFGH") }, address)
            assertThrows(HostRefused::class.java, { HostPolicy.Sandbox.link("t3code://pair?pairingUrl=" + java.net.URLEncoder.encode("${address.trimEnd('/')}/pair#token=ABCD-EFGH", "UTF-8")) }, address)
        }
    }

    /** With an address where nothing can be: RFC 5737 keeps 192.0.2.0/24 for documents, and `:data:net` refuses it too. */
    @Test
    fun `pairing asks the policy before it touches anything`() {
        val rig = Rig(directory.toFile())
        assertThrows(HostRefused::class.java) { rig.backend.desk.lookNow("http://192.0.2.1:4783/pair#token=ABCD-EFGH") }
        assertEquals(emptyList<String>(), rig.touched.toList(), "neither the user file nor a key")
        rig.close()
    }

    @Test
    fun `the host in a hosted link counts, not the page it is on`() {
        assertThrows(HostRefused::class.java) { HostPolicy.Sandbox.link("https://app.t3.codes/pair?host=127.0.0.1:9#token=ABCD") }
        assertThrows(HostRefused::class.java) { HostPolicy.Sandbox.link("http://127.0.0.1:4783/pair?host=http://127.0.0.1:9#token=ABCD") }
        assertThrows(HostRefused::class.java) { HostPolicy.Sandbox.link("http://127.0.0.1:4783/pair?host=evil.example#token=ABCD") }
        assertEquals("http://127.0.0.1:4783/", HostPolicy.Sandbox.link("https://app.t3.codes/pair?host=http://127.0.0.1:4783#token=ABCD").base.toString())
    }

    @Test
    fun `a code alone is for the one machine`() {
        val link = HostPolicy.Sandbox.link("  ABCD-EFGH_1 ")
        assertEquals("http://127.0.0.1:4783/", link.base.toString())
        assertEquals("ABCD-EFGH_1", link.credential.reveal())
        assertFalse("ABCD" in link.credential.toString())
        for (bad in listOf("", "abc", "a b c d", "hello world", "x#token=1234")) assertThrows(ConnectFailure::class.java, { HostPolicy.Sandbox.link(bad) }, bad)
    }

    @Test
    fun `stored routes to anywhere else are none, and nobody is asked`() {
        val rig = Rig(directory.toFile())
        rig.bring()
        rig.until("asked") { rig.played.asked > 0 }
        rig.close()

        var asked = 0
        val link = object : EnvironmentLink {
            override fun describe(route: Route, done: (LinkAnswer<Machine>) -> Unit): Cancellable = Cancellable { }.also { asked++ }
            override fun use(route: Route) { asked++ }
            override fun authorize(route: Route, done: (LinkAnswer<SocketTicket>) -> Unit): Cancellable = Cancellable { }.also { asked++ }
            override fun open(route: Route, ticket: SocketTicket, events: SocketEvents): LinkSocket = error("opened").also { asked++ }
        }
        val guarded = GuardedLink(link) { HostPolicy.Sandbox.allows(it.address) }
        for (address in refused) {
            val route = Route("r", address)
            assertThrows(HostRefused::class.java) { guarded.describe(route) { } }
            assertThrows(HostRefused::class.java) { guarded.use(route) }
            assertThrows(HostRefused::class.java) { guarded.authorize(route) { } }
            assertThrows(HostRefused::class.java) { guarded.open(route, object : SocketTicket {}, object : SocketEvents { override fun opened() = Unit; override fun closed() = Unit }) }
        }
        assertEquals(0, asked)
        guarded.describe(Route("r", HostPolicy.ORIGIN)) { }
        assertEquals(1, asked)
    }

    @Test
    fun `what is said about a failed pairing names no address and no code`() {
        val words = listOf(HostRefused(), ConnectFailure("descriptor", null, "host_not_allowed", "plain_http"), ConnectFailure("pairing link", null, "bad_pairing_link", "x"), RuntimeException("http://127.0.0.1:4783/#token=SECRET")).map(::pairingWords)
        for (w in words) assertFalse("SECRET" in w || "4783" in w || "://" in w, w)
        assertEquals("This build does not connect to that address.", words[0])
    }

    // The rule for real machines: prepared, and not switched on

    @Test
    fun `only a release build in which the lead has set it is led to a real machine`() {
        for (type in listOf("debug", "bench", "benchmark", "Release", "")) for (isSet in listOf(true, false)) assertEquals(HostPolicy.Sandbox, HostPolicy.of(type, isSet), type)
        assertEquals(HostPolicy.Closed, HostPolicy.of("release", false))
        assertEquals(HostPolicy.Real, HostPolicy.of("release", true))
        assertEquals(HostPolicy.Sandbox, HostPolicy.of(dev.terncode.BuildConfig.BUILD_TYPE, dev.terncode.BuildConfig.REAL_MACHINES), "this build")
        assertFalse(dev.terncode.BuildConfig.REAL_MACHINES)
    }

    @Test
    fun `a closed release speaks to what the others speak to, and takes no code alone`() {
        for (address in refused) assertFalse(HostPolicy.Closed.allows(address), address)
        assertTrue(HostPolicy.Closed.allows(HostPolicy.ORIGIN))
        val e = assertThrows(ConnectFailure::class.java) { HostPolicy.Closed.link("ABCD-EFGH") }
        assertEquals("A code alone is not enough. Paste the whole pairing link.", pairingWords(e))
    }

    private val real = listOf(
        "https://192.0.2.7:9/", "https://desk.example:9/", "http://10.255.255.1:9/", "http://192.168.255.1:9/", "http://172.31.255.1:9/", "http://100.64.0.1:9/", "http://169.254.1.1:9/",
        "http://desk:9/", "http://desk.local:9/", "https://desk.tailnet.ts.net:9/", "http://desk.tailnet.ts.net:9/", "https://[2001:db8::1]:9/", "http://[fd7a:115c:a1e0::1]:9/",
    )
    private val never = listOf(
        // The phone's own loopback, however it is written.
        "http://127.0.0.1:9/", "https://127.0.0.1:9/", "http://127.1:9/", "http://127.255.255.254:9/", "http://localhost:9/", "https://localhost:9/", "http://localhost.:9/", "http://LOCALHOST:9/",
        "http://a.localhost:9/", "http://127.0.0.1.:9/", "http://[::1]:9/", "https://[::1]:9/", "http://[0:0:0:0:0:0:0:1]:9/", "http://[::ffff:127.0.0.1]:9/", "https://[::ffff:7f00:1]:9/", "http://0.0.0.0:9/",
        "https://0.0.0.0:9/", "http://[::]:9/", "https://[::]:9/", "http://2130706433:9/", "https://2130706433:9/", "http://0x7f000001:9/", "https://0x7f.1:9/", "https://127.0.0.0x1:9/", "http://017700000001:9/",
        // In the clear to the open network.
        "http://192.0.2.7:9/", "http://example.com:9/", "http://[2001:db8::1]:9/", "http://198.18.0.1:9/",
        // With somebody's name in it.
        "https://user@192.0.2.7:9/", "https://user:word@192.0.2.7:9/", "https://:word@192.0.2.7:9/", "ftp://192.0.2.7:9/", "192.0.2.7:9", "",
    )

    @Test
    fun `a release build would speak to what tokens may travel to, and never to the phone itself`() {
        for (address in real) assertTrue(HostPolicy.Real.allows(address), address)
        for (address in never) assertFalse(HostPolicy.Real.allows(address), address)
        assertFalse(HostPolicy.Real.allows(HostPolicy.ORIGIN), "the test server is not for a release build then")
    }

    @Test
    fun `a typed link of a release build`() {
        for (address in real) assertEquals(address, HostPolicy.Real.link("${address}pair#token=ABCD-EFGH").base.toString())
        for (address in never.filter { "://" in it && "@" !in it && !it.startsWith("ftp") }) assertThrows(HostRefused::class.java, { HostPolicy.Real.link("${address}pair#token=ABCD-EFGH") }, address)
        assertThrows(HostRefused::class.java) { HostPolicy.Real.link("https://app.t3.codes/pair?host=http://127.0.0.1:9#token=ABCD") }
        assertEquals("https://192.0.2.7:9/", HostPolicy.Real.link("https://app.t3.codes/pair?host=192.0.2.7:9#token=ABCD").base.toString())
        assertThrows(ConnectFailure::class.java) { HostPolicy.Real.link("ABCD-EFGH") }
        for (p in listOf(HostPolicy.Real, HostPolicy.Closed)) assertFalse(p.takesCode)
    }

    private val open = ArrayList<java.io.Closeable>()

    @org.junit.jupiter.api.AfterEach
    fun close() = open.forEach { it.close() }

    private fun machine(record: EnvironmentRecord, policy: HostPolicy): dev.terncode.live.Machine {
        val files = dev.terncode.store.jvm.JvmStoreFiles(directory.toFile())
        val shelf = object : dev.terncode.net.TokenShelf {
            override fun read(environmentId: String) = null
            override fun write(environmentId: String, token: String) = Unit
            override fun delete(environmentId: String) = Unit
        }
        val cache = dev.terncode.store.CacheStore(files, { it.run() })
        val engine = dev.terncode.net.NetEngine(dev.terncode.net.ClientIdentity("test", "test", "0"))
        val user = dev.terncode.store.UserStore(files.openUser())
        open += listOf(cache, user, engine)
        return dev.terncode.live.Machine.real(record, MachineParts(engine, cache, dev.terncode.live.MachineUser(user) { true }, shelf, Rig.KEY, { it.run() }, policy::allows, { _, _ -> }))
    }

    private fun direct(address: String): Route = dev.terncode.net.KnownRoute(address).route

    private fun routes(vararg addresses: String) = dev.terncode.net.Routes.encode(addresses.map { dev.terncode.net.KnownRoute(it) })

    @Test
    fun `an address the machine told of is allowed as long as it tells it, and only in its own networks`() {
        val tunnel = dev.terncode.net.KnownRoute("https://192.0.2.7:9/", "connect:acc")
        fun near(address: String) = dev.terncode.net.KnownRoute(address, "connect:acc").route
        val m = machine(EnvironmentRecord("env", "Desk", dev.terncode.net.Routes.encode(listOf(tunnel))), HostPolicy.Real)
        fun tells(vararg urls: String) = m.configured("""{"type":"discoveryUpdated","payload":{"directEndpoints":[${urls.joinToString { """{"kind":"lan","httpBaseUrl":"$it"}""" }}]}}""")
        assertFalse(m.allows(near("http://192.168.1.2:9/")))
        tells("http://192.168.1.2:9/", "http://127.0.0.1:9/", "https://192.0.2.9:9/")
        assertEquals(listOf("http://192.168.1.2:9/", "https://192.0.2.7:9/"), m.routes().map { it.address })
        for (other in listOf("http://127.0.0.1:9/", "https://192.0.2.9:9/", "http://192.168.1.3:9/")) assertFalse(m.allows(near(other)), other)
        assertFalse(m.allows(direct("http://192.168.1.2:9/")), "not with a pairing's token")
        assertTrue(m.isOnlyConnect)
        tells()
        assertFalse(m.allows(near("http://192.168.1.2:9/")))
    }

    /** Nothing is started, so nothing is asked of anybody. */
    @Test
    fun `a machine has the routes of its own record that the build allows, and none when it is switched off`() {
        val own = routes("https://192.0.2.7:9/", "http://127.0.0.1:9/", "https://localhost:9/", "http://192.0.2.8:9/", HostPolicy.ORIGIN)
        val m = machine(EnvironmentRecord("env", "Desk", own), HostPolicy.Real)
        assertEquals(listOf("https://192.0.2.7:9/"), m.routes().map { it.address })
        assertTrue(m.allows(direct("https://192.0.2.7:9/")))
        for (other in listOf("https://192.0.2.9:9/", "http://127.0.0.1:9/", HostPolicy.ORIGIN, "http://192.0.2.8:9/")) assertFalse(m.allows(direct(other)), other)
        assertTrue(m.wires.link is GuardedLink)
        val sandbox = machine(EnvironmentRecord("env", "Desk", own), HostPolicy.Sandbox)
        assertEquals(listOf(HostPolicy.ORIGIN), sandbox.routes().map { it.address })
        val off = machine(EnvironmentRecord("env", "Desk", own, isEnabled = false), HostPolicy.Real)
        assertTrue(off.routes().isEmpty())
        assertFalse(off.allows(direct("https://192.0.2.7:9/")))
        assertFalse(m.allows(Route("connect:a:https://192.0.2.7:9/", "https://192.0.2.7:9/")), "the same address, another way in")
        // The link asks the machine, at every call.
        for (address in listOf("https://192.0.2.9:9/", "http://127.0.0.1:9/")) assertThrows(HostRefused::class.java) { m.wires.link.use(direct(address)) }
        m.wires.link.use(direct("https://192.0.2.7:9/"))
        assertThrows(HostRefused::class.java) { off.wires.link.use(direct("https://192.0.2.7:9/")) }
    }
}
