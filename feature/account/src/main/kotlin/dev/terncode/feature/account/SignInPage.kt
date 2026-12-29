package dev.terncode.feature.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.Tern
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.flow.filter

/** `.signin`: the mark above, what is asked below it, who this is at the foot. [busy]: an answer is on its way. */
@Composable
internal fun SignInPage(theme: Theme, form: AccountState, busy: Boolean, source: AccountSource, onBack: () -> Unit) {
    // Of the whole sign-in, and no longer: what was typed is said again at its later steps.
    val email = remember { TextFieldState() }
    SkyPage(theme, onBack) {
        when (form) {
            is AccountState.Choose -> Choose(theme, form, busy, source)
            is AccountState.Enter -> Enter(theme, form, email.text.toString(), busy, source)
            is AccountState.Unavailable -> {
                Title(theme, "T3 account", "")
                Trouble(theme, form.words)
                Button(theme, "Try again", Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = !busy) { source.refresh() }
            }
            else -> Start(theme, form as? AccountState.SignedOut ?: AccountState.SignedOut(), email, busy, source)
        }
    }
}

/** The mark above, [content] at the foot of the screen, and below it who this is. */
@Composable
internal fun SkyPage(theme: Theme, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom))) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val room = constraints.maxHeight
            Layout(
                {
                    Sky(theme)
                    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
                        content()
                        Text(FOOT, Centered, theme.text.tertiary, Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 20.dp))
                    }
                },
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            ) { parts, c ->
                val below = parts[1].measure(Constraints(minWidth = c.maxWidth, maxWidth = c.maxWidth))
                val sky = parts[0].measure(Constraints.fixed(c.maxWidth, maxOf(LEAST_SKY.roundToPx(), room - below.height)))
                layout(c.maxWidth, sky.height + below.height) {
                    sky.place(0, 0)
                    below.place(0, sky.height)
                }
            }
        }
        Row(Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(4.dp)) { IconButton(theme, Icons.Back, "Back", size = 22.dp, onClick = onBack) }
    }
}

private val LEAST_SKY = 120.dp

/** `.sitop` */
@Composable
private fun Sky(theme: Theme) = Box(Modifier.fillMaxSize().clearAndSetSemantics { }) {
    for ((x, y, size) in FLOCK) {
        Tern(theme.text.tertiary, Modifier.align(BiasAlignment(x / 50f - 1, y / 50f - 1)).alpha(0.45f + size / 60f), size.dp, flying = true, stroke = 1.1.dp)
    }
    Tern(theme.accent.text, Modifier.align(BiasAlignment(0f, 0.12f)), 96.dp)
}

private val FLOCK = listOf(Triple(22, 30, 20), Triple(36, 42, 28), Triple(70, 36, 24), Triple(82, 24, 16), Triple(14, 52, 14))

@Composable
internal fun Title(theme: Theme, title: String, words: String) = Column(Modifier.padding(bottom = 8.dp), Arrangement.spacedBy(4.dp)) {
    Text(title, Type.titleL, theme.text.primary, Modifier.semantics { heading() })
    if (words.isNotEmpty()) Text(words, Type.bodyM, theme.text.secondary)
}

@Composable
private fun Trouble(theme: Theme, words: String) =
    Text(words, Type.labelM, theme.status.dangerText, Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite })

private fun keys(type: KeyboardType) = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = type, imeAction = ImeAction.Go)

@Composable
private fun Start(theme: Theme, at: AccountState.SignedOut, email: TextFieldState, busy: Boolean, source: AccountSource) {
    var isWrong by remember { mutableStateOf(false) }
    val go = { strategy: String ->
        val typed = email.text.toString().trim()
        isWrong = !EMAIL.matches(typed)
        if (!isWrong && !busy) source.start(typed, strategy)
    }
    Title(theme, "Sign in to Tern Code", "Use your T3 account. Your machines appear on their own.")
    if (at.byHand.isNotEmpty()) {
        Trouble(theme, "Signed out on this phone, but T3 did not confirm all of it. Please end by hand:")
        for (line in at.byHand) Text(line, Type.labelM, theme.text.secondary, Modifier.padding(horizontal = 16.dp))
    }
    TextField(theme, email, "Email", icon = Icons.Mail, error = isWrong, keyboard = keys(KeyboardType.Email), onDone = { go(CODE) })
    val trouble = if (isWrong) "Enter a full email address" else at.words
    if (trouble.isNotEmpty()) Trouble(theme, trouble)
    Button(theme, if (busy) "One moment…" else "Email me a code", Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = !busy) { go(CODE) }
    Button(theme, "Use a password", Modifier.fillMaxWidth(), ButtonKind.Quiet, enabled = !busy) { go(PASSWORD) }
}

@Composable
private fun Choose(theme: Theme, at: AccountState.Choose, busy: Boolean, source: AccountSource) {
    val title = if (at.newDevice) "T3 does not know this phone yet" else if (at.second) "One more step" else "How do you want to sign in?"
    Title(theme, title, "")
    at.strategies.forEachIndexed { i, s ->
        Button(theme, label(s), Modifier.fillMaxWidth(), if (i == 0) ButtonKind.Primary else ButtonKind.Secondary, enabled = !busy) { source.choose(s) }
    }
    Button(theme, "Use another email", Modifier.fillMaxWidth(), ButtonKind.Quiet, enabled = !busy) { source.cancel() }
}

