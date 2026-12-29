// Writing on a pull request after T3 Code apps/mobile/src/features/pull-requests (usePullRequestCompletions.ts,
// PullRequestCompletionSuggestions.tsx, PullRequestEditScreen.tsx) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.value
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextArea
import dev.terncode.design.components.TextField
import dev.terncode.design.components.surface
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.page.here
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject

/**
 * Words for the host, in a sheet that stays until they were taken. [unsent]: where they are kept until then. [may]: asked
 * when they are sent. [send] hears the words and says, once, why they were not taken (null: they were).
 */
class Writing(
    val title: String, val label: String, val action: String, val unsent: String?, val start: String = "", val about: String = "", val long: Boolean = true, val mayBeEmpty: Boolean = false,
    val most: Int = 65_536,
    val local: Boolean = false, val may: () -> Boolean = { true }, val send: (String, (String?) -> Unit) -> Unit,
)

/** To who sends another before the last was answered: which of the two would stand is not known. */
const val STILL = "The last one is still on its way. Try again in a moment"

/** What the sheet needs of what is written on. */
interface WritesTo {
    val calls: MachineCalls
    val unsent: Unsent

    /** This phone's session may change the host at all. */
    val mayWrite: Boolean
    val tell: (String) -> Unit
}

/** [over]: what stands over a long text's field. */
fun Overlays.write(to: WritesTo, w: Writing, over: (@Composable (TextFieldState) -> Unit)? = null) {
    openSheet(w.title) { sheet -> WritingBody(theme, to, sheet, w, over) }
}

internal fun Overlays.write(model: PullModel, avatars: PullAvatars?, w: Writing) = write(model, w) { text ->
    val completes = model.pull.here?.completes
    if (completes != null && !completes.isNothing) Suggestions(theme, remember(text) { Completer(model.calls, model.key.projectId, text) }, completes, avatars)
}

/** Asked of the pull request as it stands then. */
internal fun PullModel.may(test: (Pull) -> Boolean): () -> Boolean = { pull.here?.let(test) != false }

@Composable
private fun WritingBody(theme: Theme, model: WritesTo, sheet: SheetState, w: Writing, over: (@Composable (TextFieldState) -> Unit)?) {
    val text = rememberTextFieldState(w.unsent?.let { model.unsent[it] } ?: w.start)
    val focus = remember { FocusRequester() }
    var sending by remember { mutableStateOf(false) }
    var trouble by remember { mutableStateOf("") }
    var isHere by remember { mutableStateOf(true) }
    val online by model.calls.online.collectAsState()
    val given by remember { derivedStateOf { text.text.toString().trim() } }
    val changed = w.start.isEmpty() || given != w.start.trim()
    val why = when {
        given.length > w.most -> "That is ${given.length - w.most} characters too long."
        w.local -> null
        !online -> "Reconnect to send this. It is kept."
        !model.mayWrite -> "This device isn't allowed to change source control on this environment."
        !w.may() -> "You can't do this here."
        else -> null
    }
    val can = why == null && !sending && changed && (given.isNotEmpty() || w.mayBeEmpty)
    fun give() {
        if (!can) return
        sending = true
        trouble = ""
        w.send(given) { no ->
            sending = false
            if (no == null) sheet.close() else if (isHere) trouble = no else model.tell(no)
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    if (w.unsent != null) LaunchedEffect(Unit) { snapshotFlow { text.text.toString() }.drop(1).collect { model.unsent[w.unsent] = it } }
    DisposableEffect(Unit) { onDispose { isHere = false } }
    Column(Modifier.fillMaxWidth().sheetBottom(16.dp, keyboard = true)) {
        SheetHeader(theme, w.title)
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            if (w.about.isNotEmpty()) Text(w.about, Type.bodyM, theme.text.secondary)
            if (w.long) {
                over?.invoke(text)
                TextArea(theme, text, w.label, Modifier.focusRequester(focus))
            } else TextField(theme, text, w.label, Modifier.focusRequester(focus), onDone = ::give)
            val words = trouble.ifEmpty { why.orEmpty() }
            if (words.isNotEmpty()) Text(words, Type.labelM, if (trouble.isEmpty()) theme.text.secondary else theme.status.dangerText)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(theme, "Cancel", Modifier.weight(1f)) { sheet.close() }
                Button(theme, if (sending) "Sending…" else w.action, Modifier.weight(1f), ButtonKind.Primary, enabled = can, onClick = ::give)
            }
        }
    }
}

