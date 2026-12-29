package dev.terncode.feature.composer.request

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.anchor
import dev.terncode.design.press.tap
import dev.terncode.design.text.PlainText
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.tabular
import dev.terncode.feature.composer.appear
import dev.terncode.feature.composer.model.AccessOverride
import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.ApprovalKind
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ChangedFile
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.FILES_ON_CARD
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.approvalTitle
import dev.terncode.feature.composer.model.hasNoWords
import dev.terncode.feature.composer.model.offersAllow
import dev.terncode.feature.composer.model.offersDeny
import dev.terncode.feature.composer.model.showsItself

/** `.reqslot`: the request the agent waits for, over the composer. Another request is another card. */
@Composable
fun RequestSlot(theme: Theme, control: RequestControl, modifier: Modifier = Modifier) {
    val r = control.shown ?: return
    // The very words: another text under the same id is another card, with a guard of its own.
    key(r.asked) {
        Column(
            modifier
                .appear(dy = 10.dp)
                .padding(vertical = 8.dp)
                .fillMaxWidth()
                // Folded, a question is a bar of T3's shape.
                .surface(theme.bg.raised, theme.stroke.strong, if (control.isFolded(r)) Radius.bar else Radius.card)
                .padding(1.dp),
        ) {
            when (r) {
                is ApprovalRequest -> Approval(theme, control, r)
                is QuestionsRequest -> Questions(theme, control, r)
            }
        }
    }
}

@Composable
private fun Approval(theme: Theme, control: RequestControl, r: ApprovalRequest) {
    val notice = control.notice(r)
    val guard = rememberGuard(r.asked, listOf(r.answered, notice))
    // What the card cannot show whole it does not allow: the layout has the last word.
    var fits by remember(r.asked) { mutableStateOf<Boolean?>(null) }
    Column(Modifier.guarded(guard).semantics { paneTitle = "Approval" }) {
        ApprovalHead(theme, control, r) { fits == true }
        if (hasNoWords(r)) {
            Text(NO_WORDS, Type.labelM, theme.text.secondary, Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp))
        } else if (r.kind == ApprovalKind.FileChange) {
            FileRows(theme, r, { fits = it }) { control.composer.host.openChanges(r) }
        } else {
            CommandBox(theme, r) { fits = it }
            if (r.place.isNotEmpty() || control.composer.state.thread.machine.isNotEmpty()) {
                Text(where(r, control.composer.state.thread.machine), Type.labelS, theme.text.tertiary, Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp))
            }
        }
        for (words in warnings(r)) Text(words, Type.labelS, theme.status.warning, Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp))
        r.offer.override?.let { WhyAsked(theme, it) }
        when {
            notice != null -> Notice(theme, notice)
            !r.offer.live -> Notice(theme, GONE)
            else -> ApprovalButtons(theme, control, r, guard, fits)
        }
    }
}

/** T3's own explanation of this one request. */
@Composable
internal fun WhyAsked(theme: Theme, override: AccessOverride) {
    Text("Why am I being asked this?", Type.labelM, theme.text.secondary, Modifier.padding(start = 16.dp, top = 10.dp, end = 16.dp))
    Text(override.words, Type.labelS, theme.text.secondary, Modifier.padding(start = 16.dp, top = 2.dp, end = 16.dp))
}

/** The folder the request names, else the project; [thread] is the thread's own place, "in project on machine". */
internal fun where(r: ApprovalRequest, thread: String): String {
    if (r.place.isEmpty()) return thread
    val machine = thread.substringAfterLast(" on ", "")
    return if (machine.isEmpty()) "in ${r.place}" else "in ${r.place} on $machine"
}

/** What became of an answer stands above what Allow would mean; neither hides the other. */
internal fun warnings(r: ApprovalRequest): List<String> = listOfNotNull(
    when (r.answered) {
        AnswerState.NotSent -> "Your answer was not sent"
        AnswerState.NotDelivered -> "Your answer was not delivered"
        else -> null
    },
    "Holds characters that do not show".takeIf {
        r.kind != ApprovalKind.FileChange && r.text.isNotBlank() && !showsItself(r) && r.text.lines().any { PlainText.parts(it).any { p -> p.named } }
    },
    allowWarning(r),
)

/** The provider's own words about allowing this one. */
internal fun allowWarning(r: ApprovalRequest): String? = r.offer.options?.firstOrNull { it.decision == Decision.Accept }?.warning

@Composable
private fun ApprovalHead(theme: Theme, control: RequestControl, r: ApprovalRequest, whole: () -> Boolean) {
    val at = remember { Anchor() }
    Row(Modifier.padding(start = 16.dp, end = 4.dp)) {
        Column(Modifier.weight(1f).padding(top = 14.dp)) {
            Text(approvalTitle(r), Type.titleM, theme.text.primary, Modifier.semantics { heading() })
            if (r.why.isNotEmpty()) Text(r.why, Type.labelM, theme.text.secondary, Modifier.padding(top = 2.dp))
        }
        Box(Modifier.padding(start = 4.dp, top = 5.dp)) {
            IconButton(theme, Icons.More, "More choices", Modifier.anchor(at), size = 22.dp) { control.more(r, whole(), at.bounds()) }
        }
    }
}

