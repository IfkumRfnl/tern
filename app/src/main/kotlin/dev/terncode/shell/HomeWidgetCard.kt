// The card and its preview follow T3 Code's "Home Screen widget" card (apps/mobile-nitro) at c03c95b24 (MIT, see NOTICE).
package dev.terncode.shell

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.widgets.HomeWidget
import dev.terncode.widgets.HomeWidgetProvider
import dev.terncode.widgets.HomeWidgets
import dev.terncode.widgets.WidgetPart
import dev.terncode.widgets.WidgetStyle
import dev.terncode.widgets.WidgetTone
import dev.terncode.widgets.WidgetsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where an agent made a widget: what it looks like by now, and the way to the home screen. */
@Composable
internal fun HomeWidgetCard(theme: Theme, app: AppModel, environmentId: String, id: String, modifier: Modifier) {
    val context = LocalContext.current
    val desk = HomeWidgets.running.collectAsState().value
    val widget = desk?.widgets?.collectAsState()?.value?.firstOrNull { it.environmentId == environmentId && it.id == id }
    val state = desk?.states?.collectAsState()?.value?.get(environmentId)
    Column(modifier.surface(theme.bg.raised, theme.stroke.subtle, Radius.card).padding(14.dp), Arrangement.spacedBy(10.dp)) {
        if (widget == null) {
            Text(
                when (state) {
                    WidgetsState.Here -> "This widget was deleted."
                    WidgetsState.Unknown -> "This machine's T3 Code does not know home screen widgets yet."
                    is WidgetsState.Failed -> state.words
                    WidgetsState.Loading, null -> if (app.phone?.backend?.calls(environmentId)?.online?.collectAsState()?.value == false) "The widget shows once the machine is there." else "Loading the widget…"
                },
                Type.bodyM, theme.text.secondary,
            )
            return@Column
        }
        Text(widget.title, Type.titleM, theme.text.primary, maxLines = 1)
        for (part in widget.parts.take(MOST_PARTS)) Part(theme, part)
        Button(theme, "Add to home screen", Modifier.fillMaxWidth(), icon = Icons.Plus) { app.overlays?.let { addToHome(context, widget, it) } }
    }
}

/** The launcher asks the user; where it cannot, the user is told how. */
internal fun addToHome(context: Context, widget: HomeWidget, overlays: Overlays) = overlays.launch {
    val asked = withContext(Dispatchers.IO) { HomeWidgetProvider.pin(context.applicationContext, widget) }
    if (!asked) overlays.toast("Hold a free place on your home screen, then choose Widgets and Agent widget")
}

/** As it stands on the home screen. Nothing here can be tapped. */
@Composable
private fun Part(theme: Theme, part: WidgetPart, modifier: Modifier = Modifier) {
    when (part) {
        is WidgetPart.Words -> Text(
            part.text,
            when (part.style) {
                WidgetStyle.Title -> Type.labelL
                WidgetStyle.Body -> Type.bodyM
                WidgetStyle.Caption -> Type.labelS
                WidgetStyle.Metric -> Type.titleL
            },
            ink(theme, part.tone), modifier, maxLines = 2,
        )
        is WidgetPart.Gauge -> Column(modifier, Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(part.label, Type.labelM, theme.text.primary, Modifier.weight(1f), maxLines = 1)
                Text(part.said, Type.labelM, ink(theme, part.tone), maxLines = 1)
            }
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(theme.bg.track)) { Box(Modifier.fillMaxWidth(part.value).height(6.dp).background(ink(theme, part.tone), CircleShape)) }
        }
        is WidgetPart.Button -> Text(part.label, Type.labelM, ink(theme, if (part.act == null) WidgetTone.Secondary else part.tone), modifier, maxLines = 1)
        is WidgetPart.Counter -> Row(modifier, Arrangement.spacedBy(8.dp)) {
            Text(part.label, Type.bodyM, theme.text.primary, Modifier.weight(1f), maxLines = 1)
            Text("${part.value}", Type.bodyM, ink(theme, part.tone), maxLines = 1)
        }
        is WidgetPart.Checks -> Column(modifier, Arrangement.spacedBy(4.dp)) {
            for (item in part.items.take(MOST_ITEMS)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val done = item.done == true
                if (item.done != null || part.toggles) Icon(if (done) Icons.Check else Icons.Stop, if (done) theme.status.success else theme.text.tertiary, size = 16.dp)
                Text(item.text, Type.bodyM, if (done) theme.text.secondary else theme.text.primary, Modifier.weight(1f), maxLines = 1)
                if (item.detail.isNotEmpty()) Text(item.detail, Type.labelS, theme.text.tertiary, maxLines = 1)
            }
        }
        is WidgetPart.Side -> Row(modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { for (cell in part.cells) Part(theme, cell, Modifier.weight(1f)) }
    }
}

private fun ink(theme: Theme, tone: WidgetTone): Color = when (tone) {
    WidgetTone.Primary -> theme.text.primary
    WidgetTone.Secondary -> theme.text.secondary
    WidgetTone.Accent -> theme.accent.text
    WidgetTone.Success -> theme.status.success
    WidgetTone.Warning -> theme.status.warning
    WidgetTone.Danger -> theme.status.dangerText
}

private const val MOST_PARTS = 5
private const val MOST_ITEMS = 4
