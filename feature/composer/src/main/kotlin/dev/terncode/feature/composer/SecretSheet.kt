// Adding a secret to a message follows T3 Code apps/mobile/src/features/threads/ComposerAddSecretSheet.tsx and
// useSecurePastedKeys.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.composer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.field.KeyPaste
import dev.terncode.feature.composer.field.PastedKeys
import dev.terncode.feature.composer.model.SecretFrom
import dev.terncode.feature.composer.model.SecretGiven
import dev.terncode.feature.composer.model.SecretKept
import dev.terncode.feature.composer.model.SecretRoom

private const val PRIVACY = "Kept out of chat, in a private file this agent's commands can read for 24 hours"
private val Plain = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)
private val Capitals = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done)

/** `/secret`: [added] gets the words that stand for it in the message. [taken]: names the message has already. */
internal fun Overlays.addSecret(room: SecretRoom, taken: List<String>, keep: (SecretGiven, (SecretKept) -> Unit) -> Unit, added: (String) -> Unit) {
    openSheet("Add a secret") { sheet -> SecretBody(theme, sheet, room, taken, keep, added) }
}

@Composable
private fun SecretBody(theme: Theme, sheet: SheetState, room: SecretRoom, taken: List<String>, keep: (SecretGiven, (SecretKept) -> Unit) -> Unit, added: (String) -> Unit) {
    // Not rememberTextFieldState: that one goes into the saved state of the activity, which is written to the disk.
    val value = remember { TextFieldState() }
    val name = remember { TextFieldState() }
    val focus = remember { FocusRequester() }
    var from by remember { mutableStateOf<SecretFrom?>(null) }
    var guessed by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var trouble by remember { mutableStateOf("") }
    val named = name.text.trim().toString()
    val problem = if (named.isEmpty()) null else PastedKeys.problem(named, taken)
    val ready = !saving && value.text.isNotBlank() && named.isNotEmpty() && problem == null
    fun save() {
        if (!ready) return
        val typed = value.text.toString().trim()
        val source = from
        saving = true
        trouble = ""
        keep(if (source == null) SecretGiven(PastedKeys.of(typed)?.value ?: typed) else SecretGiven(from = source.id, reference = typed)) { kept ->
            saving = false
            val file = kept.file
            if (file == null) trouble = kept.trouble else {
                value.setTextAndPlaceCursorAtEnd("")
                sheet.close()
                added(PastedKeys.reference(named, file))
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // The name follows the key until it is written by hand.
    LaunchedEffect(Unit) {
        snapshotFlow { value.text.toString() }.collect { typed ->
            trouble = ""
            if (name.text.toString() != guessed || from != null) return@collect
            guessed = PastedKeys.of(typed)?.name.orEmpty()
            name.setTextAndPlaceCursorAtEnd(guessed)
        }
    }
    Column(Modifier.fillMaxWidth().sheetBottom(16.dp, keyboard = true)) {
        SheetHeader(theme, "Add a secret")
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            Text(PRIVACY, Type.bodyM, theme.text.secondary)
            if (room.sources.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                for (s in listOf(null) + room.sources) Chip(theme, s?.label ?: "Value", tone = if (s?.id == from?.id) ChipTone.Accent else ChipTone.Plain) {
                    if (s?.id != from?.id) value.setTextAndPlaceCursorAtEnd("")
                    from = s
                }
            }
            val source = from
            TextField(theme, value, if (source == null) "Value" else "Reference in ${source.label}", Modifier.focusRequester(focus), placeholder = source?.example ?: "Paste the secret", hidden = source == null, keyboard = Plain, onDone = ::save)
            TextField(theme, name, "Name", placeholder = "API_KEY", error = problem != null, keyboard = Capitals, onDone = ::save)
            if (problem != null) Text(problem.words, Type.bodyM, theme.text.secondary)
            if (trouble.isNotEmpty()) Text(trouble, Type.bodyM, theme.status.danger)
            Button(theme, if (saving) "Saving…" else "Add to message", Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = ready, onClick = ::save)
        }
    }
}

/** T3's "Save this key privately?". [done] hears once whether it is to be. */
internal fun Overlays.offerPrivate(paste: KeyPaste, done: (Boolean) -> Unit) {
    var isPrivate = false
    val names = paste.keys.joinToString(", ") { it.name }
    val one = paste.keys.size == 1
    val title = if (one) "Save this key privately?" else "Save these keys privately?"
    openSheet(title, onClosed = { done(isPrivate) }) { sheet ->
        Column(Modifier.fillMaxWidth().sheetBottom(16.dp)) {
            SheetHeader(theme, title)
            Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
                Text(
                    if (one) "$names looks like an API key. Save it to a private file and the chat shows only its name. The agent's commands can read it for 24 hours."
                    else "$names look like API keys. Save them to private files and the chat shows only their names. The agent's commands can read them for 24 hours.",
                    Type.bodyM, theme.text.secondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(theme, "Paste as text", Modifier.weight(1f)) { sheet.close() }
                    Button(theme, "Save privately", Modifier.weight(1f), ButtonKind.Primary) {
                        isPrivate = true
                        sheet.close()
                    }
                }
            }
        }
    }
}
