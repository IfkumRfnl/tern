package dev.terncode.feature.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.AskedBox
import dev.terncode.design.components.AskedChoices
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the card needs of the screen. */
interface CardHost {
    fun openLink(address: String)
    fun openThread(threadId: String)

    /** The sign-in is done in the browser. */
    fun signIn(card: ThreadCard.SignIn) = Unit

    /** Asks for the machine and starts the move. [card] null: the user wants it, no agent. */
    fun move(card: ThreadCard.Move?) = Unit

    /** Where a moved thread goes on. */
    fun follow(card: ThreadCard.Moving) = Unit

    /** Asks the user for the machine; [give] has the machine told and is null when it took it. */
    fun link(card: ThreadCard.Link, give: suspend (CardAnswer) -> String?) = Unit

    /** Opens [SetupSheet]. */
    fun openSetup() = Unit

    /** How far the machine's clock is ahead, in milliseconds. */
    val clockAhead: Long get() = 0

    /** Where a key that was pasted into the composer comes from. */
    val pastes: SecretPastes? get() = null

    /** On the clipboard, with what the app says when it copies. */
    fun copy(text: String) = Unit
}

@Stable
class Answering internal constructor(private val source: CardsSource, private val card: ThreadCard, private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
    var trouble by mutableStateOf("")

    suspend fun ask(answer: CardAnswer): String? = source.answer(card, answer)

    fun give(answer: CardAnswer, done: () -> Unit = {}) {
        if (busy) return
        busy = true
        trouble = ""
        scope.launch {
            trouble = source.answer(card, answer).orEmpty()
            busy = false
            if (trouble.isEmpty()) done()
        }
    }
}

