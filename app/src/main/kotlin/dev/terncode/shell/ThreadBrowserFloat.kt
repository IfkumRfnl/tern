package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.browser.BrowserFloat
import dev.terncode.feature.browser.FloatTabs
import dev.terncode.nav.Destination

/**
 * The floating browser player over a thread (T3's ThreadBrowserFloat): only where the machine runs browser tabs itself
 * (`serverBrowser`). A tap opens the tab as the browser does.
 */
@Composable
internal fun ThreadBrowserFloat(app: AppModel, theme: Theme, to: Destination.Thread) {
    val calls = remember(to) { app.phone?.backend?.calls(to.environmentId) } ?: return
    val config = calls.config.collectAsState().value
    if (!config.at("environment", "capabilities").flag("serverBrowser")) return
    val tabs = remember(to, calls) { FloatTabs(calls, to.threadId) }
    DisposableEffect(tabs) { onDispose { tabs.close() } }
    val front = rememberFront(app, to)
    BrowserFloat(theme, tabs, calls, to.threadId, front) { tabId ->
        app.stack.push(Destination.At(FeatureKey.Browser, to.environmentId, to.threadId, "tab", tabId))
    }
}
