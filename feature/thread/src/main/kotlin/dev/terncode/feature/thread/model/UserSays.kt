// Ported from T3 Code packages/client-runtime/src/userMessage.ts (`resolveUserMessagePresentation`,
// `IDLE_COMPACTION_TITLES`, `IDLE_COMPACTING_LABELS`), packages/contracts/src/orchestrationV2.ts (`idleCompactionOf`,
// `isCompactionCommandMessage`), packages/shared/src/composerContextReferences.ts (`isAttachmentOnlyBootstrapPrompt`) and
// packages/shared/src/usageFormat.ts (`formatTokens`) at 2fe9f932, MIT, see NOTICE.
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.model.T3Tools.text
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.UserMessageItem
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.math.RoundingMode

/** Who a message of the user's side is from, and the words people see of it. [shown]: with the lines it quotes ([FileQuotes]). */
internal class UserSays(val text: String, val from: From, val scheduledTaskId: String? = null, val guest: String? = null, val sender: SenderMark? = null, val steer: String? = null, val shown: String = text) {
    enum class From { User, Automation, Agent, T3Code, Guest }

    /** Automations and other agents' messages fold behind a line, as T3 folds them. */
    val folds: Boolean get() = from == From.Automation || from == From.Agent

    companion object {
        fun of(item: UserMessageItem): UserSays {
            val context = item.context?.let { raw -> if (raw.text.length > MOST) null else runCatching { raw.parse() }.getOrNull() } as? JsonObject
            val guest = context?.get("guest") as? JsonObject
            if (guest != null) return UserSays((guest["text"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty(), From.Guest, guest = guest.text("name") ?: "Guest")
            item.scheduledTaskId?.takeIf { it.isNotEmpty() }?.let { return UserSays(item.text, From.Automation, scheduledTaskId = it) }
            val legacy = LEGACY_AUTOMATION.find(item.text)?.takeIf { it.range.first == 0 }
            if (legacy != null) {
                val task = LEGACY_ID.matchEntire(item.messageId)?.groupValues?.get(1)
                if (task != null || item.createdBy == "agent") return UserSays(item.text.substring(legacy.value.length), From.Automation, scheduledTaskId = task)
            }
            val text = if (isAttachmentOnly(item.text)) "" else item.text
            if (item.createdBy != "agent") return UserSays(text, From.User, steer = steerBadge(item), shown = FileQuotes.shown(text, context))
            if (item.creationSource == "server") return UserSays(text, From.T3Code)
            return UserSays(text, From.Agent, sender = senderOf(item))
        }

        private fun senderOf(item: UserMessageItem): SenderMark? {
            val linked = item.linkedSender?.let { runCatching { it.parse() }.getOrNull() } as? JsonObject
            val thread = linked?.text("threadId")
            if (thread != null) return SenderMark(thread, linked.text("environmentId"), linked.text("title"))
            return item.senderThreadId?.takeIf { it.isNotEmpty() }?.let { SenderMark(it) }
        }

        /** T3 `resolveUserMessageDelivery` with `resolveUserMessageIntentBadge` (userMessage.ts at bd8b92385): what became of a message that was sent into the running turn, or whose turn could not start. */
        fun steerBadge(item: UserMessageItem): String? {
            val steers = item.inputIntent == "steer" || item.inputIntent == "promoted_queued_to_steer"
            if (item.status == ItemStatus.Failed) return if (steers) "Steer · Not sent" else "Not sent"
            if (!steers) return null
            return when (item.status) {
                ItemStatus.Cancelled -> "Steer · Cancelled"
                ItemStatus.Pending -> "Steer · not read yet"
                else -> "Steer"
            }
        }

        /** The agent needs words to start a turn; people sent only the files. Claude's ultrathink puts its word first. */
        fun isAttachmentOnly(text: String) = text.replace(ULTRATHINK, "") == ATTACHMENT_ONLY

        /** A prompt that only asks the provider to compact: its turn is the compaction itself. */
        fun isCompactCommand(item: UserMessageItem) = item.text.trim().lowercase() == "/compact" && item.attachments.isEmpty()

        /** `idleCompactionOf`: why T3 Code sent this `/compact` on its own; null for one someone asked for. */
        fun idleCompactionOf(item: UserMessageItem): String? {
            if (!isCompactCommand(item)) return null
            item.idleCompaction?.let { return it }
            return if (item.createdBy == "agent" && item.creationSource == "server") "beforeCacheExpires" else null
        }

        fun idleTitle(reason: String): String = if (reason == "onReturn") "Context compacted before sending" else "Auto-compacted before cache expiry"

        fun idleCompacting(reason: String): String = if (reason == "onReturn") "Compacting…" else "Compacting before the cache expires…"

        /** `formatTokens`: 549K, 16.8K, 1.25M. */
        fun tokens(value: Long): String {
            if (value in -999..999) return value.toString()
            var scaled = value / 1e3
            var unit = 0
            while (Math.abs(trim(scaled).toDouble()) >= 1e3 && unit < SUFFIXES.size - 1) {
                scaled /= 1e3
                unit++
            }
            return trim(scaled) + SUFFIXES[unit]
        }

        private fun trim(value: Double): String {
            val abs = Math.abs(value)
            val digits = if (abs >= 100) 0 else if (abs >= 10) 1 else 2
            val fixed = BigDecimal(value).setScale(digits, RoundingMode.HALF_UP).toPlainString()
            return fixed.replace(ZEROS, "")
        }

        private val SUFFIXES = listOf("K", "M", "B", "T")
        private val ZEROS = Regex("\\.0+$")
        private const val ATTACHMENT_ONLY = "[User attached one or more files without additional text. Respond using the conversation context and the attached files.]"
        private val ULTRATHINK = Regex("^Ultrathink:\\s*", RegexOption.IGNORE_CASE)
        private val LEGACY_AUTOMATION = Regex("\\[Triggered by schedule task: [^\\r\\n]+]\\r?\\n\\r?\\n")
        private val LEGACY_ID = Regex("scheduled-task-message:(.+):\\d+:(?:scheduled|manual)")
        private const val MOST = 1 shl 20
    }
}
