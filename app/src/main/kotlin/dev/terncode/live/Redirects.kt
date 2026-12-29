// Ported from T3 Code packages/client-runtime/src/state/threadRequests.ts (declinePendingApprovals) and
// apps/mobile/src/features/threads/ThreadDetailScreen.tsx (declineBeforeDispatch) at 678a906e (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.RequestAnswer

/**
 * A message sent while approvals wait declines every one the provider can still answer: one left pending would block the
 * agent. The answers are stored before the message, and the outbox sends a thread's commands one at a time, in order. While
 * a question waits too, T3 declines nothing. [asked]: what the live thread asks, null when it is not live.
 */
internal fun declineFor(asked: List<PendingRequest>?, answer: (PendingRequest, RequestAnswer) -> Unit) {
    val all = asked ?: return
    if (all.any { it is QuestionsRequest }) return
    for (r in all) if (r is ApprovalRequest && r.offer.live) answer(r, RequestAnswer.Decided(Decision.Decline))
}
