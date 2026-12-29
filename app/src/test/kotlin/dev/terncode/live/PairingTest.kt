package dev.terncode.live

import com.sun.net.httpserver.HttpServer
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.PairingLink
import dev.terncode.feature.account.PairingState
import dev.terncode.net.ClientIdentity
import dev.terncode.net.NetEngine
import dev.terncode.net.TokenShelf
import dev.terncode.store.EnvironmentRecord
import dev.terncode.store.MachineRecord
import dev.terncode.store.UserStore
import dev.terncode.store.jvm.JvmStoreFiles
import okhttp3.HttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Where the code goes is seen before it goes, and it goes nowhere else. The other end is a server of the test's own, on a port it was given. */
class PairingTest {
    @TempDir
    lateinit var directory: Path

    /** What was asked, with all of its body. */
    private val asked = CopyOnWriteArrayList<String>()

    @Volatile
    private var id = "env-1"

    @Volatile
    private var label = "Studio"

    /** Told before each answer to "who are you". */
    @Volatile
    private var onWho: (Int) -> Unit = {}
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
        createContext("/") { x ->
            val body = x.requestBody.readBytes().decodeToString()
            asked += "${x.requestMethod} ${x.requestURI} ${x.requestHeaders.values.flatten()} $body"
            val (status, text) = if (x.requestURI.path == "/.well-known/t3/environment") {
                onWho(asked.size)
                200 to """{"environmentId":"$id","label":"$label","orchestrationProtocolVersion":2,"serverVersion":"1.0"}"""
            } else 200 to """{"access_token":"TOKEN-SECRET","token_type":"DPoP","expires_in":3600,"scope":""}"""
            x.sendResponseHeaders(status, text.toByteArray().size.toLong())
            x.responseBody.use { it.write(text.toByteArray()) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}/"

    /** The test's own server and nothing else. */
    private val own = object : Hosts {
        override fun allows(url: HttpUrl) = url.toString() == base

        override fun link(input: String) = PairingLink.parse(input).also { if (!allows(it.base)) throw HostRefused() }
    }
    private val engine = NetEngine(ClientIdentity("test", "test", "0"))
    private val file = lazy { UserStore(JvmStoreFiles(directory.toFile()).openUser()) }
    private val store by file
    private val tokens = ConcurrentHashMap<String, String>()
    private val shelf = object : TokenShelf {
        override fun read(environmentId: String) = tokens[environmentId]
        override fun write(environmentId: String, token: String) {
            tokens[environmentId] = token
        }

        override fun delete(environmentId: String) {
            tokens.remove(environmentId)
        }
    }
    private val paired = CopyOnWriteArrayList<EnvironmentRecord>()

    @Volatile
    private var keys: () -> Unit = {}
    private val desk = PairingDesk(
        DeskPorts({ engine }, own, { store }, { shelf }, BackendKeys({ Rig.KEY }, { keys(); Rig.STORAGE }), { task -> Thread(task).start(); true }, { paired += it }, { _, _ -> }),
    )

    @AfterEach
    fun close() {
        server.stop(0)
        engine.close()
        if (file.isInitialized()) store.close()
    }

    private fun until(what: String, test: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!test()) {
            check(System.currentTimeMillis() < end) { "$what: ${desk.state.value}" }
            Thread.sleep(3)
        }
    }

    private val code = "SECRET-CODE-1"

    private fun look() {
        desk.look("${base}pair#token=$code")
        until("looked") { desk.state.value !is PairingState.Working }
    }

