// The layout follows T3 Code apps/mobile/src/features/threads/PendingUserInputCard.tsx at a721f863 (MIT, see NOTICE).
package dev.terncode.feature.composer.request

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.IconButton
import dev.terncode.feature.composer.AttachmentRow
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.guard
import dev.terncode.design.press.tap
import dev.terncode.design.press.tapSelectable
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.Question
import dev.terncode.feature.composer.model.QuestionChoice
import dev.terncode.feature.composer.model.QuestionForm
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.answerable
import dev.terncode.feature.composer.model.canDismiss
import dev.terncode.feature.composer.model.isSelected

/** Every question of the request at once, answered with one Submit, as in T3. A tap on the head folds it to a bar. */
@Composable
internal fun Questions(theme: Theme, control: RequestControl, r: QuestionsRequest) {
    if (r.questions.isEmpty()) return
    if (control.isFolded(r)) return Folded(theme, r) { control.fold(r, false) }
    val form = control.form(r)
    val notice = control.notice(r)
    val guard = rememberGuard(r.asked, notice ?: Unit)
    val open = answerable(r) && notice == null
    Column(
        Modifier.guarded(guard).semantics { paneTitle = "User input needed" }.padding(15.dp),
        Arrangement.spacedBy(10.dp),
    ) {
        // At most a little more than half the screen, and what the keyboard leaves of it after the bars, the buttons and the
        // composer: those stay in sight.
        val density = LocalDensity.current
        val screen = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
        val ime = with(density) { WindowInsets.ime.getBottom(this).toDp() }
        val most = minOf(screen * 0.55f, screen - ime - AROUND).coerceAtLeast(120.dp)
        Column(Modifier.heightIn(max = most).verticalScroll(rememberScrollState()), Arrangement.spacedBy(14.dp)) {
            status(r, notice)?.let { Text(it, Type.labelM, theme.text.secondary) }
            if (!answerable(r)) Text(GONE, Type.labelL, theme.text.secondary)
            for (q in r.questions) {
                key(q.id) { Asked(theme, control, r, q, form, open, guard, if (q === r.questions.first()) ({ control.fold(r, true) }) else null) }
            }
        }
        if (notice == null) Ends(theme, control, r, form, guard)
    }
}

/** What became of an earlier answer, or why there are no buttons. */
private fun status(r: QuestionsRequest, notice: String?): String? = when {
    // It may have been the dismissal.
    notice != null -> if (r.answered == AnswerState.Unknown && r.offer.dismissible) "Not confirmed yet" else notice
    r.answered == AnswerState.NotDelivered -> "Not delivered"
    r.answered == AnswerState.NotSent -> if (r.offer.dismissible) "Not sent" else "Your answers were not sent"
    else -> null
}

/** T3's bar: the card folded away, the thread above it readable. */
@Composable
private fun Folded(theme: Theme, r: QuestionsRequest, onOpen: () -> Unit) {
    val count = r.questions.size
    val words = if (count == 1) "1 question" else "$count questions"
    Row(
        Modifier
            .tap(theme, BarPress, label = "Open user input, $words", onClick = onOpen)
            .fillMaxWidth()
            .defaultMinSize(minHeight = 46.dp)
            .padding(start = 16.dp, end = 16.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Text("Waiting for your answer", Type.labelL, theme.text.primary, maxLines = 1)
        Text(words, Type.labelS, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
        Icon(Icons.ChevronDown, theme.text.secondary, Modifier.rotate(180f), size = 14.dp)
    }
}

@Composable
private fun Asked(theme: Theme, control: RequestControl, r: QuestionsRequest, q: Question, form: QuestionForm, open: Boolean, guard: Guard, onFold: (() -> Unit)?) {
    val draft = form.draft(q)
    Column(Modifier.padding(top = 2.dp), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.Top) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(q.text, Type.titleM, theme.text.primary, Modifier.semantics { heading() })
                if (q.about.isNotEmpty()) Text(q.about, Type.labelM, theme.text.tertiary)
            }
            // The first one has the button that folds them all.
            if (onFold != null) Box(Modifier.tap(theme, HeadPress, label = "Fold the questions", onClick = onFold).size(32.dp).surface(theme.bg.track, radius = 16.dp), Alignment.Center) {
                Icon(Icons.ChevronDown, theme.text.secondary, size = 14.dp)
            }
        }
        for ((i, c) in q.choices.withIndex()) {
            key(i) {
                Choice(theme, c, q.isSelected(draft, c), q.rules.multi, open, guard) { guard.tap { control.pick(r, q, c) } }
            }
        }
        if (q.rules.allowsOther) Custom(theme, q, draft.custom, open) { control.write(r, q, it) }
        if (q.rules.allowsOther) Files(theme, control, r, q, open)
    }
}