/** `.rqc`: at most 152 dp, the rest is a scroll away; then the button opens it instead of allowing it. */
@Composable
private fun CommandBox(theme: Theme, r: ApprovalRequest, onFits: (Boolean) -> Unit) {
    val words = remember(theme, r) { commandText(theme, r) }
    val whole = remember(r) { showsItself(r) }
    val style = remember(theme) { Type.codeBlock.copy(color = theme.text.primary, textDirection = TextDirection.Ltr) }
    Box(
        Modifier
            .padding(start = 16.dp, top = 12.dp, end = 16.dp)
            .fillMaxWidth()
            .surface(theme.bg.inset, theme.stroke.subtle, Radius.input)
            .padding(1.dp)
            .heightIn(max = 150.dp)
            .verticalScroll(rememberScrollState())
            .layout { m, c ->
                val p = m.measure(c)
                onFits(whole && p.height <= 150.dp.roundToPx())
                layout(p.width, p.height) { p.place(0, 0) }
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) { BasicText(words, style = style) }
}

/** What was not plain has a name in amber; more than the card holds is cut, and then cannot be allowed here. */
private fun commandText(theme: Theme, r: ApprovalRequest): AnnotatedString = buildAnnotatedString {
    if (r.kind == ApprovalKind.Command) withStyle(SpanStyle(theme.text.tertiary)) { append("$ ") }
    r.text.take(CARD_LETTERS).split('\n').forEachIndexed { i, line ->
        if (i > 0) append('\n')
        appendParts(theme, line)
    }
}

internal fun AnnotatedString.Builder.appendParts(theme: Theme, line: String) {
    for (p in PlainText.parts(line)) {
        if (p.named) withStyle(SpanStyle(theme.status.warning)) { append(p.text) } else append(p.text)
    }
}

/** The card shows some eight lines; a command longer than it may be is not laid out to the end. */
private const val CARD_LETTERS = 2_001

@Composable
private fun FileRows(theme: Theme, r: ApprovalRequest, onFits: (Boolean) -> Unit, onOpen: () -> Unit) {
    val whole = remember(r) { showsItself(r) }
    val cut = remember(r) { mutableStateMapOf<Int, Boolean>() }
    Column(Modifier.padding(top = 8.dp).heightIn(max = (FILES_ON_CARD * 48).dp).verticalScroll(rememberScrollState())) {
        r.files.forEachIndexed { i, f ->
            FileRow(theme, f, onOpen) {
                cut[i] = it
                onFits(whole && cut.size == r.files.size && cut.values.none { c -> c })
            }
        }
    }
}

@Composable
private fun FileRow(theme: Theme, f: ChangedFile, onOpen: () -> Unit, onCut: (Boolean) -> Unit) {
    val path = remember(theme, f) { buildAnnotatedString { appendParts(theme, f.path) } }
    val style = remember(theme) { Type.code(13f, 19f).copy(color = theme.text.primary, textDirection = TextDirection.Ltr) }
    Row(
        Modifier.tap(theme, onClick = onOpen).fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(start = 16.dp, end = 12.dp),
        Arrangement.spacedBy(10.dp),
        Alignment.CenterVertically,
    ) {
        BasicText(path, Modifier.weight(1f), style, onTextLayout = { onCut(it.hasVisualOverflow) }, overflow = TextOverflow.Ellipsis, maxLines = 1)
        Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "${f.added} added, ${f.removed} removed" }, Arrangement.spacedBy(5.dp)) {
            if (f.added > 0 || f.removed == 0) Text("+${f.added}", Digits, theme.status.success, maxLines = 1)
            if (f.removed > 0) Text("−${f.removed}", Digits, theme.status.dangerText, maxLines = 1)
        }
        Icon(Icons.ChevronRight, theme.text.tertiary, size = 16.dp)
    }
}

private val Digits = Type.ui(12f, 16f, 500).tabular()

@Composable
private fun Notice(theme: Theme, text: String) {
    Text(text, Type.labelM, theme.text.secondary, Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite })
}

/** Deny, and Allow only where the whole of it stands on the card; otherwise the button opens it. */
@Composable
private fun ApprovalButtons(theme: Theme, control: RequestControl, r: ApprovalRequest, guard: Guard, fits: Boolean?) {
    // Before the first layout there is only a guess, and the guard is still closed.
    val allow = offersAllow(r) && !hasNoWords(r) && (fits ?: showsItself(r))
    Row(Modifier.padding(start = 15.dp, top = 12.dp, end = 15.dp, bottom = 15.dp), Arrangement.spacedBy(8.dp)) {
        if (offersDeny(r)) {
            Button(theme, "Deny", Modifier.weight(1f), guarded = !guard.open) { guard.tap { control.decide(r, Decision.Decline) } }
        }
        val primary = if (allow) ButtonKind.Primary else ButtonKind.Secondary
        Button(theme, if (allow) "Allow" else "Review", Modifier.weight(1f), primary, guarded = !guard.open) {
            guard.tap { if (allow && fits == true) control.decide(r, Decision.Accept) else openReview(theme, control, r) }
        }
    }
}

private fun openReview(theme: Theme, control: RequestControl, r: ApprovalRequest) {
    if (r.kind == ApprovalKind.FileChange && !hasNoWords(r)) {
        control.composer.host.openChanges(r)
        return
    }
    lateinit var close: () -> Unit
    val sheet = control.composer.overlays.openSheet(approvalTitle(r)) { ReviewSheet(theme, control, r) { close() } }
    close = sheet::close
}

internal const val NO_WORDS = "It came without words."

/** Shared with the question card. */
internal val NoFill = Color.Transparent