/** One card, in the place of the run strip. [head]: what stands over it, in place of whose it is; alone while the card [isFolded]. */
@Composable
fun CardSlot(theme: Theme, card: ThreadCard, source: CardsSource, host: CardHost, modifier: Modifier = Modifier, isFolded: Boolean = false, head: (@Composable (Answering) -> Unit)? = null) = key(card.id) {
    val scope = rememberCoroutineScope()
    val answering = remember { Answering(source, card, scope) }
    CardFrame(theme, modifier) {
        head?.invoke(answering)
        if (!isFolded) when (card) {
            is ThreadCard.Secret -> Secret(theme, card, answering, host)
            is ThreadCard.Feedback -> Feedback(theme, card, answering)
            is ThreadCard.Link -> Link(theme, card, answering, host)
            is ThreadCard.Move -> Move(theme, card, answering, host)
            is ThreadCard.Moving -> Moving(theme, card, answering, host)
            is ThreadCard.Adopt -> Adopt(theme, card, answering)
            is ThreadCard.Limit -> Limit(theme, card, answering, host)
            is ThreadCard.Child -> Child(theme, card, host)
            is ThreadCard.ChildApproval -> ChildApprovalCard(theme, card, answering, named = head == null)
            is ThreadCard.ChildQuestion -> ChildQuestionCard(theme, card, answering, host)
            is ThreadCard.Stuck -> Stuck(theme, answering)
            is ThreadCard.Guest -> Guest(theme, card, answering)
            is ThreadCard.SignIn -> SignIn(theme, card, answering, host)
            is ThreadCard.Setup -> Setup(theme, card, answering, host)
            is ThreadCard.Preparing -> Preparing(theme, card, answering, host)
        }
        if (answering.trouble.isNotEmpty()) Text(answering.trouble, Type.labelM, theme.status.dangerText, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
internal fun CardFrame(theme: Theme, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.padding(vertical = 8.dp).fillMaxWidth().surface(theme.bg.raised, theme.stroke.strong, Radius.card).padding(1.dp).semantics { paneTitle = "Card" },
) { Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(15.dp), Arrangement.spacedBy(10.dp), content = content) }

@Composable
internal fun Title(theme: Theme, title: String, about: String = "") {
    Column {
        Text(title, Type.titleM, theme.text.primary, Modifier.semantics { heading() })
        if (about.isNotEmpty()) Text(about, Type.labelM, theme.text.secondary, Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun Two(no: @Composable (Modifier) -> Unit, yes: @Composable (Modifier) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    no(Modifier.weight(1f))
    yes(Modifier.weight(1f))
}

private val SecretKeys = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
private val PlainKeys = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)

/** What was typed leaves the fields as soon as the machine has it, and with the card. */
@Composable
private fun ColumnScope.Secret(theme: Theme, card: ThreadCard.Secret, answering: Answering, host: CardHost) {
    val values = remember { card.fields.associate { it.key to TextFieldState() } }
    val reference = remember { TextFieldState() }
    var source by remember { mutableStateOf<SecretSource?>(null) }
    var shown by remember { mutableStateOf(false) }
    fun clear() {
        values.values.forEach { it.clearText() }
        reference.clearText()
    }
    DisposableEffect(Unit) { onDispose(::clear) }
    DisposableEffect(host) {
        val taker = taker@{ value: String ->
            if (answering.busy || source != null) return@taker false
            val empty = card.fields.firstOrNull { it.hidden && values.getValue(it.key).text.isBlank() } ?: return@taker false
            values.getValue(empty.key).setTextAndPlaceCursorAtEnd(value)
            true
        }
        host.pastes?.add(taker)
        onDispose { host.pastes?.remove(taker) }
    }
    Title(theme, card.label, card.reason)
    card.link?.let { Button(theme, "Open ${it.substringAfter("://").substringBefore('/')}", Modifier.fillMaxWidth(), icon = Icons.Link, small = true) { host.openLink(it) } }
    if (card.sources.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(theme, "Value", icon = null) { source = null }
        for (s in card.sources) Chip(theme, s.label, icon = if (source == s) Icons.Check else null) { source = s }
    }
    val from = source
    if (from != null) TextField(theme, reference, "${card.label} reference", placeholder = from.placeholder, keyboard = PlainKeys)
    else for (f in card.fields) {
        val label = if (f.optional) "${f.label} (optional)" else f.label
        // One value without a name has the card's title.
        if (f.key.isNotEmpty()) Text(label, Type.labelM, theme.text.secondary)
        TextField(theme, values.getValue(f.key), label, placeholder = f.placeholder.ifEmpty { f.label }, keyboard = if (f.hidden) SecretKeys else PlainKeys, hidden = f.hidden && !shown)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(card.note, Type.labelS, theme.text.tertiary, Modifier.weight(1f))
        if (from == null && card.fields.any { it.hidden }) Button(theme, if (shown) "Hide" else "Show", kind = ButtonKind.Quiet, small = true) { shown = !shown }
    }
    val isWhole = if (from != null) reference.text.isNotBlank() else card.fields.all { it.optional || values.getValue(it.key).text.isNotBlank() } && values.values.any { it.text.isNotBlank() }
    Two({ Button(theme, "Decline", it, enabled = !answering.busy) { answering.give(CardAnswer.Decline, ::clear) } }) {
        Button(theme, if (answering.busy) "Saving…" else "Save", it, ButtonKind.Primary, enabled = isWhole && !answering.busy) {
            val pointed = reference.text.toString().trim()
            if (from != null && !from.takes(pointed)) answering.trouble = "Use a ${from.label} reference like ${from.placeholder}."
            // An optional value that was left empty is not sent.
            else answering.give(if (from != null) CardAnswer.Reference(from.id, pointed) else CardAnswer.Secret(values.mapValues { v -> v.value.text.toString().trim() }.filterValues { it.isNotEmpty() }), ::clear)
        }
    }
}

@Composable
private fun Feedback(theme: Theme, card: ThreadCard.Feedback, answering: Answering) {
    var conversation by remember { mutableStateOf(false) }
    Title(theme, "Feedback for the T3 team", "The agent wrote this report. It leaves your machine only if you send it.")
    for ((name, words) in card.lines) Column {
        Text(name, Type.labelS, theme.text.tertiary)
        Text(words, Type.bodyM, theme.text.primary)
    }
    if (card.hasConversation) ListRow(theme, "Send the conversation too") { Toggle(theme, conversation, "Send the conversation too") { conversation = it } }
    Two({ Button(theme, "Don't send", it, enabled = !answering.busy) { answering.give(CardAnswer.Decline) } }) {
        Button(theme, "Send", it, ButtonKind.Primary, enabled = !answering.busy) { answering.give(CardAnswer.Feedback(conversation)) }
    }
}

@Composable
private fun Link(theme: Theme, card: ThreadCard.Link, answering: Answering, host: CardHost) {
    Title(theme, card.title, card.reason)
    if (card.hint.isNotEmpty()) Text(card.hint, Type.labelM, theme.text.secondary)
    Two({ Button(theme, "Decline", it, enabled = !answering.busy) { answering.give(CardAnswer.Decline) } }) {
        Button(theme, if (card.environmentId.isEmpty() && card.url.isEmpty()) "Choose machine" else "Link", it, ButtonKind.Primary, enabled = !answering.busy) { host.link(card, answering::ask) }
    }
}

@Composable
private fun Move(theme: Theme, card: ThreadCard.Move, answering: Answering, host: CardHost) {
    Title(theme, if (card.label.isEmpty()) "Move this thread to another machine?" else "Move this thread to ${card.label}?", "Its conversation and its code go with it, also what is not committed. This copy can only be read then.")
    Two({ Button(theme, "Decline", it, enabled = !answering.busy) { answering.give(CardAnswer.Decline) } }) {
        Button(theme, "Choose machine", it, ButtonKind.Primary, enabled = !answering.busy) { host.move(card) }
    }
}

@Composable
private fun Moving(theme: Theme, card: ThreadCard.Moving, answering: Answering, host: CardHost) = when (card.state) {
    MoveState.Pending -> {
        Title(theme, "Moves to ${card.label} when this turn ends", "A message keeps it here instead.")
        Button(theme, "Keep it here", Modifier.fillMaxWidth(), enabled = !answering.busy) { answering.give(CardAnswer.Keep) }
    }
    MoveState.Departing -> Title(theme, "Moving to ${card.label}…")
    MoveState.Departed -> {
        Title(theme, "This thread continues on ${card.label}", "This copy can only be read.")
        Button(theme, "Open it there", Modifier.fillMaxWidth(), ButtonKind.Primary) { host.follow(card) }
    }
    MoveState.Failed -> {
        Title(theme, "It could not move to ${card.label}", card.trouble)
        Two({ Button(theme, "Dismiss", it, enabled = !answering.busy) { answering.give(CardAnswer.Later) } }) {
            Button(theme, "Try again", it, ButtonKind.Primary, enabled = !answering.busy) { host.move(null) }
        }
    }
}

@Composable
private fun Adopt(theme: Theme, card: ThreadCard.Adopt, answering: Answering) {
    Title(theme, "It came here over a limited link", "Until you make it a normal thread, its agent can change only what ${card.label} started here and cannot use this machine's links.")
    Button(theme, if (answering.busy) "Asking…" else "Make it a normal thread", Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = !answering.busy) { answering.give(CardAnswer.Keep) }
}

@Composable
private fun Limit(theme: Theme, card: ThreadCard.Limit, answering: Answering, host: CardHost) {
    val request = card.adminRequest
    if (request != null) Title(theme, "ChatGPT usage limit reached", "You've reached your workspace's limit for using your ChatGPT plan in other apps. Copy a request to ask your workspace admin for increased usage limits.")
    else Title(theme, "Usage limit reached", listOf(card.words.trimEnd().let { if (it.lastOrNull()?.isLetterOrDigit() == true) "$it." else it }, card.resets).filter { it.isNotEmpty() }.joinToString(" "))
    if (card.canSchedule) Two({
        // T3: after the reset a snooze has nothing to wait for.
        Button(theme, if (card.snoozed) "Wake now" else "Snooze until then", it, enabled = !answering.busy) {
            if (!card.snoozed && card.passed) answering.trouble = "The limit has already reset. Resume now, or send a message." else answering.give(CardAnswer.Snooze(!card.snoozed))
        }
    }) {
        Button(theme, if (card.resumes) "Don't resume" else if (card.passed) "Resume now" else "Resume at reset", it, if (card.resumes) ButtonKind.Secondary else ButtonKind.Primary, enabled = !answering.busy) { answering.give(CardAnswer.Resume(!card.resumes)) }
    }
    if (request != null) Button(theme, "Copy request for admin", Modifier.fillMaxWidth(), icon = Icons.Copy, small = true) { host.copy(request) }
    else card.manage?.let { Button(theme, "Manage usage", Modifier.fillMaxWidth(), icon = Icons.Link, small = true) { host.openLink(it) } }
}

@Composable
private fun Child(theme: Theme, card: ThreadCard.Child, host: CardHost) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Text((if (card.side) "A side chat" else "A subagent") + if (card.approval) " asks for approval" else " has a question", Type.labelL, theme.text.primary)
        Text(card.title, Type.labelM, theme.text.secondary, maxLines = 1)
    }
    Button(theme, "Open", kind = ButtonKind.Primary, small = true) { host.openThread(card.id) }
}

/** T3's `ChildApproval`: "Approval from {title}" over the request, with every choice that the child's own card has. */
@Composable
private fun ChildApprovalCard(theme: Theme, card: ThreadCard.ChildApproval, answering: Answering, named: Boolean) {
    if (named) Text("Approval from ${card.title}", Type.labelM, theme.text.secondary, maxLines = 1)
    Title(theme, card.heading, card.why)
    if (card.text.isNotBlank()) AskedBox(theme, card.text)
    card.warning?.let { Text(it, Type.labelS, theme.status.warning) }
    if (card.choices.isEmpty()) {
        Text("The provider process for this request is no longer available. Interrupt or restart the run to continue.", Type.labelM, theme.text.secondary)
        return
    }
    AskedChoices(theme, card.choices, enabled = !answering.busy) { answering.give(CardAnswer.Decide(it.decision)) }
}

@Composable
private fun SignIn(theme: Theme, card: ThreadCard.SignIn, answering: Answering, host: CardHost) {
    Title(theme, "Sign in to ${card.server}", "The agent wants to use it. Your machine keeps the sign-in.")
    Two({ Button(theme, "Not now", it, enabled = !answering.busy) { answering.give(CardAnswer.Later) } }) {
        Button(theme, "Sign in", it, ButtonKind.Primary, enabled = !answering.busy) { host.signIn(card) }
    }
}

@Composable
private fun Preparing(theme: Theme, card: ThreadCard.Preparing, answering: Answering, host: CardHost) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Preparing the worktree", Type.titleM, theme.text.primary, Modifier.weight(1f).semantics { heading() })
        SetupTime(theme, card.view.from, card.view.to, host.clockAhead)
    }
    for (s in card.view.stages) StageLine(theme, s, card.view, host.clockAhead)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) {
        Button(theme, "Details", kind = ButtonKind.Quiet, small = true) { host.openSetup() }
        Button(theme, "Cancel", kind = ButtonKind.Quiet, small = true, enabled = !answering.busy) { answering.give(CardAnswer.Decline) }
    }
}

@Composable
private fun Setup(theme: Theme, card: ThreadCard.Setup, answering: Answering, host: CardHost) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
    Text("The worktree could not be set up", Type.labelL, theme.text.primary, Modifier.weight(1f))
    if (card.hasDetails) Button(theme, "Details", kind = ButtonKind.Quiet, small = true) { host.openSetup() }
    Button(theme, "Not now", kind = ButtonKind.Quiet, small = true, enabled = !answering.busy) { answering.give(CardAnswer.Later) }
    Button(theme, "Try again", kind = ButtonKind.Primary, small = true, enabled = !answering.busy) { answering.give(CardAnswer.Retry) }
}

/** Nothing of it reaches the agent before the user says so. */
@Composable
private fun Guest(theme: Theme, card: ThreadCard.Guest, answering: Answering) {
    Title(theme, "${card.name} wrote", "A guest of this thread. The agent has not seen it.")
    if (card.text.isNotEmpty()) Text(card.text, Type.bodyM, theme.text.primary)
    for (f in card.files) Text(f, Type.labelM, theme.text.secondary, maxLines = 1)
    Two({ Button(theme, "Dismiss", it, enabled = !answering.busy) { answering.give(CardAnswer.Decline) } }) {
        Button(theme, "Send", it, ButtonKind.Primary, enabled = !answering.busy) { answering.give(CardAnswer.Pass) }
    }
}

@Composable
private fun Stuck(theme: Theme, answering: Answering) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Text("It does not stop", Type.labelL, theme.text.primary, Modifier.weight(1f))
    Button(theme, "Force stop", kind = ButtonKind.Danger, small = true, enabled = !answering.busy) { answering.give(CardAnswer.ForceStop) }
}
