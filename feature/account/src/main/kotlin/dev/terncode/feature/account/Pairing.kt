package dev.terncode.feature.account

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.util.WeakHashMap

/** How far pairing got. Nothing in it is a code; an address only where the user has to see it. */
@Immutable
sealed interface PairingState {
    data object Ready : PairingState
    data object Working : PairingState

    /** The machine said who it is, and the code has not been sent. [known]: it is paired already. */
    data class Confirm(val machine: String, val address: String, val encrypted: Boolean, val known: Boolean) : PairingState {
        override fun toString() = "Confirm"
    }

    /** [keys]: the phone's keys are what did not work. */
    data class Failed(val words: String, val keys: Boolean = false) : PairingState
    data class Paired(val machine: String) : PairingState
}

/** What the screen asks of the app. */
@Stable
interface PairingSource {
    val state: StateFlow<PairingState>

    /** Where this build connects, for the user. */
    val about: String

    /** A code alone will do: the build knows the one machine it is for. */
    val takesCode: Boolean

    /** A pairing link, or a code: asks the machine who it is, and sends nothing of the code. Main thread, returns at once. */
    fun look(input: String)

    /** The user has seen [PairingState.Confirm]: the code is spent. */
    fun confirm()

    /** Back to the field, or the screen is left. */
    fun reset()

    /** Makes new keys. Every pairing of the phone ends. */
    fun resetKeys()
}

/** A code is not a word: nothing about it may be learned or corrected by the keyboard. */
private val CodeKeys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Go)

/** Pairing with a machine, by link or code. Kept out of screenshots and of the recent apps. */
@Composable
fun PairingScreen(theme: Theme, source: PairingSource, onBack: () -> Unit, onAccount: (() -> Unit)? = null, onPaired: (machine: String) -> Unit) {
    Secret()
    val state by source.state.collectAsState()
    // Not saved: a code must not outlive the screen.
    val field = remember { TextFieldState() }
    val go = {
        if (field.text.isNotBlank() && state !is PairingState.Working && state !is PairingState.Confirm) source.look(field.text.toString())
    }
    LaunchedEffect(state) {
        (state as? PairingState.Paired)?.let {
            field.clearText()
            onPaired(it.machine)
        }
    }
    DisposableEffect(source) { onDispose { source.reset() } }
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, "Add an environment", onBack = onBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)).padding(horizontal = 16.dp, vertical = 12.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            val confirm = state as? PairingState.Confirm
            if (confirm != null) Confirm(theme, confirm, source) else Entry(theme, source, state, field, go)
            if (confirm == null && onAccount != null) Button(theme, "Use your T3 account instead", Modifier.fillMaxWidth(), ButtonKind.Quiet, onClick = onAccount)
        }
    }
}

@Composable
private fun Entry(theme: Theme, source: PairingSource, state: PairingState, field: TextFieldState, go: () -> Unit) {
    val label = if (source.takesCode) "Pairing link or code" else "Pairing link"
    Text(if (source.takesCode) "Paste the pairing link of the machine, or type its code." else "Paste the pairing link of the machine.", Type.bodyM, theme.text.secondary)
    TextField(theme, field, label, error = state is PairingState.Failed, keyboard = CodeKeys, onDone = go)
    val failed = state as? PairingState.Failed
    if (failed != null) Text(failed.words, Type.labelM, theme.status.dangerText, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    val busy = state == PairingState.Working
    Button(theme, if (busy) "Working…" else "Continue", Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = !busy && field.text.isNotBlank(), onClick = go)
    if (failed?.keys == true) ResetKeys(theme, source)
    Text(source.about, Type.labelM, theme.text.tertiary)
}

/** False for a moment after [what] came up: the second tap of two is not an answer to what it brought. */
@Composable
internal fun rememberSettled(what: Any): Boolean {
    var settled by remember(what) { mutableStateOf(false) }
    LaunchedEffect(what) {
        delay(SETTLES_MS)
        settled = true
    }
    return settled
}

/** Longer than any double tap. */
private const val SETTLES_MS = 600L

/** Where the code would go, and what that means, before it goes. */
@Composable
private fun Confirm(theme: Theme, at: PairingState.Confirm, source: PairingSource) {
    val settled = rememberSettled(at)
    Text(if (at.known) "Pair with ${at.machine} again?" else "Pair with ${at.machine}?", Type.titleM, theme.text.primary, Modifier.semantics { heading() })
    Text("It calls itself that. Check that this is its address:", Type.bodyM, theme.text.secondary)
    Text(at.address, Type.codeBlock, theme.text.primary)
    Text(if (at.encrypted) "Encrypted." else PLAIN, Type.labelM, if (at.encrypted) theme.text.tertiary else theme.status.warning)
    if (at.known) Text("It is paired already. This address is added to it.", Type.labelM, theme.text.tertiary)
    Button(theme, "Pair", Modifier.fillMaxWidth(), ButtonKind.Primary, guarded = !settled) { source.confirm() }
    Button(theme, "Back", Modifier.fillMaxWidth(), guarded = !settled) { source.reset() }
}

/** For keys that are gone for good. It takes two taps. */
@Composable
private fun ResetKeys(theme: Theme, source: PairingSource) {
    var asks by remember { mutableStateOf(false) }
    if (!asks) return Button(theme, "Reset keys", Modifier.fillMaxWidth()) { asks = true }
    Text("If this stays after the phone was restarted, new keys help. Every machine must then be paired again.", Type.labelM, theme.status.warning)
    Button(theme, "Reset keys and pair anew", Modifier.fillMaxWidth(), ButtonKind.Danger, guarded = !rememberSettled(Unit)) { source.resetKeys() }
}

/** Decision 009. */
private const val PLAIN = "Not encrypted: others on the same network can read and change what is sent."

/** How many screens of a window hold secrets: one may lie under another. Main thread. */
private val secrets = WeakHashMap<Window, Int>()

@Composable
internal fun Secret() {
    val activity = LocalContext.current.activity()
    DisposableEffect(activity) {
        val window = activity?.window ?: return@DisposableEffect onDispose { }
        if (secrets.merge(window, 1, Int::plus) == 1) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (secrets.merge(window, -1, Int::plus) == 0) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

private tailrec fun Context.activity(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()
