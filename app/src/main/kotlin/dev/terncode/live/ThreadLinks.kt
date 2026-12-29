// Links to threads as T3 Code packages/shared/src/threadLinks.ts at 58a4e59 writes and reads them (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.inbox.model.ThreadKey
import java.net.URLDecoder
import java.net.URLEncoder

internal object ThreadLinks {
    private const val HOSTED = "https://app.t3.codes/threads/"
    private const val V1 = "t3-thread://v1/"
    private const val V2 = "t3-thread://v2/"
    private val UNSAFE = Regex("[\\s<>\\\\\\p{Cc}]")
    private val LABEL = Regex("[\\[\\]\\\\\\r\\n]")
    private val BLANKS = Regex("\\s+")

    /** Opens the thread from anywhere. */
    fun hosted(key: ThreadKey): String = "$HOSTED${segment(key.environmentId)}/${segment(key.threadId)}"

    /** How a thread is named for the agent: a markdown link in T3's own scheme. */
    fun mention(key: ThreadKey, title: String): String {
        val href = if ('/' in key.environmentId || UNSAFE.containsMatchIn(key.environmentId + key.threadId)) hosted(key) else "$V2${key.environmentId}/${key.threadId}"
        val to = if ('(' in href || ')' in href) "<$href>" else href
        val label = BLANKS.replace(LABEL.replace(title, " "), " ").trim()
        return if (label.isEmpty()) "<$href>" else "[$label]($to)"
    }

    /** Null for what is no link to a thread. A v1 link names no machine: it is that of the message, [here]. */
    fun parse(href: String, here: String?): ThreadKey? = when {
        href.startsWith(HOSTED) -> pair(href.removePrefix(HOSTED).substringBefore('?').substringBefore('#'))?.let { (a, b) -> decoded(a)?.let { e -> decoded(b)?.let { t -> ThreadKey(e, t) } } }
        href.startsWith(V2) -> pair(href.removePrefix(V2))?.let { (a, b) -> ThreadKey(a, b) }
        href.startsWith(V1) -> href.removePrefix(V1).takeIf { it.isNotEmpty() }?.let { t -> here?.let { ThreadKey(it, t) } }
        else -> null
    }

    private fun pair(path: String): Pair<String, String>? {
        val slash = path.indexOf('/')
        if (slash <= 0 || slash == path.lastIndex) return null
        return path.substring(0, slash) to path.substring(slash + 1)
    }

    private fun decoded(s: String): String? = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** Also what a sentence could end with is written out, so that its full stop is never taken for a part of an id. */
    private fun segment(id: String): String = URLEncoder.encode(id, "UTF-8").replace("+", "%20").replace(".", "%2E").replace("*", "%2A")
}
