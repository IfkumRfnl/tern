package dev.terncode.feature.inbox.model

import dev.terncode.design.text.PlainText

/**
 * May the row offer Allow? Only when the second line shows the entire command. [width] is the room in pixels of that
 * line, [measure] the width of a text drawn in its font.
 */
fun commandFits(command: String, width: Float, measure: (String) -> Float): Boolean =
    command.length <= LONGEST && PlainText.lineShowsItself(command) && measure("$COMMAND_MARK$command") <= width

/** What the row draws before a command. */
const val COMMAND_MARK = "$ "

/** No phone shows more on a line; the check stays cheap for a command of many kilobytes. */
private const val LONGEST = 400
