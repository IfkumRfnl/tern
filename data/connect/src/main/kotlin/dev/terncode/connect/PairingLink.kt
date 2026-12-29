// Accepted forms ported from pingdotgg/t3code packages/shared/src/remote.ts @58a4e59 (MIT, NOTICE).
package dev.terncode.connect

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A pairing link taken apart: which machine, and the one-time code. */
class PairingLink(val base: HttpUrl, val credential: Secret) {
    enum class Kind { LOOPBACK, LAN, TAILNET, PUBLIC }

    val kind: Kind = kindOf(base)

    companion object {
        /** A pairing URL, a `t3code://pair` link, or T3's hosted `app.t3.codes/pair?host=` form. */
        fun parse(text: String): PairingLink {
            val unwrapped = APP_LINK.find(text.trim())?.let { match ->
                "http://x/?${match.groupValues[1]}".toHttpUrlOrNull()?.queryParameter("pairingUrl")
            } ?: text.trim()
            val url = unwrapped.toHttpUrlOrNull() ?: bad("not_a_link")
            val token = url.fragment?.let { "http://x/?$it".toHttpUrlOrNull()?.queryParameter("token") }?.ifBlank { null }
                ?: url.queryParameter("token")?.ifBlank { null } ?: bad("no_code_in_link")
            val host = url.queryParameter("host")?.ifBlank { null }
            val base = if (host == null) url else (if ("://" in host) host else "https://$host").toHttpUrlOrNull() ?: bad("bad_host")
            return PairingLink(origin(base), Secret(token.trim()))
        }

        fun origin(url: HttpUrl): HttpUrl = HttpUrl.Builder().scheme(url.scheme).host(url.host).port(url.port).build()

        fun kindOf(url: HttpUrl): Kind {
            val ip = url.host.split(".").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 4 && url.host.count { c -> c == '.' } == 3 }
            return when {
                url.isLoopback() -> Kind.LOOPBACK
                url.host.endsWith(".ts.net") || ip != null && ip[0] == 100 && ip[1] in 64..127 -> Kind.TAILNET
                ip != null && (ip[0] == 10 || ip[0] == 192 && ip[1] == 168 || ip[0] == 172 && ip[1] in 16..31 || ip[0] == 169 && ip[1] == 254) -> Kind.LAN
                url.host.endsWith(".local") || '.' !in url.host && ':' !in url.host || url.host.startsWith("fd") && ':' in url.host -> Kind.LAN
                else -> Kind.PUBLIC
            }
        }

        private val APP_LINK = Regex("^t3code(?:-[a-z]+)?://pair/?\\?(.+)$")

        private fun bad(reason: String): Nothing = throw ConnectFailure("pairing link", null, "bad_pairing_link", reason)
    }
}