/** What goes with the answer to [q]: the files, and the way to add one (T3's QuestionAttachments). */
@Composable
private fun Files(theme: Theme, control: RequestControl, r: QuestionsRequest, q: Question, open: Boolean) {
    val files = r.files[q.id].orEmpty()
    if (files.isNotEmpty()) AttachmentRow(theme, files, control::removeFile, control::retryFile)
    if (!open) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(theme, Icons.Plus, "Attach to the answer to ${q.text}", size = 20.dp) { control.attach(r, q) }
        Text(if (files.isEmpty()) "Attach files" else "Attach more", Type.labelM, theme.text.secondary)
    }
}

@Composable
private fun Choice(theme: Theme, c: QuestionChoice, on: Boolean, multi: Boolean, open: Boolean, guard: Guard, onClick: () -> Unit) {
    Column(
        Modifier
            .guard(!guard.open)
            .tapSelectable(theme, on, ChoicePress, open && guard.open, if (multi) Role.Checkbox else Role.RadioButton, onClick)
            .surface(if (on) theme.accent.subtle else theme.bg.inset, if (on) theme.accent.base else theme.stroke.subtle, BOX)
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        Arrangement.spacedBy(2.dp),
    ) {
        Text(c.label, Label, theme.text.primary)
        if (c.about.isNotEmpty() && c.about != c.label) Text(c.about, About, theme.text.secondary)
    }
}

/** "Or type a custom answer": typing takes the mark off the choices, a choice clears it (T3's draft rules). */
@Composable
private fun Custom(theme: Theme, q: Question, custom: String?, open: Boolean, onText: (String) -> Unit) {
    val state = rememberTextFieldState(custom.orEmpty())
    LaunchedEffect(state) { snapshotFlow { state.text.toString() }.collect(onText) }
    // A choice cleared the words.
    LaunchedEffect(custom) { if (custom.isNullOrEmpty() && state.text.isNotEmpty()) state.clearText() }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val ink = remember(theme) { Type.bodyL.copy(color = theme.text.primary) }
    val caret = remember(theme) { SolidColor(theme.text.primary) }
    val many = q.rules.initial != null
    // The keyboard shrinks the scroll around the field as it comes up: the field follows into sight.
    val seen = remember { BringIntoViewRequester() }
    val ime = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(focused, ime) { if (focused) seen.bringIntoView() }
    BasicTextField(
        state,
        Modifier
            .bringIntoViewRequester(seen)
            .fillMaxWidth()
            .surface(theme.bg.inset, if (focused) theme.accent.base else theme.stroke.strong, BOX)
            .defaultMinSize(minHeight = 52.dp)
            .padding(horizontal = 14.dp, vertical = 13.dp)
            .semantics { contentDescription = "Custom answer to ${q.text}" },
        enabled = open,
        textStyle = ink,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        lineLimits = if (many) TextFieldLineLimits.MultiLine(maxHeightInLines = 6) else TextFieldLineLimits.SingleLine,
        interactionSource = source,
        cursorBrush = caret,
        decorator = TextFieldDecorator { inner ->
            Box {
                if (state.text.isEmpty()) Text("Or type a custom answer", Type.bodyL, theme.text.tertiary, Modifier.clearAndSetSemantics { }, maxLines = 1)
                inner()
            }
        },
    )
}

/** Submit, which waits for every answer the request needs, and below it, quiet, the way out that T3 offers. */
@Composable
private fun Ends(theme: Theme, control: RequestControl, r: QuestionsRequest, form: QuestionForm, guard: Guard) {
    val ready = answerable(r) && form.answers(r.files) != null
    Column(Modifier.padding(top = 2.dp), Arrangement.spacedBy(4.dp)) {
        if (answerable(r)) {
            Button(
                theme, if (r.questions.size == 1) "Submit answer" else "Submit answers", Modifier.fillMaxWidth(), if (ready) ButtonKind.Primary else ButtonKind.Secondary,
                enabled = ready, guarded = !guard.open,
            ) { guard.tap { control.submit(r) } }
        }
        if (canDismiss(r)) {
            Button(theme, "Dismiss without answering", Modifier.fillMaxWidth(), ButtonKind.Quiet, guarded = !guard.open) { guard.tap { control.dismiss(r) } }
        }
    }
}

/** Also of the approval card. */
internal const val GONE = "The provider process for this request is no longer available. Interrupt or restart the run to continue."

/** The status and top bars, the card's buttons, and the composer under it. */
private val AROUND = 320.dp
private val BOX = 16.dp
private val Label = Type.ui(14f, 20f, 600)
private val About = Type.ui(14f, 20f, 400)
private val ChoicePress = PressLook(radius = 16.dp)
private val HeadPress = PressLook(radius = 12.dp)
private val BarPress = PressLook(radius = 24.dp)
