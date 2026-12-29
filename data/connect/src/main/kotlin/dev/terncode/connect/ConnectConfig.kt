// Host decoding and URL rules ported from pingdotgg/t3code packages/shared/src/relayAuth.ts and relayUrl.ts @58a4e59 (MIT, NOTICE).
package dev.terncode.connect

import java.util.Base64
import java.util.Properties
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The three public values T3 Connect needs, and the two hosts that follow from them. */
class ConnectConfig(publishableKey: String, val jwtTemplate: String, relay: String) {
    val clerkUrl: HttpUrl = clerkUrl(publishableKey)
    val relayUrl: HttpUrl = secureOrigin(relay)

    /** What T3 calls the issuer: no trailing slash. The relay compares `resource` with it literally. */
    val relayIssuer: String = relayUrl.toString().trimEnd('/')

    /** Fakes on loopback. Never true for the packaged values. */
    val isLoopback: Boolean = relayUrl.isLoopback()

    init {
        require(jwtTemplate.matches(Regex("[A-Za-z0-9_-]+"))) { "JWT template name" }
        require(clerkUrl.isLoopback() == relayUrl.isLoopback()) { "one host on loopback, the other not" }
    }

    companion object {
        fun packaged(): ConnectConfig {
            val p = Properties()
            checkNotNull(ConnectConfig::class.java.getResourceAsStream("/connect.properties")).use(p::load)
            return ConnectConfig(p.getProperty("clerk.publishableKey"), p.getProperty("clerk.jwtTemplate"), p.getProperty("relay.url"))
        }

        fun clerkUrl(publishableKey: String): HttpUrl {
            require(publishableKey.startsWith("pk_live_") || publishableKey.startsWith("pk_test_")) { "publishable key" }
            val host = String(Base64.getDecoder().decode(publishableKey.split("_").drop(2).joinToString("_")), Charsets.UTF_8).removeSuffix("$")
            require(host.isNotEmpty() && host.none { it in "/@?#\\ " }) { "publishable key host" }
            val https = requireNotNull("https://$host".toHttpUrlOrNull()) { "publishable key host" }
            return if (https.isLoopback()) requireNotNull("http://$host".toHttpUrlOrNull()) else https
        }

        /** HTTPS, or plain HTTP on loopback; an origin and nothing else. */
        fun secureOrigin(text: String): HttpUrl {
            val url = requireNotNull(text.trim().toHttpUrlOrNull()) { "not a URL" }
            require(url.isHttps || url.isLoopback()) { "HTTPS only" }
            require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null && url.encodedPath == "/") { "origin only" }
            return url
        }
    }
}

/** This PC under any of its own names: all of 127.0.0.0/8, the unspecified addresses, and `localhost` names. */
fun HttpUrl.isLoopback(): Boolean {
    val name = host.removeSuffix(".").lowercase()
    return name == "localhost" || name.endsWith(".localhost") || name == "::1" || name == "::" || name == "0.0.0.0" ||
        name.startsWith("127.") && name.split('.').let { it.size == 4 && it.all { part -> part.toIntOrNull() in 0..255 } }
}

/** Scheme, host and port, as one text. */
fun HttpUrl.origin() = "$scheme://$host:$port"
