package dev.terncode.feature.composer.lab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.ComposerControl
import dev.terncode.feature.composer.ComposerHost
import dev.terncode.feature.composer.SendStatus
import dev.terncode.feature.composer.ThreadDock
import dev.terncode.feature.composer.fake.FakeComposerSource
import dev.terncode.feature.composer.fake.FakeRequests
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.rememberComposer
import dev.terncode.feature.composer.request.rememberRequests

/** Stands where the thread screen will be: the messages sent from here, and the real dock. */
@Composable
internal fun LabScreen(theme: Theme, source: FakeComposerSource, overlays: Overlays, host: ComposerHost) {
    val composer = rememberComposer(source, overlays, host)
    val requests = rememberRequests(composer)
    LaunchedEffect(Unit) { overlays.dockHeight = 0 }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        NextRequest(theme, source)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
            items(composer.state.outgoing, key = { it.id }) { Bubble(theme, it, source, composer) }
        }
        ThreadDock(theme, composer, requests, strip = { if (composer.state.activity.running) Strip(theme, source) })
    }
}

/** Puts the next made-up request on the screen. */
@Composable
private fun NextRequest(theme: Theme, source: FakeComposerSource) {
    Row(Modifier.padding(8.dp), Arrangement.spacedBy(8.dp)) {
        Button(theme, "Next request", small = true) {
            source.change {
                val i = FakeRequests.names.indexOf(it.request?.id)
                it.copy(thread = it.thread.copy(request = FakeRequests.named(FakeRequests.names[(i + 1) % FakeRequests.names.size])))
            }
        }
        Button(theme, "Run", small = true) { source.change { it.copy(activity = it.activity.copy(running = !it.activity.running)) } }
    }
}

@Composable
private fun Bubble(theme: Theme, m: OutgoingMessage, source: ComposerSource, composer: ComposerControl) {
    Column(Modifier.padding(top = 12.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .surface(theme.bg.raised, theme.stroke.subtle, Radius.card)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) { Text(m.text, Type.bodyL, theme.text.primary) }
        SendStatus(
            theme, m,
            onRetry = { source.dispatch(ComposerAction.Retry(m.id)) },
            onEdit = {
                source.dispatch(ComposerAction.TakeBack(m.id))
            },
        )
    }
}

@Composable
private fun Strip(theme: Theme, source: FakeComposerSource) {
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("2m 14s", Type.labelL, theme.text.primary)
        Spacer(Modifier.weight(1f))
        Button(theme, "Stop", icon = Icons.Stop, small = true) { source.change { it.copy(activity = it.activity.copy(running = false)) } }
    }
}
