// The host rules are those of T3 Code packages/shared/src/hostClassification.ts at 58a4e59 (MIT, see NOTICE), made
// stricter: wildcard and benchmarking addresses are not local, and what a name resolves to is checked too.
package dev.terncode.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl

/**
 * Where tokens may travel without TLS: to this device, to private networks and to a tailnet. A name is only a promise, so
 * on the way to a name every address it resolves to has to be such an address as well.
 */
object PlainHttp {
    fun allows(url: HttpUrl): Boolean = url.isHttps || allowsHost(url.host)

    fun allowsHost(host: String): Boolean {
        val name = host.lowercase().removeSurrounding("[", "]").trimEnd('.')
        if (name.isEmpty()) return false
        return literal(name)?.let(::allowsAddress) ?: isLocalName(name)
    }

    private fun isLocalName(name: String): Boolean = LOCAL_SUFFIXES.any { name.endsWith(it) } || name == "home.arpa" || ('.' !in name && ':' !in name)

    /** The address a host is written as; null for a name. Never asks the network. */
    private fun literal(name: String): InetAddress? {
        val isAddress = ':' in name || (name.split('.').let { p -> p.size == 4 && p.all { it.toIntOrNull() in 0..255 } })
        return if (isAddress) runCatching { InetAddress.getByName(name) }.getOrNull() else null
    }

    fun allowsAddress(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> allowsV4(address.address)
        is Inet6Address -> allowsV6(address.address)
        else -> false
    }

    private fun allowsV4(b: ByteArray): Boolean {
        val first = b[0].toInt() and 0xff
        val second = b[1].toInt() and 0xff
        return when (first) {
            10, 127 -> true
            100 -> second in 64..127 // shared address space, which tailnets use
            169 -> second == 254
            172 -> second in 16..31
            192 -> second == 168
            else -> false
        }
    }

    private fun allowsV6(b: ByteArray): Boolean {
        val isLoopback = b.dropLast(1).all { it.toInt() == 0 } && b[15].toInt() == 1
        val first = b[0].toInt() and 0xff
        val isLinkLocal = first == 0xfe && (b[1].toInt() and 0xc0) == 0x80
        return isLoopback || isLinkLocal || (first and 0xfe) == 0xfc // unique local, a tailnet's fd7a:115c:a1e0::/48 too
    }

    /** For the client that speaks plain HTTP. */
    class LocalOnlyDns(dns: Dns = Dns.SYSTEM) : Dns {
        private val away = AwayDns(dns)

        override fun lookup(hostname: String): List<InetAddress> =
            away.lookup(hostname).filter(::allowsAddress).ifEmpty { throw UnknownHostException("not a local address") }
    }

    /** This device is meant only by its own name. Any other that leads here is not the machine it says it is. Addresses are never looked up. */
    class AwayDns(private val dns: Dns = Dns.SYSTEM) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val name = hostname.lowercase().trimEnd('.')
            val found = dns.lookup(hostname)
            if (name == "localhost" || name.endsWith(".localhost")) return found
            return found.filterNot { it.isLoopbackAddress || it.isAnyLocalAddress }.ifEmpty { throw UnknownHostException("leads to this device") }
        }
    }

    private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".home.arpa", ".ts.net")
}
