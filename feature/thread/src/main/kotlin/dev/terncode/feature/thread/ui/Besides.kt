// Follows T3 Code apps/mobile/src/features/threads/ThreadSideChatsRow.tsx and ThreadGuestShareBar.tsx at 678a906e
// (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.confirm
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.view.SideChatMark
import dev.terncode.markdown.Target
import dev.terncode.markdown.TargetKind

private val ChipPress = PressLook(radius = Radius.bar)

/** "Side chats" and a chip for each: a tap opens it, a long press deletes it after asking. */
@Composable
internal fun SideChatsRow(theme: Theme, model: ThreadModel, overlays: Overlays, host: ThreadHost) {
    val frame by model.source.frame.collectAsState()
    val all = frame.sideChats
    if (all.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 2.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Icon(Icons.Question, theme.text.tertiary, size = 12.dp)
        Text("Side chats", Type.labelM, theme.text.secondary, maxLines = 1)
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            for (chat in all) Chip(theme, chat, overlays, host)
        }
    }
}

@Composable
private fun Chip(theme: Theme, chat: SideChatMark, overlays: Overlays, host: ThreadHost) {
    val spoken = when (chat.needs) {
        null -> "Open side chat ${chat.title}"
        "approval" -> "Open side chat ${chat.title}, needs approval"
        else -> "Open side chat ${chat.title}, needs input"
    }
    val delete = { overlays.confirm("Delete side chat?", "What was said in ${chat.title} is gone. This thread stays as it is.", "Delete side chat") { host.deleteSideChat(chat.id, chat.title) } }
    Row(
        Modifier.widthIn(max = 192.dp).defaultMinSize(minHeight = 40.dp)
            .tap(theme, ChipPress, label = spoken, onLongClick = if (host.readOnly) null else delete) { host.openMention(Target(TargetKind.THREAD, "t3-thread://v1/${chat.id}", chat.title)) }
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.surface(theme.bg.raised, radius = Radius.bar).padding(horizontal = 10.dp, vertical = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            if (chat.needs != null) Box(Modifier.size(6.dp).surface(if (chat.needs == "approval") theme.status.warning else theme.accent.text, radius = Radius.bar))
            Text(chat.title, Type.labelM, theme.text.primary, maxLines = 1)
        }
    }
}

/** Who the guest link is for, and Stop sharing after asking. */
@Composable
internal fun GuestBar(theme: Theme, model: ThreadModel, overlays: Overlays, host: ThreadHost) {
    val frame by model.source.frame.collectAsState()
    val words = frame.guest ?: return
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 2.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Icon(Icons.User, theme.text.tertiary, size = 12.dp)
        Text(words, Type.labelM, theme.text.secondary, Modifier.weight(1f), maxLines = 1)
        Button(theme, "Stop sharing", kind = ButtonKind.Quiet, small = true, enabled = !host.readOnly) {
            overlays.confirm("Stop sharing?", "The guest loses access and the link stops working.", "Stop sharing") { host.stopGuestShare() }
        }
    }
}
