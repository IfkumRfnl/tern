// Follows T3 Code packages/shared/src/model.ts (trimMessageText, SLASH_COMMAND_PATTERN) at ec4afc4a9 (MIT, see NOTICE).
package dev.terncode.feature.composer.model

/** Command names allow any token without a second slash. */
private val SLASH_COMMAND = Regex("^/[^\\s/]+(?:\\s|$)")
private val LEADING_BLANK_LINES = Regex("^\\s*\\n")

/**
 * The words as they are sent. Before further lines, the first line's indentation belongs to the code or outline they form,
 * so only leading blank lines go. A slash command only runs at the very start, so it is never indented.
 */
fun trimMessageText(text: String): String {
    val trimmed = LEADING_BLANK_LINES.replaceFirst(text, "").trimEnd()
    val body = trimmed.trimStart()
    return if ('\n' in trimmed && !SLASH_COMMAND.containsMatchIn(body)) trimmed else body
}