    @Test
    fun `the code is not sent before the user has seen where it goes`() {
        look()
        assertEquals(PairingState.Confirm("Studio", base.trimEnd('/'), encrypted = false, known = false), desk.state.value)
        assertEquals(1, asked.size)
        assertFalse(asked.any { code in it }, asked.toString())
        assertTrue(paired.isEmpty() && tokens.isEmpty())
        desk.confirm()
        until("paired") { desk.state.value is PairingState.Paired }
        assertTrue(asked.any { it.startsWith("POST") && code in it })
        assertEquals("env-1", paired.single().id)
        // Once.
        desk.confirm()
        Thread.sleep(100)
        assertEquals(1, asked.count { code in it })
        assertFalse("SECRET" in desk.state.value.toString() || "127.0.0.1" in PairingState.Confirm("a", base, false, false).toString())
    }

    @Test
    fun `another machine than the one that was shown never gets the code`() {
        look()
        id = "env-2"
        desk.confirm()
        until("refused") { desk.state.value is PairingState.Failed }
        assertEquals("Another machine answered than the one that was shown. The code was not sent.", (desk.state.value as PairingState.Failed).words)
        assertFalse(asked.any { code in it })
        assertTrue(paired.isEmpty())
    }

    @Test
    fun `whoever leaves the screen has not agreed`() {
        onWho = { desk.reset() }
        desk.look("${base}pair#token=$code")
        until("asked") { asked.isNotEmpty() }
        Thread.sleep(200)
        assertEquals(PairingState.Ready, desk.state.value)
        desk.confirm()
        Thread.sleep(100)
        assertFalse(asked.any { code in it })
        onWho = {}
        look()
        desk.reset()
        desk.confirm()
        Thread.sleep(100)
        assertFalse(asked.any { code in it })
    }

    @Test
    fun `without the keys the code is not spent`() {
        keys = { throw java.security.KeyStoreException("gone") }
        look()
        desk.confirm()
        until("failed") { desk.state.value is PairingState.Failed }
        assertEquals(PairingState.Failed("The phone's keys cannot be used.", keys = true), desk.state.value)
        assertFalse(asked.any { code in it })
    }

