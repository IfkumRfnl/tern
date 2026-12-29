package dev.terncode.shell

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.BuildConfig
import dev.terncode.design.components.Button
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.settings.UpdateLine
import dev.terncode.live.AppUpdate
import dev.terncode.live.AppUpdate.Step
import dev.terncode.live.Release

/** A newer version of the app, over the list: a tap on the words shows what is new, its cross puts it away until the next one. */
@Composable
internal fun UpdateNotice(theme: Theme, app: AppModel) {
    val phone = app.phone ?: return
    val update = phone.update ?: return
    val state by update.state.collectAsState()
    val prefs by phone.backend.prefs.prefs.collectAsState()
    val release = state.release ?: return
    val isShown = state.step == Step.Ready || state.step == Step.Found || state.byHand && state.step != Step.Looking
    if (!isShown || !prefs.updates && !state.byHand || prefs.hiddenUpdate == release.name && !state.byHand) return
    val context = LocalContext.current
    Row(
        Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().tap(theme) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.page)).addCategory(Intent.CATEGORY_BROWSABLE)) }
        }.surface(theme.bg.raised, theme.stroke.strong, Radius.card).heightIn(min = 48.dp).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.ArrowDown, theme.accent.base, size = 18.dp)
        Text(words(state, release), Type.labelL, theme.text.primary, Modifier.weight(1f).padding(horizontal = 10.dp), maxLines = 2)
        if (state.step == Step.Ready || state.step == Step.Found) {
            Button(theme, "Update", small = true) { update.install() }
            IconButton(theme, Icons.Close, "Hide", size = 18.dp) { phone.backend.prefs.change { it.copy(hiddenUpdate = release.name) } }
        }
    }
}

private fun words(state: AppUpdate.State, release: Release): String = state.trouble.ifEmpty {
    when (state.step) {
        Step.Loading -> "Getting version ${release.name}…"
        Step.Installing -> "Updating. Then open Tern Code again."
        else -> "Version ${release.name} is out"
    }
}

/** The same for the page About; null in a build that has no releases. */
@Composable
internal fun updateLine(app: AppModel): UpdateLine? {
    val phone = app.phone ?: return null
    val update = phone.update ?: return null
    val state by update.state.collectAsState()
    val prefs by phone.backend.prefs.prefs.collectAsState()
    val release = state.release
    val isIdle = state.step == Step.None || state.step == Step.Found || state.step == Step.Ready
    return UpdateLine(
        words = when {
            state.step == Step.Looking -> "Looking…"
            release != null -> words(state, release)
            else -> state.trouble.ifEmpty { "No newer version is known" }
        },
        action = if (release != null && isIdle) "Update" else "Look now",
        enabled = isIdle,
        automatic = prefs.updates,
        source = Release.HOME,
        onAction = { if (release != null) update.install() else update.look() },
        onAutomatic = { on -> phone.backend.prefs.change { it.copy(updates = on) } },
    )
}
