package dev.terncode.feature.composer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.model.sendLine

/** `.sline` and `.sfail`: what became of a message, under its bubble. Nothing at all once there is nothing to say. */
@Composable
fun SendStatus(theme: Theme, message: OutgoingMessage, onRetry: () -> Unit, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    val line = sendLine(message.state, message.note, message.canEdit) ?: return
    val buttons = line.retry != null || line.edit
    val ink = when {
        line.bad -> theme.status.dangerText
        message.state == SendState.Retrying || message.state == SendState.Unknown || message.state == SendState.Unproven -> theme.status.warning
        else -> theme.text.tertiary
    }
    Row(
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = if (buttons) 48.dp else 28.dp)
            .padding(start = 16.dp, top = 2.dp, end = if (buttons) 4.dp else 16.dp),
        if (buttons) Arrangement.Start else Arrangement.End,
        Alignment.CenterVertically,
    ) {
        Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
            message.state.icon()?.let { Icon(it, ink, size = 14.dp) }
            Text(line.text, Type.labelS, ink, maxLines = 1)
        }
        if (buttons) Spacer(Modifier.weight(1f))
        if (line.edit) TextButton(theme, "Edit", onEdit)
        line.retry?.let { TextButton(theme, it, onRetry) }
    }
}

private fun SendState.icon(): IconShape? = when (this) {
    SendState.Sent -> Icons.Check
    SendState.Retrying, SendState.Unknown, SendState.Unproven -> Icons.Refresh
    SendState.NotDelivered, SendState.NotSent, SendState.Refused, SendState.Unfindable, SendState.Unreadable -> Icons.Warning
    SendState.Sending, SendState.Waiting, SendState.Done -> null
}

private val ButtonPress = PressLook(radius = Radius.input)

/** `.tbtn` */
@Composable
internal fun TextButton(theme: Theme, text: String, onClick: () -> Unit) {
    Box(
        Modifier.tap(theme, ButtonPress, onClick = onClick).defaultMinSize(48.dp, 48.dp).padding(horizontal = 12.dp),
        Alignment.Center,
    ) { Text(text, Type.labelL, theme.accent.text, maxLines = 1) }
}
