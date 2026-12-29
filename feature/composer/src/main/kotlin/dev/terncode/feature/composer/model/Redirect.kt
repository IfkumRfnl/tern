// What Send does while an approval waits is ported from T3 Code apps/mobile/src/features/threads/ThreadDetailScreen.tsx
// (handleSendMessage's declineBeforeDispatch, the composer placeholder) at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.composer.model

/** The approval a message answers when it is sent now: T3 declines it first. Null when nothing waits, or its answer is given. */
fun redirected(state: ComposerState): ApprovalRequest? =
    (state.thread.request as? ApprovalRequest)?.takeIf { !state.isNew && answerable(it) }

/** T3's placeholder while an approval waits; null for the usual one. */
fun redirectHint(r: ApprovalRequest?): String? = when {
    r == null -> null
    r.offer.feedback -> "Send feedback to decline this request"
    else -> "Send a message to decline and redirect the agent"
}

/** T3: a redirect steers the waiting turn instead of queueing behind it. */
fun redirectMode(activity: RunActivity): SendMode = if (activity.running && activity.canSteer) SendMode.Steer else sendMode(activity)

/** T3's refusal: feedback is words only. */
const val FEEDBACK_WORDS_ONLY = "Send approval feedback without attachments or added context."
