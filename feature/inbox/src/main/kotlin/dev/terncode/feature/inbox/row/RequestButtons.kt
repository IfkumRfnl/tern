package dev.terncode.feature.inbox.row

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.model.AnswerPhase
import dev.terncode.feature.inbox.model.GroupOutline
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.RowAnswer
import dev.terncode.feature.inbox.model.RowRequest
import kotlinx.coroutines.delay

/** How long the buttons of a request ignore taps after they appeared or moved. */
internal const val GUARD_MS = 250L

/**
 * `.racts`: Deny and Allow, or Deny and Review when the row does not show the whole command. [guardRound] changes when
 * the row may have moved: the buttons are inert again.
 */
@Composable
internal fun RequestButtons(row: InboxRow, request: RowRequest, ctx: RowContext, touch: RowTouch, guardRound: Int, outline: GroupOutline? = null) {
    val answer = ctx.handler.answer(row)
    val machine = ctx.machines[row.key.environmentId]
    val shows = requestShows(answer, machine, remember(row, ctx, outline) { ctx.shape(row, outline).showsCommand })
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 50.dp)
            .padding(start = 9.dp, end = 9.dp, bottom = 10.dp),
        Arrangement.End,
        Alignment.CenterVertically,
    ) {
        // Another request, other words or another choice is another pair of buttons: a press that began on the old one ends,
        // and the guard starts anew.
        key(buttonsKey(request, shows.choice)) {
            if (shows.words.isNotEmpty()) Said(shows, ctx)
            if (shows.choice != RowChoice.Nothing) Choices(row, ctx, touch, guardRound, shows.choice)
        }
    }
}

/** Where this is another one, the buttons are others. */
internal fun buttonsKey(request: RowRequest, choice: RowChoice): Any = listOf(request.id, request.kind, request.command, choice)

internal enum class RowChoice { Nothing, Review, DenyReview, DenyAllow }

/** [mark]: the machine has the answer. */
internal class RequestShows(val words: String, val choice: RowChoice, val mark: Boolean? = null)

/** No button while an answer stands, and none that answers while the machine is not there or its rows are old. */
internal fun requestShows(answer: RowAnswer, machine: Machine?, fits: Boolean): RequestShows {
    val words = answer.words(machine?.name.orEmpty())
    return when {
        answer.phase == AnswerPhase.Given -> RequestShows(words, RowChoice.Nothing, answer.allow)
        answer.stands -> RequestShows(words, RowChoice.Nothing)
        machine?.live != true -> RequestShows(if (machine?.online == true) "Catching up" else "Waiting for ${machine?.name ?: "the machine"}", RowChoice.Review)
        else -> RequestShows(words, if (fits) RowChoice.DenyAllow else RowChoice.DenyReview)
    }
}

@Composable
private fun Choices(row: InboxRow, ctx: RowContext, touch: RowTouch, guardRound: Int, choice: RowChoice) {
    var guarded by remember(guardRound) { mutableStateOf(true) }
    LaunchedEffect(guardRound) {
        delay(GUARD_MS)
        guarded = false
    }
    val allow = choice == RowChoice.DenyAllow
    val shape = Modifier.noSwipe(touch).defaultMinSize(minWidth = 92.dp)
    if (choice != RowChoice.Review) {
        Button(ctx.theme, "Deny", shape, small = true, guarded = guarded) { ctx.handler.deny(row) }
        Spacer(Modifier.width(8.dp))
    }
    Button(
        ctx.theme,
        if (allow) "Allow" else "Review",
        shape,
        kind = if (allow) ButtonKind.Primary else ButtonKind.Secondary,
        small = true,
        guarded = guarded,
    ) { if (allow) ctx.handler.allow(row) else ctx.handler.open(row) }
}

/** Tells the row's swipe that this touch is a button's. Children see an event before the row does. */
private fun Modifier.noSwipe(touch: RowTouch): Modifier = pointerInput(touch) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent().changes.forEach { if (it.changedToDownIgnoreConsumed()) touch.onButton(it.uptimeMillis) }
    }
}

@Composable
private fun RowScope.Said(shows: RequestShows, ctx: RowContext) {
    val ink = ctx.theme.text.tertiary
    if (shows.mark != null) {
        Icon(if (shows.mark) Icons.Check else Icons.Close, ink, size = 16.dp)
        Spacer(Modifier.width(4.dp))
    }
    val last = shows.choice == RowChoice.Nothing
    Text(shows.words, Type.labelM, ink, Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 1)
    if (!last) Spacer(Modifier.width(10.dp))
}
