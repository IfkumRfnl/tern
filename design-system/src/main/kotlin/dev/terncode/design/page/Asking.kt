package dev.terncode.design.page

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextArea
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.project.ProjectBadge
import dev.terncode.design.project.ProjectMark
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.suspendCancellableCoroutine

/** One of several, in a sheet. [mark]: a project's own icon, in the place of [icon]. */
@Immutable
class Choice<T>(val value: T, val title: String, val sub: String? = null, val icon: IconShape? = null, val selected: Boolean = false, val danger: Boolean = false, val mark: ProjectMark? = null)

/**
 * Asks for words. [done] is called with what was typed, trimmed; an empty answer only when [mayBeEmpty]. [exact]: a path or
 * the like, given as typed with its edge spaces (T3 keeps them, #47804), not capitalised, and never only spaces.
 */
fun Overlays.ask(
    title: String,
    label: String,
    action: String,
    start: String = "",
    about: String = "",
    long: Boolean = false,
    mayBeEmpty: Boolean = false,
    hidden: Boolean = false,
    closed: () -> Unit = {},
    /** Told what stands there whenever it changes: so that nothing is lost when it is put away or not delivered. */
    keep: ((String) -> Unit)? = null,
    exact: Boolean = false,
    done: (String) -> Unit,
) {
    openSheet(title, onClosed = closed) { sheet -> AskBody(theme, sheet, Asked(title, label, action, start, about, long, mayBeEmpty, hidden, keep, exact), done) }
}

private class Asked(
    val title: String, val label: String, val action: String, val start: String, val about: String, val long: Boolean, val mayBeEmpty: Boolean, val hidden: Boolean,
    val keep: ((String) -> Unit)? = null, val exact: Boolean = false,
)

/** What the field gives: [exact] keeps it as it is, but what is only spaces is nothing. */
internal fun givenOf(text: String, exact: Boolean): String = if (!exact) text.trim() else if (text.isBlank()) "" else text

@Composable
private fun AskBody(theme: Theme, sheet: SheetState, a: Asked, done: (String) -> Unit) {
    // What is hidden is a secret: the other state goes into the activity's saved one, which is written to the disk.
    val text = if (a.hidden) remember { TextFieldState(a.start) } else rememberTextFieldState(a.start)
    val focus = remember { FocusRequester() }
    val given by remember { derivedStateOf { givenOf(text.text.toString(), a.exact) } }
    val may = given.isNotEmpty() || a.mayBeEmpty
    fun give() {
        if (!may) return
        sheet.close()
        done(given)
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    if (a.keep != null) LaunchedEffect(Unit) { snapshotFlow { text.text.toString() }.drop(1).collect { a.keep.invoke(it) } }
    Column(Modifier.fillMaxWidth().sheetBottom(16.dp, keyboard = true)) {
        SheetHeader(theme, a.title)
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            if (a.about.isNotEmpty()) Text(a.about, Type.bodyM, theme.text.secondary)
            if (a.long) TextArea(theme, text, a.label, Modifier.focusRequester(focus))
            else TextField(
                theme, text, a.label, Modifier.focusRequester(focus), hidden = a.hidden, onDone = ::give,
                keyboard = KeyboardOptions(capitalization = if (a.hidden || a.exact) KeyboardCapitalization.None else KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(theme, "Cancel", Modifier.weight(1f)) { sheet.close() }
                Button(theme, a.action, Modifier.weight(1f), ButtonKind.Primary, enabled = may, onClick = ::give)
            }
        }
    }
}

/** Two buttons: one that does it and one that does not. */
fun Overlays.confirm(title: String, about: String, action: String, danger: Boolean = true, done: () -> Unit) {
    openSheet(title) { sheet ->
        Column(Modifier.fillMaxWidth().sheetBottom(16.dp)) {
            SheetHeader(theme, title)
            Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
                Text(about, Type.bodyM, theme.text.secondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(theme, "Cancel", Modifier.weight(1f)) { sheet.close() }
                    Button(theme, action, Modifier.weight(1f), if (danger) ButtonKind.Danger else ButtonKind.Primary) {
                        sheet.close()
                        done()
                    }
                }
            }
        }
    }
}

/** A question with words of its own and several answers, the first the one that is expected; Cancel stands below them. The place of the answer, -1 for none. */
suspend fun Overlays.decide(title: String, about: String, answers: List<String>): Int = suspendCancellableCoroutine { waits ->
    var given = -1
    openSheet(title, onClosed = { if (waits.isActive) waits.resume(given) }) { sheet ->
        Column(Modifier.fillMaxWidth().sheetBottom(16.dp)) {
            SheetHeader(theme, title)
            Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                Text(about, Type.bodyM, theme.text.secondary, Modifier.padding(bottom = 8.dp))
                for ((i, answer) in answers.withIndex()) Button(theme, answer, Modifier.fillMaxWidth(), if (i == 0) ButtonKind.Primary else ButtonKind.Secondary) {
                    given = i
                    sheet.close()
                }
                Button(theme, "Cancel", Modifier.fillMaxWidth(), ButtonKind.Quiet) { sheet.close() }
            }
        }
    }
}

/** What went wrong, in more words than a notice has time for. It stays until it is closed. */
fun Overlays.tell(title: String, about: String) {
    openSheet(title) { sheet ->
        Column(Modifier.fillMaxWidth().sheetBottom(16.dp)) {
            SheetHeader(theme, title)
            Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
                Text(about, Type.bodyM, theme.text.secondary)
                Button(theme, "OK", Modifier.fillMaxWidth()) { sheet.close() }
            }
        }
    }
}

/** One of many. [find] puts a search field above them. [more] stands below them. */
fun <T> Overlays.choose(title: String, choices: List<Choice<T>>, find: Boolean = choices.size > 12, empty: String = "Nothing to choose", closed: () -> Unit = {}, done: (T) -> Unit) {
    openSheet(title, onClosed = closed) { sheet ->
        val query = rememberTextFieldState()
        val shown by remember(choices) {
            derivedStateOf {
                val q = query.text.toString().trim()
                if (q.isEmpty()) choices else bare(q).let { b -> choices.filter { it.title.contains(q, true) || bare(it.title).let { t -> b.split(' ').all { w -> w in t } || b.replace(' ', '-') in t } || it.sub?.contains(q, true) == true } }
            }
        }
        Column(Modifier.fillMaxWidth().sheetBottom(8.dp, keyboard = find)) {
            SheetHeader(theme, title)
            if (find) TextField(theme, query, "Search", Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp), Icons.Search)
            if (choices.isEmpty()) Text(empty, Type.bodyM, theme.text.secondary, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = if (find) 360.dp else 520.dp)) {
                items(shown) { c ->
                    ListRow(theme, c.title, icon = c.icon, sub = c.sub, onClick = {
                        sheet.close()
                        done(c.value)
                    }, lead = c.mark?.let { mark -> { ProjectBadge(mark, 24.dp, ink = theme.text.primary) } }) { if (c.selected) Icon(Icons.Check, theme.accent.text, size = 18.dp) }
                }
            }
        }
    }
}

/** Lower case and without accents, so that a name is found as it is typed. */
private fun bare(s: String): String =
    if (s.all { it.code < 0x80 }) s.lowercase() else java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).filterNot { it in '\u0300'..'\u036f' }
