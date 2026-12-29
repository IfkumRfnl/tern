// The heads follow T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx at 2fe9f932 (`ThreadAutomationMessageRow`,
// `AgentMessageFoldHeader`, "Sent by T3 Code", `GuestMessageName`), MIT, see NOTICE.
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.markdown.Style

/**
 * The card of a message on the user's side, with what stands above it. A message the user did not type says whose it is
 * in a line at the top of its card; an automation's prompt and another agent's message fold behind that line.
 */
internal object UserCard {
    fun blocks(key: String, says: UserSays, files: List<AttachmentMark>, dividers: List<Divider>, open: Boolean = false): List<RBlock> {
        val card = Prose.user(key, says.shown, files, open, head(key, says, open))
        if (dividers.isEmpty()) return card
        val lines = dividers.mapIndexed { i, d -> NoteBlock(BlockKey(key, BlockKey.DIVIDER - i), if (i == 0) 0f else Gaps.ITEM, d.mark, RText.plain(d.text), d.bad, divides = true) }
        return lines + card.mapIndexed { i, b -> if (i == 0) b.placed(top = b.top + Gaps.BLOCK) else b }
    }

    /** Its time and copy. As T3, a message that is folded has none of it but the model it changed. */
    fun acts(key: String, piece: Piece.User, time: String, open: Boolean = false): ActsBlock? {
        val folds = piece.says.folds
        if (piece.switched == null && ((folds && !open) || (time.isEmpty() && piece.says.steer == null))) return null
        return ActsBlock(
            BlockKey(key, BlockKey.ACTS), 0f, piece.item.messageId, time, user = true, switched = piece.switched.orEmpty(),
            badge = piece.says.steer.orEmpty(), sender = if (folds && open) piece.says.sender else null,
        )
    }

    /** "Review the diff" of an agent's thread, "Automation" with its prompt, "Sent by T3 Code", "Ada · Guest". */
    fun head(key: String, says: UserSays, open: Boolean = false): RBlock? {
        val at = BlockKey(key, BlockKey.HEAD)
        return when (says.from) {
            UserSays.From.User -> null
            UserSays.From.T3Code -> words(at, RText.plain("Sent by T3 Code"))
            UserSays.From.Guest -> words(at, guest(says.guest ?: "Guest"))
            UserSays.From.Automation -> SenderBlock(at, 0f, "Automation", firstLine(says.text), null, open)
            UserSays.From.Agent -> SenderBlock(at, 0f, says.sender?.title?.trim()?.ifEmpty { null } ?: "Agent", firstLine(says.text), says.sender, open)
        }
    }

    private fun words(key: BlockKey, text: RText) = TextBlock(key, 0f, TextRole.Body, text, Nest.NONE)

    private fun guest(name: String): RText {
        val text = "$name · Guest"
        return RText(text, intArrayOf(name.length, Style.STRONG, -1, text.length, 0, -1), RText.NO_TARGETS)
    }

    /** As it reads, without the marks of its markdown. */
    private fun firstLine(text: String): String {
        val raw = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(LINE)
        val read = Prose.user("", raw, emptyList(), open = true).firstNotNullOfOrNull { (it as? TextBlock)?.text?.text?.ifBlank { null } }
        return oneLine(read ?: raw)
    }

    private const val LINE = 200
}
