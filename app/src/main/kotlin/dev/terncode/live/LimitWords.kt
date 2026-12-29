// The request follows T3 Code packages/shared/src/usageLimits.ts (CHATGPT_WORKSPACE_ADMIN_REQUEST) at 678a906e (MIT, see NOTICE).
package dev.terncode.live

/** What the usage limit card says, and offers beside its buttons. */
internal object LimitWords {
    /** ChatGPT's own limits, which older machines report as errors of the provider. */
    val CHATGPT = setOf("subscription_sharing_usage_limit_exceeded", "subscription_sharing_workplace_individual_usage_limit_exceeded")

    /** The line about time; [at] formats it for the user. */
    fun line(n: LimitNotice, at: (Long) -> String): String = when {
        n.retrying -> "Waiting to retry."
        n.shownAt == 0L -> "No reset time was reported. Send a message when your limit is available again."
        n.resumes && !n.passed -> "Goes on by itself ${at(n.shownAt)}."
        n.resumes -> "Goes on by itself in a moment."
        n.passed -> "Reset ${at(n.shownAt)}."
        else -> "Resets ${at(n.shownAt)}."
    }

    private const val WORKSPACE = "subscription_sharing_workplace_individual_usage_limit_exceeded"

    /** OpenAI's partner guidelines fix this wording; the user sends it to their admin. */
    private const val ADMIN_REQUEST = "I've reached the limit for using my ChatGPT plan in T3 Code. Could you increase our workspace's usage limits so I can continue?\n\nGo to admin.openai.com → Workspace → Usage limits. Thank you!"

    fun adminRequest(code: String?): String? = if (code == WORKSPACE) ADMIN_REQUEST else null
}