@Composable
private fun Enter(theme: Theme, at: AccountState.Enter, email: String, busy: Boolean, source: AccountSource) {
    val isCode = at.strategy == CODE || at.strategy == "totp"
    val words = when {
        at.strategy == "totp" -> "From your authenticator app"
        at.strategy == CODE && at.newDevice -> "T3 does not know this phone yet. A code was sent to ${email.ifEmpty { "your email address" }}"
        at.strategy == CODE -> "Sent to ${email.ifEmpty { "your email address" }}"
        else -> email
    }
    Title(theme, if (at.strategy == PASSWORD) "Enter your password" else if (isCode) "Enter the code" else "Enter a backup code", words)
    // Not saved: an answer must not outlive its screen.
    val field = remember(at.strategy) { TextFieldState() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(at.strategy) { focus.requestFocus() }
    val go = {
        if (field.text.isNotBlank() && !busy) {
            val text = field.text.toString()
            field.clearText()
            source.answer(text)
        }
    }
    if (isCode) Digits(theme, field, at.wrong, Modifier.focusRequester(focus), go)
    else TextField(
        theme, field, if (at.strategy == PASSWORD) "Password" else "Backup code", Modifier.focusRequester(focus), Icons.Key, error = at.wrong,
        keyboard = keys(if (at.strategy == PASSWORD) KeyboardType.Password else KeyboardType.Ascii), onDone = go, hidden = at.strategy == PASSWORD,
    )
    if (at.wrong) Trouble(theme, if (at.left == 1) "That was not right. One more try." else "That was not right. ${at.left} more tries.")
    if (busy) Text("Signing in…", Type.bodyM.copy(textAlign = TextAlign.Center), theme.text.secondary, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite })
    else if (!isCode) Button(theme, "Sign in", Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = field.text.isNotBlank(), onClick = go)
    if (at.strategy == CODE) Button(theme, "Send a new code", Modifier.fillMaxWidth(), ButtonKind.Quiet, enabled = !busy) { source.choose(CODE) }
    for (other in at.others) Button(theme, if (other == CODE) "Email me a code instead" else "Use ${label(other).lowercase()} instead", Modifier.fillMaxWidth(), ButtonKind.Quiet, enabled = !busy) { source.choose(other) }
    Button(theme, "Use another email", Modifier.fillMaxWidth(), ButtonKind.Quiet, enabled = !busy) { source.cancel() }
}

/** `.otp`: six boxes over one field. The sixth digit sends them. */
@Composable
private fun Digits(theme: Theme, field: TextFieldState, wrong: Boolean, modifier: Modifier, onFull: () -> Unit) {
    LaunchedEffect(field) { snapshotFlow { field.text.length }.filter { it == COUNT }.collect { onFull() } }
    BasicTextField(
        field, modifier.fillMaxWidth().semantics { contentDescription = "Six digit code" },
        inputTransformation = OnlyDigits,
        keyboardOptions = keys(KeyboardType.Number),
        lineLimits = TextFieldLineLimits.SingleLine,
        decorator = TextFieldDecorator { inner ->
            Box {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    for (i in 0 until COUNT) {
                        val edge = if (i == field.text.length) theme.accent.base else if (wrong && field.text.isEmpty()) theme.status.danger else theme.stroke.strong
                        Box(Modifier.weight(1f).defaultMinSize(minHeight = 56.dp).surface(Color.Transparent, edge, Radius.input), Alignment.Center) {
                            Text(field.text.getOrNull(i)?.toString().orEmpty(), Digit, theme.text.primary, maxLines = 1)
                        }
                    }
                }
                Box(Modifier.matchParentSize().alpha(0f)) { inner() }
            }
        },
    )
}

/** Also of what is pasted: "123 456". */
private val OnlyDigits = InputTransformation {
    val digits = asCharSequence().filter { it in '0'..'9' }.take(COUNT)
    if (digits.length != length) replace(0, length, digits)
}

private val Centered = Type.labelM.copy(textAlign = TextAlign.Center)
private val Digit = Type.ui(22f, 28f, 600)
private const val COUNT = 6
private const val CODE = "email_code"
private const val PASSWORD = "password"
private val EMAIL = Regex("\\S+@\\S+\\.\\S+")

private fun label(strategy: String): String = when (strategy) {
    CODE -> "Email me a code"
    PASSWORD -> "Password"
    "totp" -> "Authenticator code"
    "backup_code" -> "Backup code"
    else -> strategy
}

/** The prototype's words, and what PLAN.md 4.4.9 wants to be said once. */
private const val FOOT = "Unofficial client for T3 Code. Not affiliated with, endorsed by, or maintained by T3 Tools, Inc., who could act against accounts that use such apps. " +
    "Your code or password is not stored."
