// Ported from T3 Code packages/client-runtime/src/state/composerDispatch.ts (compactionBlocksSteering) and
// packages/contracts/src/orchestrationV2.ts (isCompactionCommandMessage) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer.model

/** A message as the steering rules read it. */
data class SteerMessage(val id: String, val text: String, val attachments: Int = 0)

private val COMPACT = Regex("^/compact(?:\\s|$)", RegexOption.IGNORE_CASE)

/** A prompt that only asks the provider to compact, so its turn is the compaction itself. */
fun isCompactionCommand(text: String, attachments: Int): Boolean = attachments == 0 && text.trim().lowercase() == "/compact"

/**
 * Automatic compaction takes steers only where the provider says a steer leaves it running; an explicit `/compact` never does.
 * [runMessageId] is the user message of the active run, null without one.
 */
fun compactionBlocksSteering(
    compactCommandIsActive: Boolean,
    compactionRunning: Boolean,
    steersDuringCompaction: Boolean,
    runMessageId: String?,
    hasRun: Boolean,
    messages: List<SteerMessage>,
): Boolean {
    if (compactCommandIsActive) return true
    if (!compactionRunning) return false
    if (!steersDuringCompaction) return true
    if (!hasRun) return false
    val message = messages.firstOrNull { it.id == runMessageId }
    return (message?.attachments ?: 0) == 0 && COMPACT.containsMatchIn(message?.text?.trim().orEmpty())
}
