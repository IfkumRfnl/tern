package dev.terncode.feature.composer.request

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.AskedBox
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
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.approvalOptions
import dev.terncode.feature.composer.model.approvalTitle

/** `.reqslot`: the request the agent waits for, over the composer. Another request is another card. */
@Composable
fun RequestSlot(theme: Theme, control: RequestControl, modifier: Modifier = Modifier) {
    val r = control.shown ?: return
    // The very words: another text under the same id is another card.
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

/** T3's `PendingApprovalCard`: whatever the agent asks, every choice that the provider offers is a button. */
@Composable
private fun Approval(theme: Theme, control: RequestControl, r: ApprovalRequest) {
    val notice = control.notice(r)
    // What the screen and the keyboard leave: on a low screen the card scrolls, so that every button can be reached.
    val density = LocalDensity.current
    val screen = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val ime = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val most = minOf(screen * 0.75f, screen - ime - 200.dp).coerceAtLeast(160.dp)
    Column(Modifier.semantics { paneTitle = "Approval" }.heightIn(max = most).verticalScroll(rememberScrollState())) {
        ApprovalHead(theme, control, r)
        if (r.files.isNotEmpty()) FileRows(theme, r) { control.composer.host.openChanges(r) }
        if (r.text.isNotBlank()) AskedBox(theme, r.text, Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp), if (r.kind == ApprovalKind.Command) "$ " else "")
        if (r.place.isNotEmpty() || control.composer.state.thread.machine.isNotEmpty()) {
            Text(where(r, control.composer.state.thread.machine), Type.labelS, theme.text.tertiary, Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp))
        }
        for (words in warnings(r)) Text(words, Type.labelS, theme.status.warning, Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp))
        r.offer.override?.let { WhyAsked(theme, it) }
        when {
            notice != null -> Notice(theme, notice)
            !r.offer.live -> Notice(theme, GONE)
            else -> ApprovalButtons(theme, control, r)
        }
    }
}

/** T3's own explanation of this one request, behind its question as there. */
@Composable
private fun WhyAsked(theme: Theme, override: AccessOverride) {
    var isOpen by remember { mutableStateOf(false) }
    Column(
        Modifier.tap(theme) { isOpen = !isOpen }.fillMaxWidth().semantics { if (isOpen) collapse { isOpen = false; true } else expand { isOpen = true; true } }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text("Why am I being asked this?", Type.labelM.copy(textDecoration = TextDecoration.Underline), theme.text.secondary)
        if (isOpen) Text(override.words, Type.labelS, theme.text.secondary, Modifier.padding(top = 4.dp))
    }
}

/** The folder the request names, else the project; [thread] is the thread's own place, "in project on machine". */
internal fun where(r: ApprovalRequest, thread: String): String {
    if (r.place.isEmpty()) return thread
    val machine = thread.substringAfterLast(" on ", "")
    return if (machine.isEmpty()) "in ${r.place}" else "in ${r.place} on $machine"
}

/** What became of an answer stands above what a choice would mean; neither hides the other. */
internal fun warnings(r: ApprovalRequest): List<String> = listOfNotNull(
    when (r.answered) {
        AnswerState.NotSent -> "Your answer was not sent"
        AnswerState.NotDelivered -> "Your answer was not delivered"
        else -> null
    },
    // The provider's own words.
    approvalOptions(r).firstNotNullOfOrNull { it.warning },
)

@Composable
private fun ApprovalHead(theme: Theme, control: RequestControl, r: ApprovalRequest) {
    val at = remember { Anchor() }
    Row(Modifier.padding(start = 16.dp, end = 4.dp)) {
        Column(Modifier.weight(1f).padding(top = 14.dp)) {
            Text(approvalTitle(r), Type.titleM, theme.text.primary, Modifier.semantics { heading() })
            if (r.why.isNotEmpty()) Text(r.why, Type.labelM, theme.text.secondary, Modifier.padding(top = 2.dp))
        }
        Box(Modifier.padding(start = 4.dp, top = 5.dp)) {
            IconButton(theme, Icons.More, "More choices", Modifier.anchor(at), size = 22.dp) { control.more(r, at.bounds()) }
        }
    }
}

@Composable
private fun FileRows(theme: Theme, r: ApprovalRequest, onOpen: () -> Unit) {
    Column(Modifier.padding(top = 8.dp).heightIn(max = 192.dp).verticalScroll(rememberScrollState())) {
        for (f in r.files) FileRow(theme, f, onOpen)
    }
}

@Composable
private fun FileRow(theme: Theme, f: ChangedFile, onOpen: () -> Unit) {
    val style = remember(theme) { Type.code(13f, 19f).copy(color = theme.text.primary, textDirection = TextDirection.Ltr) }
    Row(
        Modifier.tap(theme, onClick = onOpen).fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(start = 16.dp, end = 12.dp),
        Arrangement.spacedBy(10.dp),
        Alignment.CenterVertically,
    ) {
        BasicText(f.path, Modifier.weight(1f), style, overflow = TextOverflow.Ellipsis, maxLines = 1)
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

/** T3's buttons, one over the other: what allows it once first, what refuses it in red. */
@Composable
private fun ApprovalButtons(theme: Theme, control: RequestControl, r: ApprovalRequest) {
    Column(Modifier.padding(start = 15.dp, top = 12.dp, end = 15.dp, bottom = 15.dp), Arrangement.spacedBy(8.dp)) {
        for (o in approvalOptions(r)) {
            val kind = when (o.decision) {
                Decision.Accept -> ButtonKind.Primary
                Decision.Decline -> ButtonKind.Danger
                else -> ButtonKind.Secondary
            }
            Button(theme, o.label, Modifier.fillMaxWidth(), kind) { control.decide(r, o.decision) }
        }
    }
}

/** Shared with the question card. */
internal val NoFill = Color.Transparent
