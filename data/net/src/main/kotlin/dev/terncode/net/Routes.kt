package dev.terncode.net

import dev.terncode.connect.PairingLink
import dev.terncode.sync.Route
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** In the order routes are tried. */
enum class RouteKind {
    Loopback, Lan, Tailnet, Public, Connect;

    val isNearby: Boolean get() = this == Lan || this == Tailnet

    companion object {
        fun of(base: HttpUrl): RouteKind = when (PairingLink.kindOf(base)) {
            PairingLink.Kind.LOOPBACK -> Loopback
            PairingLink.Kind.LAN -> Lan
            PairingLink.Kind.TAILNET -> Tailnet
            PairingLink.Kind.PUBLIC -> Public
        }
    }
}

/** [source]: `direct` for a pairing, `connect:<account>` for T3 Connect, so that signing out removes only its own. */
class KnownRoute(val address: String, val source: String = DIRECT) {
    /** An account's own route is a tunnel; what the machine told of its network ([Routes.learned]) is entered with the same account. */
    val kind: RouteKind? get() = address.toHttpUrlOrNull()?.let { RouteKind.of(it).takeIf { k -> source == DIRECT || k.isNearby } ?: RouteKind.Connect }

    val route: Route get() = Route("$source:$address", address, (kind ?: RouteKind.Connect).ordinal)

    companion object {
        const val DIRECT = "direct"
        private val CONNECT = Regex("(connect:[A-Za-z0-9_-]{1,64}):.*")

        /** `connect:<account>` of a route over T3 Connect; null for a pairing. */
        fun sourceOf(route: Route): String? = CONNECT.matchEntire(route.id)?.groupValues?.get(1)
    }
}

/** `env.routes_json`. */
object Routes {
    fun encode(routes: List<KnownRoute>): String = buildJsonArray {
        for (route in routes) addJsonObject {
            put("address", route.address)
            put("source", route.source)
        }
    }.toString()

    /** Routes that cannot be read, or that tokens must not travel, are left out. */
    fun decode(text: String): List<KnownRoute> {
        val list = runCatching { Json.parseToJsonElement(text) as JsonArray }.getOrNull() ?: return emptyList()
        return list.filterIsInstance<JsonObject>().mapNotNull { json -> KnownRoute(json.text("address") ?: return@mapNotNull null, json.text("source") ?: KnownRoute.DIRECT) }.filter(::isUsable)
    }

    private fun isUsable(route: KnownRoute): Boolean = route.address.toHttpUrlOrNull()?.let(PlainHttp::allows) == true

    /**
     * The addresses a machine says it has in its own networks (T3 `directEndpoints`; client-runtime connection/routes.ts
     * mergeLearnedRoutes at bd8b92385, MIT, see NOTICE), as ways in with what [stored] ones are entered with. They are not
     * stored: they go when the machine does not name them any more, or when the route they lean on goes. A pairing's token
     * travels a local network in the clear only if the user paired it that way; an account's is bound to the phone's key
     * and lasts an hour.
     */
    fun learned(stored: List<KnownRoute>, reported: List<String>): List<KnownRoute> {
        val pairings = stored.filter { it.source == KnownRoute.DIRECT }
        val isInClear = pairings.any { it.address.startsWith("http://", ignoreCase = true) && it.kind != RouteKind.Tailnet }
        val account = stored.firstOrNull { it.source != KnownRoute.DIRECT }?.source
        val there = stored.mapTo(HashSet()) { it.address }
        return reported.mapNotNull { text ->
            val url = text.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() && PlainHttp.allows(it) } ?: return@mapNotNull null
            val kind = RouteKind.of(url).takeIf { it.isNearby } ?: return@mapNotNull null
            val source = if (pairings.isNotEmpty() && (url.isHttps || kind == RouteKind.Tailnet || isInClear)) KnownRoute.DIRECT else account
            if (source == null || !there.add(url.toString())) null else KnownRoute(url.toString(), source)
        }
    }

    fun inOrder(routes: List<KnownRoute>): List<Route> = routes.filter(::isUsable).sortedBy { it.kind }.map { it.route }
}
