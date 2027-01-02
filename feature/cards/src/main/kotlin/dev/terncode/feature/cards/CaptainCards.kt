// One request at a time over all threads of a captain, as T3 Code packages/client-runtime/src/state/captain.ts
// (captainRequests) and apps/mobile/src/features/threads at b8e36dc67 have it (MIT, see NOTICE). The looks are Tern's.
package dev.terncode.feature.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.press.tapSelectable
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.tabular

/** What a captain's thread, or the captain itself ([own]), needs from the user: its [card], or only [text], for what is done elsewhere. */
@Immutable
data class CaptainAsk(
    val id: String, val environmentId: String, val threadId: String, val title: String, val card: ThreadCard?, val text: String = "",
    val own: Boolean = false, val dismissible: Boolean = false,
) {
    val thread: String get() = "$environmentId/$threadId"

    /** In one line, for the thread's row in the list of all. */
    val words: String
        get() = when (card) {
            is ThreadCard.ChildApproval -> card.text.ifBlank { card.why }.ifBlank { card.heading }
            is ThreadCard.ChildQuestion -> card.questions.firstOrNull()?.text.orEmpty()
            is ThreadCard.Secret -> card.label
            is ThreadCard.Link -> card.reason
            else -> text
        }
}

/** What the user last did with each captain's card, by the captain. */
@Stable
class CaptainPicks {
    internal data class Pick(val id: String, val folded: Boolean)

    internal val picks = mutableStateMapOf<String, Pick>()

    /** [id]: of a request, or of a thread ([CaptainAsk.thread]) for the first thing it asks. */
    fun pick(captain: String, id: String, folded: Boolean = false) {
        picks[captain] = Pick(id, folded)
    }
}

/** What a captain and its threads ask, one card at a time. The one that is looked at stays until it is settled. */
@Composable
fun CaptainCards(theme: Theme, captain: String, asks: List<CaptainAsk>, picks: CaptainPicks, source: CardsSource, host: (CaptainAsk) -> CardHost) {
    if (asks.isEmpty()) return
    var place by remember(captain) { mutableStateOf(0) }
    val pick = picks.picks[captain]
    val picked = asks.indexOfFirst { it.id == pick?.id || it.thread == pick?.id }
    val at = if (picked >= 0) picked else place.coerceIn(0, asks.lastIndex)
    val ask = asks[at]
    val isFolded = picked >= 0 && pick?.folded == true
    LaunchedEffect(ask.id, at, isFolded) {
        place = at
        picks.pick(captain, ask.id, isFolded)
    }
    val card = ask.card
    if (card == null) {
        CardFrame(theme) {
            Head(theme, ask, at, asks.size, isFolded, { host(ask).openThread(ask.threadId) }, null) { step, folded -> picks.pick(captain, asks[at + step].id, folded) }
            if (!isFolded) Text(ask.text, Type.bodyM, theme.text.primary)
        }
        return
    }
    CardSlot(theme, card, source, host(ask), isFolded = isFolded, head = { answering ->
        Head(theme, ask, at, asks.size, isFolded, { host(ask).openThread(ask.threadId) }, if (ask.dismissible && !answering.busy) ({ answering.give(CardAnswer.Decline) }) else null) { step, folded -> picks.pick(captain, asks[at + step].id, folded) }
    })
}

/** Who asks, which a tap opens, where the card stands among them, and its two ways out of sight. */
@Composable
private fun Head(theme: Theme, ask: CaptainAsk, at: Int, count: Int, isFolded: Boolean, onOpen: () -> Unit, onDismiss: (() -> Unit)?, onPick: (step: Int, folded: Boolean) -> Unit) {
    val title = if (ask.own) "Captain" else ask.title
    Row(Modifier.into(6.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).then(if (ask.own) Modifier.semantics(mergeDescendants = true) { contentDescription = "$title needs you" } else Modifier.tap(theme, AskerPress, label = "Open its thread", onClick = onOpen).semantics { contentDescription = "$title needs you" })
                .defaultMinSize(minHeight = 40.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Icon(Icons.Question, theme.status.warning, size = 17.dp)
            Text(title, ASKER, theme.text.primary, Modifier.weight(1f, fill = false), maxLines = 1)
        }
        if (count > 1) {
            HeadButton(theme, Icons.ChevronRight, "Previous request", at > 0, Modifier.rotate(180f)) { onPick(-1, false) }
            Text("${at + 1} of $count", COUNT, theme.text.secondary, maxLines = 1)
            HeadButton(theme, Icons.ChevronRight, "Next request", at < count - 1) { onPick(1, false) }
        }
        HeadButton(theme, Icons.ChevronDown, if (isFolded) "Show the request" else "Hide the request", true, if (isFolded) Modifier.rotate(180f) else Modifier) { onPick(0, !isFolded) }
        if (onDismiss != null) HeadButton(theme, Icons.Close, "Dismiss without answering", true, onClick = onDismiss)
    }
}

