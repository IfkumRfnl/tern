// The line follows T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx (`AgentMessageFoldHeader`,
// `ThreadAutomationMessageRow`, `OpenSenderThreadButton`) at bd8b92385, MIT, see NOTICE.
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.SenderBlock
import dev.terncode.feature.thread.model.SenderMark
import dev.terncode.feature.thread.text.CardFrame

private val SenderPress = PressLook(radius = Radius.card)
private val OpenPress = PressLook(radius = Radius.input, insetY = 6.dp)
private val LineType = Type.labelM.copy(fontWeight = FontWeight(400))

/** Another agent's message, or an automation's prompt: one quiet line, so that the user's own messages stay easy to find. */
@Composable
internal fun SenderRow(theme: Theme, model: ThreadModel, cell: BlockCell) {
    val b = cell.block as? SenderBlock ?: return
    val haptics = LocalHapticFeedback.current
    val name = titleOf(model, b.sender) ?: b.name
    Box(
        Modifier.fillMaxWidth()
            .drawBehind { if (b.open) cell.look?.let { CardFrame(b.card, b.top.dp.toPx(), size.height).draw(this, it) } }
            .padding(start = bubbleLeft(cell), top = b.top.dp, end = Space.gutter),
        Alignment.CenterEnd,
    ) {
        Row(
            // Closed it is as wide as its words.
            (if (b.open) Modifier.fillMaxWidth() else Modifier.surface(theme.bg.mine, theme.edge, Radius.card))
                .tap(theme, SenderPress) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); model.toggleWhole(cell.key) }
                .semantics { stateDescription = if (b.open) "Expanded" else "Collapsed" }
                .defaultMinSize(minHeight = 44.dp)
                .padding(horizontal = 16.dp),
            Arrangement.spacedBy(8.dp),
            Alignment.CenterVertically,
        ) {
            Icon(if (b.name == "Automation" && b.sender == null) Icons.Clock else Icons.Thought, theme.text.tertiary, size = 15.dp)
            if (b.open) {
                Text(name, Type.labelM, theme.text.primary, Modifier.weight(1f), maxLines = 1)
            } else {
                val most = cell.look?.let { with(LocalDensity.current) { it.bubble.toDp() } * NAME } ?: 140.dp
                Text(name, Type.labelM, theme.text.primary, Modifier.widthIn(max = most), maxLines = 1)
                if (b.line.isNotEmpty()) Text(b.line, LineType, theme.text.secondary, Modifier.weight(1f, fill = false), maxLines = 1)
            }
            Icon(if (b.open) Icons.ChevronDown else Icons.ChevronRight, theme.text.tertiary, size = 14.dp)
        }
    }
}

/** What the sender's thread is called now; null where that is not known. */
@Composable
private fun titleOf(model: ThreadModel, sender: SenderMark?): String? {
    if (sender == null) return null
    val source = model.source
    var title by remember(source, sender) { mutableStateOf(source.titleOf(sender.threadId, sender.environmentId)) }
    LaunchedEffect(source, sender) { source.titles(sender.threadId, sender.environmentId).collect { title = it } }
    return title?.trim()?.ifEmpty { null }
}

/** Under an open message, before its time. */
@Composable
internal fun OpenSender(theme: Theme, sender: SenderMark, actions: ItemActions) {
    Text(
        "Open thread", Type.labelS, theme.text.secondary,
        Modifier.height(40.dp).tap(theme, OpenPress) { actions.openThread(sender.href, sender.title.orEmpty()) }.padding(horizontal = 10.dp).wrapContentHeight(Alignment.CenterVertically),
        maxLines = 1,
    )
}

/** How much of the card the name may take. */
private const val NAME = 0.45f
