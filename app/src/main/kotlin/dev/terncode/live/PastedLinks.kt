// The pairing forms are those T3 Code reads at 2fe9f932 (MIT, see NOTICE): packages/shared/src/remote.ts
// (`getPairingTokenFromUrl`, `readHostedPairingRequest`, `readPairingAppLink`) and the `/pair#token=` links its server prints
// (apps/server/src/startupAccess.ts, cliAuthFormat.ts).
package dev.terncode.live

import dev.terncode.connect.PairingLink
import dev.terncode.feature.inbox.PastedLink
import dev.terncode.feature.inbox.model.ThreadKey
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A link that came to the app on its own: shared from another app, opened, or pasted into the command bar. Pure. */
internal sealed interface Pasted {
    /** [link]: the pairing URL itself, unwrapped from an app link. Nothing of it is sent until the user confirms. */
    data class Pairing(val link: String) : Pasted

    data class Thread(val key: ThreadKey) : Pasted
}

internal object PastedLinks {
    /** What [text] is, when it is one link and nothing else. */
    fun of(text: String): Pasted? {
        val t = text.trim()
        if (t.isEmpty() || t.length > LONGEST || t.any { it.isWhitespace() }) return null
        pairing(t)?.let { return Pasted.Pairing(it) }
        return ThreadLinks.parse(t, null)?.let { Pasted.Thread(it) }
    }

    /** For the command bar. */
    fun offer(text: String): PastedLink? = when (of(text)) {
        is Pasted.Pairing -> PastedLink("Pair with this machine", "Pairing link")
        is Pasted.Thread -> PastedLink("Open the linked thread", "Thread link")
        null -> null
    }

    /**
     * A pairing link: T3's `…/pair#token=…` (or `?token=`, or the hosted `?host=…`), also inside a `t3code://pair` or
     * `tern://pair` link. Whether this build may go there is not asked here: the pairing screen asks it, in its words.
     */
    fun pairing(text: String): String? {
        val inner = appLink(text) ?: text
        val url = inner.toHttpUrlOrNull() ?: return null
        if (url.encodedPath.trimEnd('/') != "/pair") return null
        return inner.takeIf { runCatching { PairingLink.parse(it) }.isSuccess }
    }

    private fun appLink(text: String): String? {
        val match = APP_LINK.find(text) ?: return null
        return "http://x/?${match.groupValues[1]}".toHttpUrlOrNull()?.queryParameter("pairingUrl")?.trim()?.ifEmpty { null }
    }

    private val APP_LINK = Regex("^(?:t3code(?:-[a-z]+)?|tern)://pair/?\\?(.+)$")
    private const val LONGEST = 4096
}
