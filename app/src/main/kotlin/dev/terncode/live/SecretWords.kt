// Ported from T3 Code packages/client-runtime/src/secretRequest.ts (secretRequestPrivacyNote, secretRequestLink) at ab8fb2af9
// (MIT, see NOTICE).
package dev.terncode.live

/** What the card of a secret says. Never sees a value. */
internal object SecretWords {
    /** A `file` lets the agent's commands read the value, so its card must not promise more. */
    fun note(delivery: String?, isMany: Boolean): String = when {
        delivery != "file" -> "Stored securely, never shown to the agent"
        isMany -> "Kept out of chat, in private files this agent's commands can read for 24 hours"
        else -> "Kept out of chat, in a private file this agent's commands can read for 24 hours"
    }

    /** The page to get it from: the one the request names, else the only one its reason links to. */
    fun link(url: String?, reason: String): String? {
        if (url != null) return url.takeIf(::isPage)
        return LINK.findAll(reason).map { m -> m.groupValues.drop(1).dropLast(1).firstOrNull { it.isNotEmpty() } ?: bare(m.value) }.distinct().singleOrNull()?.takeIf(::isPage)
    }

    private fun isPage(url: String) = (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) && url.substringAfter("://").substringBefore('/').isNotEmpty()

    /** Without what ends a sentence; a `)` stays when the link opened it. */
    private fun bare(link: String): String {
        var l = link
        while (l.isNotEmpty() && l.last() in ".,;:!?)*_") {
            if (l.last() == ')' && l.count { it == ')' } <= l.count { it == '(' }) break
            l = l.dropLast(1)
        }
        return l
    }

    private val LINK = Regex("`(https?://[^`\\s]+)`|<(https?://[^>\\s]+)>|\\]\\((https?://(?:[^()\\s]|\\([^()\\s]*\\))+)\\)|(https?://[^\\s<>\"'`\\[\\]]+)", RegexOption.IGNORE_CASE)
}
