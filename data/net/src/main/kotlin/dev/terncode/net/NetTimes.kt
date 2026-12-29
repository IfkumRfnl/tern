package dev.terncode.net

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Response

/**
 * Where the time of the network goes, for the app's log while it listens. No address, no query, no content: a path, a
 * method's name, milliseconds and sizes.
 */
object NetTimes {
    @Volatile
    var sink: ((String) -> Unit)? = null

    val isOn: Boolean get() = sink != null

    /** For HTTP clients besides the engine's. */
    val listeners: EventListener.Factory get() = TimedCalls.factory

    inline fun note(line: () -> String) {
        sink?.invoke(line())
    }
}

/** The steps of each HTTP call and socket upgrade. */
internal class TimedCalls : EventListener() {
    private var start = 0L
    private var dns = 0L
    private var connect = 0L
    private var tls = 0L
    private var dnsMs = -1L
    private var connectMs = -1L
    private var tlsMs = -1L
    private var headersMs = -1L
    private var protocol = "?"
    private var fresh = false

    private fun ms(from: Long) = (System.nanoTime() - from) / 1_000_000

    override fun callStart(call: Call) {
        start = System.nanoTime()
    }

    override fun dnsStart(call: Call, domainName: String) {
        dns = System.nanoTime()
    }

    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<java.net.InetAddress>) {
        dnsMs = ms(dns)
    }

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        connect = System.nanoTime()
        fresh = true
    }

    override fun secureConnectStart(call: Call) {
        tls = System.nanoTime()
    }

    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        tlsMs = ms(tls)
    }

    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        connectMs = ms(connect)
    }

    override fun connectionAcquired(call: Call, connection: Connection) {
        protocol = connection.protocol().toString()
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        headersMs = ms(start)
        // A socket's call ends only with the socket.
        if (response.code == SWITCHING) tell(call, "upgraded")
    }

    override fun callEnd(call: Call) = tell(call, "ok")

    override fun callFailed(call: Call, ioe: IOException) = tell(call, "failed")

    override fun canceled(call: Call) = tell(call, "cancelled")

    private fun tell(call: Call, how: String) = NetTimes.note {
        val url = call.request().url
        val host = Integer.toHexString(url.host.hashCode() and 0xffff)
        "http ${call.request().method} ${shown(url.encodedPathSegments)} host=$host $how total=${ms(start)} headers=$headersMs " +
            (if (fresh) "new dns=$dnsMs connect=$connectMs tls=$tlsMs" else "reused") + " $protocol"
    }

    companion object {
        private const val SWITCHING = 101

        /** The first two parts only: an asset's address carries a signed claim with the file's path in it. */
        private fun shown(parts: List<String>): String = "/" + parts.take(2).joinToString("/") + if (parts.size > 2) "/…" else ""
        val factory = Factory { if (NetTimes.isOn) TimedCalls() else NONE }
    }
}
