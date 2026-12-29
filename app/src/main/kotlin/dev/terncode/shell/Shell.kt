package dev.terncode.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.terncode.design.components.surface
import dev.terncode.design.overlay.OverlayHost
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.rememberOverlays
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.InboxScreen
import dev.terncode.live.Notices
import dev.terncode.nav.Destination
import kotlinx.coroutines.flow.first

/** One after the other, while the window can be seen: what comes in between waits. */
@Composable
private fun Told(notices: Notices, overlays: Overlays) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(notices, overlays, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val words = notices.all.first { it.isNotEmpty() }.first()
                overlays.say(words)
                notices.shown(words)
            }
        }
    }
}

/** The cut-out and the buttons of a phone on its side. */
private val Sides: WindowInsets
    @Composable get() = WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Horizontal)

/** Before the screens are measured: how wide they are. */
@Composable
private fun Measured(state: PaneState) {
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val sides = Sides
    val total = window.width - sides.getLeft(density, LayoutDirection.Ltr) - sides.getRight(density, LayoutDirection.Ltr)
    val panes = Panes.of(total, window.height, density.density)
    if (state.panes != panes) state.panes = panes
}

/** The whole window: the stack, with sheets, menus and toasts above it. */
@Composable
internal fun Shell(theme: Theme, model: AppModel, onBack: () -> Unit) {
    val overlays = rememberOverlays()
    SideEffect { model.overlays = overlays }
    model.phone?.let {
        Told(it.backend.notices, overlays)
        Admitting(it.backend, overlays)
        PermissionNotice(it.backend, overlays) { model.show(Destination.Pairing) }
    }
    OverlayHost(theme, overlays) {
        Box(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(Sides)) {
            Measured(model.panes)
            NavHost(theme, model.stack, model.panes) { at ->
                when (at) {
                    Destination.Inbox -> InboxScreen(theme, model.inbox, overlays, model.inboxActive)
                    is Destination.Thread -> model.features[FeatureKey.Thread].Screen(theme, at, onBack)
                    is Destination.NewThread -> model.features[FeatureKey.NewThread].Screen(theme, at, onBack)
                    is Destination.Changes -> model.features[FeatureKey.Changes].Screen(theme, at, onBack)
                    Destination.Usage -> model.features[FeatureKey.Usage].Screen(theme, at, onBack)
                    Destination.Settings -> model.features[FeatureKey.Settings].Screen(theme, at, onBack)
                    Destination.Pairing -> model.features[FeatureKey.Pairing].Screen(theme, at, onBack)
                    Destination.Account -> model.features[FeatureKey.Account].Screen(theme, at, onBack)
                    // A name that this version does not know: an older app was here. Nothing of it stays on the stack.
                    is Destination.At -> FeatureKey.entries.firstOrNull { it.name == at.feature }?.let { model.features[it].Screen(theme, at, onBack) }
                }
            }
        }
    }
}