@Composable
private fun HeadButton(theme: Theme, icon: IconShape, label: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    modifier.size(36.dp, 40.dp).tap(theme, AskerPress, enabled = enabled, onClick = onClick).semantics { contentDescription = label }, Alignment.Center,
) { Icon(icon, if (enabled) theme.text.secondary else theme.text.tertiary.copy(alpha = 0.4f), size = 16.dp) }

/** The room that the buttons have around their marks reaches [up] into what is above and below, and [end] into the card's edge. */
private fun Modifier.into(up: Dp, end: Dp): Modifier = layout { m, c ->
    val p = m.measure(c.copy(minWidth = c.maxWidth + end.roundToPx(), maxWidth = c.maxWidth + end.roundToPx()))
    val over = up.roundToPx()
    layout(c.maxWidth, p.height - 2 * over) { p.place(0, -over) }
}

/** The questions of one thread, answered with one Submit, as on the thread's own card. */
@Composable
internal fun ChildQuestionCard(theme: Theme, card: ThreadCard.ChildQuestion, answering: Answering, host: CardHost) {
    if (card.questions.isEmpty() || !card.live) {
        Title(theme, if (card.questions.isEmpty()) "It has a question" else card.questions.first().text, if (card.live) "" else "Its session ended before you answered. Ask the captain to pick it up again.")
        Button(theme, "Open the thread", Modifier.fillMaxWidth(), ButtonKind.Primary) { host.openThread(card.threadId) }
        return
    }
    val picked = remember { mutableStateMapOf<String, List<String>>() }
    val words = remember { card.questions.associate { it.id to TextFieldState() } }
    for (q in card.questions) {
        val own = words.getValue(q.id)
        Title(theme, q.text, q.about)
        // Words of one's own take the marks off, a choice takes the words away (T3's draft rules).
        LaunchedEffect(own) { snapshotFlow { own.text.isNotBlank() }.collect { if (it) picked -= q.id } }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (c in q.choices) Answer(theme, c, c.value in picked[q.id].orEmpty(), q.multi, !answering.busy) {
                own.clearText()
                val now = picked[q.id].orEmpty()
                picked[q.id] = if (!q.multi) listOf(c.value) else if (c.value in now) now - c.value else now + c.value
            }
            if (q.own) TextField(theme, own, "Your own answer to ${q.text}", placeholder = "Or type an answer")
        }
    }
    val one = HashMap<String, String>()
    val many = HashMap<String, List<String>>()
    val isWhole = card.questions.all { q ->
        val own = words.getValue(q.id).text.toString().trim()
        val marks = picked[q.id].orEmpty()
        when {
            own.isNotEmpty() -> true.also { one[q.id] = own }
            q.multi && marks.size >= q.least -> true.also { many[q.id] = marks }
            !q.multi && marks.isNotEmpty() -> true.also { one[q.id] = marks.first() }
            else -> !q.required
        }
    }
    Button(theme, if (answering.busy) "Sending…" else if (card.questions.size == 1) "Submit answer" else "Submit answers", Modifier.fillMaxWidth(), if (isWhole) ButtonKind.Primary else ButtonKind.Secondary, enabled = isWhole && !answering.busy) {
        answering.give(CardAnswer.Answers(one, many))
    }
}

@Composable
private fun Answer(theme: Theme, answer: AskedAnswer, on: Boolean, multi: Boolean, enabled: Boolean, onClick: () -> Unit) = Column(
    Modifier.tapSelectable(theme, on, AnswerPress, enabled, if (multi) Role.Checkbox else Role.RadioButton, onClick)
        .surface(if (on) theme.accent.subtle else theme.bg.inset, if (on) theme.accent.base else theme.stroke.subtle, 16.dp)
        .fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(horizontal = 14.dp, vertical = 12.dp),
    Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
) {
    Text(answer.label, Type.labelL, theme.text.primary)
    if (answer.about.isNotEmpty() && answer.about != answer.label) Text(answer.about, Type.labelM, theme.text.secondary)
}

private val AskerPress = PressLook(radius = 10.dp)
private val AnswerPress = PressLook(radius = 16.dp)
private val ASKER = Type.labelL.copy(fontWeight = FontWeight.SemiBold)
private val COUNT = Type.labelM.tabular()
