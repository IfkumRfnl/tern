package dev.terncode.sync.thread

import dev.terncode.protocol.model.AppThread
import dev.terncode.protocol.model.RawJson
import dev.terncode.sync.parseOrNull
import java.net.URI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * `thread.pull-request-link-updated` carries one link. T3's function for it is not in the checkout at 58a4e59
 * (`@t3tools/source-control-core`), so this follows the key of `threadPullRequest.ts`: the link with the same host,
 * repository and number is replaced; a link that is not there is not added. A thread without links can have one from
 * before there were several (`linkedPullRequest`), whose host is that of its address.
 */
internal object PullRequestLinks {
    /** The new links, or null when nothing changes. */
    fun updated(thread: AppThread, link: RawJson): RawJson? {
        val new = link.parseOrNull() as? JsonObject ?: return null
        val key = key(new) ?: return null
        val links = thread.pullRequests?.parseOrNull() as? JsonArray ?: JsonArray(emptyList())
        if (links.isEmpty()) return RawJson("[${link.text}]").takeIf { legacyKey(thread.linkedPullRequest) == key }
        if (links.none { key(it) == key }) return null
        return RawJson(JsonArray(links.map { if (key(it) == key) new else it }).toString())
    }

    private fun key(link: JsonElement): List<String>? =
        (link as? JsonObject)?.let { o -> key(o.text("host"), o) }

    private fun key(host: String?, link: JsonObject): List<String>? {
        return listOf(host ?: return null, link.text("repository") ?: return null, link.text("number") ?: return null).map { it.lowercase() }
    }

    private fun legacyKey(link: RawJson?): List<String>? {
        val legacy = link?.parseOrNull() as? JsonObject ?: return null
        val host = try {
            legacy.text("url")?.let { URI(it).host }
        } catch (_: java.net.URISyntaxException) {
            null
        }
        return key(host, legacy)
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
}