    @Test
    fun `nothing is sent to an address that is not allowed, in neither step`() {
        assertThrows(HostRefused::class.java) { desk.lookNow("http://192.0.2.1:9/pair#token=$code") }
        assertThrows(HostRefused::class.java) { desk.pairNow(PairingDesk.Found(PairingLink.parse("http://192.0.2.1:9/pair#token=$code"), "env-1", "x")) }
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `what the other end calls itself is shown as plain letters`() {
        assertEquals("Studio", PairingDesk.shown("  Stu‮dio\n "))
        assertEquals("T3 Code", PairingDesk.shown("​‮"))
        assertEquals(60, PairingDesk.shown("x".repeat(500)).length)
        label = "Stu\\u202edio"
        look()
        assertEquals("Studio", (desk.state.value as PairingState.Confirm).machine)
        id = ""
        assertThrows(ConnectFailure::class.java) { desk.lookNow("${base}pair#token=$code") }
    }

    // A machine that is known

    private fun found(address: String, label: String = "Studio") = PairingDesk.Found(PairingLink.parse("${address}pair#token=ABCD"), "env", label)

    @Test
    fun `a machine that is paired again gains an address and keeps the rest`() {
        val known = EnvironmentRecord("env", "Old", """[{"address":"http://127.0.0.1:4783/","source":"direct"},{"address":"https://192.0.2.9:9/","source":"connect:a"}]""", tint = 3, isEnabled = false, descriptor = MachineRecord("{}", "1", "r"))
        val next = PairingDesk.merged(known, found("https://192.0.2.1:9/"), MachineRecord(serverVersion = "2"), 7)
        assertEquals(listOf("https://192.0.2.1:9/" to "direct", "http://127.0.0.1:4783/" to "direct", "https://192.0.2.9:9/" to "connect:a"), dev.terncode.net.Routes.decode(next.routesJson).map { it.address to it.source })
        assertEquals(listOf("Studio", 3L, true, MachineRecord("{}", "2", "r")), listOf(next.label, next.tint, next.isEnabled, next.descriptor))
        val twice = PairingDesk.merged(next, found("https://192.0.2.1:9/"), MachineRecord(), 7)
        assertEquals(dev.terncode.net.Routes.decode(next.routesJson).map { it.address }, dev.terncode.net.Routes.decode(twice.routesJson).map { it.address }, "by its address, once")
        assertEquals(7L, PairingDesk.merged(null, found("https://192.0.2.1:9/"), MachineRecord(), 7).tint)
    }

    @Test
    fun `a machine that runs hears of its new pairing`() {
        val rig = Rig(directory.toFile()).bring()
        try {
            rig.until("ready") { rig.machine.isOnline }
            // Its address is not its own any more, and it is lost.
            rig.onSync { rig.machine.renew(rig.machine.record.copy(routesJson = "[]")) }
            rig.played.lose(comesBack = true)
            rig.until("no way") { rig.backend.inbox.environment("env")?.link?.problem == "Sign in to T3 again" }
            val before = rig.played.asked
            rig.backend.paired(rig.machine.record.copy(label = "New name", routesJson = """[{"address":"${HostPolicy.ORIGIN}","source":"direct"}]"""))
            rig.until("there again") { rig.machine.isOnline && rig.played.asked > before }
            rig.until("its name") { rig.backend.inbox.environment("env")?.name == "New name" }
            assertEquals("New name", rig.machine.name)
            // Switched off: no address of it may be spoken to.
            rig.onSync { rig.machine.renew(rig.machine.record.copy(isEnabled = false)) }
            assertTrue(rig.onSync { rig.machine.routes() }.isEmpty())
        } finally {
            rig.close()
        }
    }

    @Test
    fun `a file that did not open is opened again`() {
        val rig = Rig(directory.toFile())
        try {
            UserStore(JvmStoreFiles(directory.toFile()).openUser()).use { it.putEnvironment(EnvironmentRecord("late", "Late", """[{"address":"http://127.0.0.1:9/","source":"direct"}]""")) }
            rig.hasBrokenFile = true
            rig.backend.start()
            assertNull(rig.backend.inbox.environment("late"))
            rig.hasBrokenFile = false
            rig.backend.background(dev.terncode.store.LaunchScreen("inbox"))
            rig.backend.foreground()
            rig.until("there") { rig.backend.inbox.environment("late")?.link?.problem == "No address this build may use" }
        } finally {
            rig.close()
        }
    }

    @Test
    fun `a machine without a way is listed as long as it has messages, whatever was stored of it`() {
        fun put(isEnabled: Boolean, rows: Int) = UserStore(JvmStoreFiles(directory.toFile()).openUser()).use { store ->
            store.putEnvironment(EnvironmentRecord("gone", "Gone", "[]", isEnabled = isEnabled))
            if (rows > 0) store.outbox("gone").writeAll(listOf(dev.terncode.sync.outbox.OutboxRow(dev.terncode.sync.outbox.OutboxCommand("c", "t", "m", "{}"), "s")))
        }
        for ((isEnabled, rows) in listOf(false to 1, true to 1, true to 0, false to 0)) {
            put(isEnabled, rows)
            val icons = IconFiles(directory.resolve("project-icons").toFile())
            val icon = icons.place("gone", "/x/reef", null)
            assertTrue(icons.open(icon))
            icon.plain.writeText("icon")
            val rig = Rig(directory.toFile())
            try {
                rig.backend.load()
                rig.backend.start()
                rig.until("$isEnabled $rows") { rig.backend.inbox.state.value.environments.any { it.id == "gone" } == (rows > 0) }
            } finally {
                rig.close()
            }
            UserStore(JvmStoreFiles(directory.toFile()).openUser()).use { store ->
                assertEquals(rows > 0, store.environments().any { it.id == "gone" })
                assertEquals(rows > 0, icon.plain.exists())
                store.removeEnvironment("gone", emptyList())
                store.outbox("gone").readAll().forEach { store.outbox("gone").delete(it.command.commandId) }
            }
        }
    }
}