/** What stands above the field while a name or a number is typed in [text]. */
@Stable
internal class Completer(private val calls: MachineCalls, private val projectId: String, private val text: TextFieldState) {
    private val answers = HashMap<Pair<Char, String>, JsonElement>()
    private var options by mutableStateOf<Pair<Char, JsonElement>?>(null)
    var waits by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    /** Where one was put before a `)`: the list stays closed there until the text changes. */
    private var closed by mutableStateOf<Pair<String, Int>?>(null)

    fun typing(completes: Completes): Typing? {
        val at = text.selection.takeIf { it.collapsed }?.let { PullCompletions.typing(text.text.toString(), it.end, completes) } ?: return null
        return at.takeIf { closed != text.text.toString() to it.start }
    }

    fun shown(at: Typing): List<Completion> = PullCompletions.of(at, options?.takeIf { it.first == at.sign }?.second)

    /** At once the host's first page, which is narrowed here; the search itself when typing rests. */
    suspend fun look(sign: Char, search: String) {
        waits = true
        failed = false
        if (search.isNotEmpty()) {
            if (options?.first != sign) read(sign, "")
            delay(REST)
        }
        read(sign, search)
        waits = false
    }

    private suspend fun read(sign: Char, search: String) {
        val known = answers[sign to search] ?: calls.ask("pullRequests.filterOptions", buildJsonObject { PullCompletions.ask(this, projectId, sign, search) }).value?.also { answers[sign to search] = it }
        if (known != null) options = sign to known
        failed = known == null
    }

    fun put(at: Typing, c: Completion) {
        val next = PullCompletions.insert(text.text.toString(), at, c.token)
        text.edit {
            replace(0, length, next.text)
            selection = TextRange(next.caret)
        }
        closed = if (next.stillTypes) next.text to at.start else null
    }

    private companion object {
        const val REST = 250L
    }
}

@Composable
private fun Suggestions(theme: Theme, completer: Completer, completes: Completes, avatars: PullAvatars?) {
    val at by remember(completer, completes) { derivedStateOf { completer.typing(completes) } }
    val now = at ?: return
    val search = PullCompletions.search(now)
    LaunchedEffect(now.sign, search) { completer.look(now.sign, search) }
    val all = completer.shown(now)
    Column(Modifier.fillMaxWidth().surface(theme.bg.raised, theme.stroke.subtle, Radius.card).heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
        if (all.isEmpty()) {
            val words = when {
                completer.waits -> if (now.isMention) "Searching users…" else "Searching…"
                completer.failed -> if (now.isMention) "Couldn't search users on the host" else "Couldn't search the host"
                else -> if (now.isMention) "No matching users" else "No matching issues or change requests"
            }
            Text(words, Type.labelM, theme.text.tertiary, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
        }
        for (c in all) Row(Modifier.tap(theme, label = "Insert ${c.token}") { completer.put(now, c) }.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            if (now.isMention) {
                PullAvatar(theme, avatars, c.title, c.avatar)
                Text(c.title, Type.bodyM, theme.text.primary, maxLines = 1)
                if (c.about.isNotEmpty()) Text(c.about, Type.labelM, theme.text.secondary, Modifier.weight(1f), maxLines = 1)
            } else {
                Text(c.token, Type.bodyM, theme.text.primary, maxLines = 1)
                Text(c.title, Type.labelM, theme.text.secondary, Modifier.weight(1f), maxLines = 1)
                Text(c.about, Type.labelS, theme.text.tertiary, maxLines = 1)
            }
        }
    }
}
