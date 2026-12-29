package dev.terncode.net

import dev.terncode.connect.ConnectFailure
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlainHttpTest {
    private val identity = ClientIdentity("test", "test", "0")

    @Test
    fun `loopback, private and tailnet addresses may be spoken to without TLS`() {
        for (host in listOf(
            "127.0.0.1", "127.8.9.1", "localhost", "a.localhost", "[::1]", "10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.1", "192.168.1.20", "169.254.3.4",
            "100.64.0.1", "100.127.255.254", "desk.tail1234.ts.net", "[fd7a:115c:a1e0::1]", "[fc00::1]", "[fdff::1]", "[fe80::1]", "[febf::1]", "desk", "desk.local", "nas.home.arpa",
            "[::ffff:192.168.1.1]",
        )) assertTrue(PlainHttp.allows("http://$host:9/".toHttpUrl()), host)
    }

    @Test
    fun `nothing else may`() {
        for (host in listOf(
            "8.8.8.8", "1.1.1.1", "11.0.0.1", "9.255.255.255", "172.15.0.1", "172.32.0.1", "192.167.1.1", "192.169.0.1", "100.63.255.255", "100.128.0.1", "169.253.0.1", "128.0.0.1",
            "0.0.0.0", "198.18.0.1", "224.0.0.1", "255.255.255.255", "203.0.113.5", "[2001:db8::1]", "[2606:4700::1]", "[::]", "[fe00::1]", "[fec0::1]", "[::ffff:8.8.8.8]", "[64:ff9b::a00:1]",
            "example.com", "ts.net.example.com", "localhost.example.com", "evil-ts.net", "xlocal.com", "192.168.1.1.example.com", "a.local.com", "127.0.0.1.nip.io",
        )) assertFalse(PlainHttp.allows("http://$host/".toHttpUrl()), host)
        assertTrue(PlainHttp.allows("https://example.com/".toHttpUrl()))
    }

    @Test
    fun `a name that looks local is not followed to an address that is not`() {
        fun dns(vararg addresses: String) = PlainHttp.LocalOnlyDns(object : Dns {
            override fun lookup(hostname: String) = addresses.map(InetAddress::getByName)
        })
        assertEquals(listOf(InetAddress.getByName("192.168.1.2")), dns("8.8.8.8", "192.168.1.2").lookup("desk"))
        assertThrows(UnknownHostException::class.java) { dns("8.8.8.8").lookup("desk.local") }
        assertThrows(UnknownHostException::class.java) { dns("2606:4700::1").lookup("desk.tail.ts.net") }
        // This device is asked only by its own name: what listens here is not the machine that was paired.
        assertThrows(UnknownHostException::class.java) { dns("127.0.0.1").lookup("desk.local") }
        assertThrows(UnknownHostException::class.java) { dns("::1", "127.8.8.8").lookup("desk") }
        assertEquals(listOf(InetAddress.getByName("192.168.1.2")), dns("127.0.0.1", "192.168.1.2").lookup("desk"))
        for (own in listOf("localhost", "LOCALHOST.", "a.localhost")) assertEquals(listOf(InetAddress.getByName("127.0.0.1")), dns("127.0.0.1").lookup(own))
        val away = PlainHttp.AwayDns(object : Dns {
            override fun lookup(hostname: String) = listOf("127.0.0.1", "0.0.0.0", "8.8.8.8").map(InetAddress::getByName)
        })
        assertEquals(listOf(InetAddress.getByName("8.8.8.8")), away.lookup("example.com"))
        // The numbers some systems read as an address: 8.8.8.8 written as one.
        assertThrows(UnknownHostException::class.java) { dns("8.8.8.8").lookup("134744072") }
    }

    @Test
    fun `the engine refuses such an address before it makes a connection, and again at the last moment`() {
        NetEngine(identity).use { engine ->
            val failure = assertThrows(ConnectFailure::class.java) { engine.client("http://example.com/".toHttpUrl()) }
            assertEquals("host_not_allowed", failure.code)
            val guarded = engine.client("https://example.invalid/".toHttpUrl())
            val late = assertThrows(IOException::class.java) { guarded.newCall(Request.Builder().url("http://example.invalid/").build()).execute() }
            assertTrue("plain" in late.message.orEmpty())
        }
    }

    @Test
    fun `a redirect is not followed, no proxy is used, and one client is shared`() {
        FakeMachine().use { other ->
            FakeMachine().use { machine ->
                machine.handler = { Told(302, "{}", mapOf("location" to "${other.base}x")) }
                NetEngine(identity).use { engine ->
                    val client = engine.client(machine.base.toHttpUrl())
                    client.newCall(Request.Builder().url(machine.base).build()).execute().use { assertEquals(302, it.code) }
                    assertEquals(0, other.asked.size)
                    assertEquals(java.net.Proxy.NO_PROXY, client.proxy)
                    val secure = engine.client("https://example.invalid/".toHttpUrl())
                    assertTrue(secure.connectionPool === client.connectionPool && secure.dispatcher === client.dispatcher)
                }
            }
        }
    }

    @Test
    fun `the client is not built on the main thread`() {
        val main = Thread.currentThread()
        NetEngine(identity, isMainThread = { Thread.currentThread() === main }).use { engine ->
            assertThrows(IllegalStateException::class.java) { engine.client("http://127.0.0.1/".toHttpUrl()) }
            val built = java.util.concurrent.CompletableFuture<Boolean>()
            engine.io { built.complete(runCatching { engine.client("http://127.0.0.1/".toHttpUrl()) }.isSuccess) }
            assertTrue(built.get())
        }
    }
}
