// The sheet of a quote is ported from T3 Code apps/mobile/src/components/AssistantCitationSheet.tsx (contextBefore,
// contextAfter, the comment, "Go to message", "Copy quote", "Remove from draft") at 678a906e (MIT, see NOTICE).
package dev.terncode.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextArea
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.icons.Icon
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight

/** What can be done from the sheet. [comment] and [remove] only for a quote in the draft. */
internal class QuoteActions(
    val goTo: () -> Unit,
    val copy: (String) -> Unit,
    val comment: ((String) -> Boolean)? = null,
    val remove: (() -> Unit)? = null,
)

/** T3's AssistantCitationSheet. A changed comment is kept when the sheet closes. */
internal fun Overlays.quote(c: Citation, actions: QuoteActions) {
    val words = actions.comment?.let { TextFieldState(c.comment.orEmpty()) }
    var removed = false
    openSheet("Quote", onClosed = {
        val change = actions.comment
        if (change != null && words != null && !removed && words.text.toString().trim() != c.comment.orEmpty()) {
            if (!change(words.text.toString())) toast("This comment makes the message too long to send. Shorten it to save it.")
        }
    }) { sheet -> QuoteSheet(theme, sheet, c, words, actions) { removed = true } }
}

@Composable
private fun QuoteSheet(theme: Theme, sheet: SheetState, c: Citation, words: TextFieldState?, actions: QuoteActions, onRemoved: () -> Unit) {
    Column(Modifier.fillMaxWidth().sheetBottom(16.dp, keyboard = true)) {
        SheetHeader(theme, "Quote")
        Row(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(IntrinsicSize.Min).surface(theme.bg.raised, theme.stroke.subtle, Radius.card).padding(16.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(theme.accent.base, RoundedCornerShape(2.dp)))
            val shown = buildAnnotatedString {
                append(contextBefore(c.prefix))
                withStyle(SpanStyle(color = theme.text.primary, fontWeight = FontWeight.Medium)) { append(c.text) }
                append(contextAfter(c.suffix))
            }
            BasicText(shown, Modifier.weight(1f), style = Type.bodyM.copy(color = theme.text.secondary))
        }
        if (words != null) {
            SectionHeader(theme, "Comment", place = HeaderPlace.Sheet)
            TextArea(theme, words, "Comment on quote", Modifier.padding(horizontal = 16.dp), placeholder = "Add an optional comment…", min = 96.dp)
        } else if (c.comment != null) {
            SectionHeader(theme, "Comment", place = HeaderPlace.Sheet)
            Text(c.comment, Type.bodyM, theme.text.primary, Modifier.padding(horizontal = 16.dp))
        }
        Box(Modifier.padding(top = 16.dp)) {
            CardGroup(theme) {
                ListRow(theme, "Go to message", icon = Icons.ArrowUp, onClick = {
                    sheet.close()
                    actions.goTo()
                })
                ListRow(theme, "Copy quote", icon = Icons.Copy, onClick = { actions.copy(c.text) })
                val remove = actions.remove
                if (remove != null) Row(
                    Modifier.tap(theme) {
                        onRemoved()
                        sheet.close()
                        remove()
                    }.fillMaxWidth().defaultMinSize(minHeight = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                    Arrangement.spacedBy(12.dp),
                    Alignment.CenterVertically,
                ) {
                    Icon(Icons.Trash, theme.status.dangerText)
                    Text("Remove from draft", Type.bodyM, theme.status.dangerText, maxLines = 1)
                }
            }
        }
    }
}

private const val CONTEXT_CHARS = 80
private val WHITE = Regex("\\s+")

/** T3's contextBefore: up to 80 characters before the quote, from a word on. */
internal fun contextBefore(prefix: String): String {
    val flat = WHITE.replace(prefix, " ")
    if (flat.length <= CONTEXT_CHARS) return flat.trimStart()
    val cut = flat.takeLast(CONTEXT_CHARS)
    return "…" + cut.substring(cut.indexOf(' ') + 1)
}

/** T3's contextAfter: up to 80 characters after it, to the end of a word. */
internal fun contextAfter(suffix: String): String {
    val flat = WHITE.replace(suffix, " ")
    if (flat.length <= CONTEXT_CHARS) return flat.trimEnd()
    val cut = flat.take(CONTEXT_CHARS)
    return cut.substring(0, maxOf(0, cut.lastIndexOf(' '))) + "…"
}
