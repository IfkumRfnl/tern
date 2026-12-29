// Ported from T3 Code packages/contracts/src/pullRequest.ts (PullRequestUnavailableError.message,
// PullRequestOperationError.message) and apps/mobile/src/features/pull-requests/PullRequestPresentation.tsx
// (PullRequestReadStatus) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import dev.terncode.calls.Answer
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import kotlinx.serialization.json.JsonObject

/**
 * A host's no, as T3 says it. T3's errors carry their words in a getter that does not travel, so the machine sends only the
 * tag and the fields; without this the page read "PullRequestUnavailableError".
 */
internal object PullTrouble {
    /** T3's words for a pull request error, or null for another kind of error. */
    fun of(error: JsonObject?): String? = when (error?.text("_tag")) {
        "PullRequestUnavailableError" -> unavailable(error)
        "PullRequestOperationError" -> error.text("detail")?.let { "Pull request operation ${error.text("operation").orEmpty()} failed: $it" }
        else -> null
    }

    private fun unavailable(e: JsonObject): String? {
        val requirement = e.text("requirement")?.trim()?.ifEmpty { null }
        return when (e.text("reason")) {
            "cli-missing" -> requirement ?: "The tool this host is read through is not installed or set up."
            "cli-unauthenticated" -> requirement ?: "This host has no working credentials."
            "provider-unsupported" -> "Change requests cannot be browsed for this project's host yet."
            "repository-without-project" -> e.text("host")?.let { "No project in T3 Code is on $it. Add any $it project to read its change requests." }
                ?: "${e.text("repository") ?: "This repository"} is not a project in T3 Code. Add it as a project to read its change requests."
            else -> null
        }
    }

    /** The page's own failure: T3's title, then why. */
    fun page(answer: Answer, machine: String, terms: Terms = Terms.PULL): String {
        val why = said(answer, machine).orEmpty()
        return "Couldn't load this ${terms.singular}." + if (why.isEmpty()) "" else " $why"
    }
}

/** What to tell the user when it was not given: T3's words for a pull request error, else the machine's. */
internal fun said(answer: Answer, machine: String): String? =
    (answer as? Answer.Refused)?.let { PullTrouble.of(it.error) } ?: answer.trouble(machine)
