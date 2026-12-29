// Ported from T3 Code packages/client-runtime/src/pullRequestLinkInput.ts (parsePullRequestReference) and the hosts'
// `checkoutCommandArgument` at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

/** A pull request's address in what somebody pasted: as it is, or in the command that checks it out. */
internal object PullReferences {
    private val COMMAND = Regex("^(?:gh\\s+(?:pr\\s+checkout|co)|glab\\s+mr\\s+checkout)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val QUOTED = Regex("^([\"'])(\\S+)\\1$")

    fun address(text: String): String? {
        val typed = text.trim()
        val argument = COMMAND.find(typed)?.groupValues?.get(1)?.trim()?.let { QUOTED.find(it)?.groupValues?.get(2) ?: it } ?: typed
        return argument.takeIf { it.none(Char::isWhitespace) && ChangeRequestLinks.parse(it) != null }
    }
}
