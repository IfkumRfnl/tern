// The words and the two switches follow T3 Code apps/mobile/src/features/settings/SettingsNotificationsRouteScreen.tsx at
// bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.Toggle
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.tokens.Theme

/** What Android lets the app do. [sleeps]: it cuts the app off when the phone lies still. [autostart]: the maker has a switch of its own. */
class NotifyAccess(val mayPost: Boolean, val sleeps: Boolean, val autostart: Boolean)

@Composable
fun NotificationsPage(theme: Theme, source: PrefsSource, access: NotifyAccess, onAllow: () -> Unit, onSystem: () -> Unit, onBattery: () -> Unit, onBack: () -> Unit) {
    val p by source.prefs.collectAsState()
    Page(theme, "Notifications", onBack) {
        item {
            CardGroup(theme, Modifier.padding(top = 12.dp)) {
                Column {
                    SettingRow(theme, "Device notifications", "When an agent finishes or needs you while the app is away", false) {
                        Toggle(theme, p.notifies && access.mayPost, "Device notifications") { on -> if (on && !access.mayPost) onAllow() else source.change { it.copy(notifies = on) } }
                    }
                    SettingRow(theme, "Only when a thread needs you", "Approvals, questions and failures. Finished turns stay quiet.", true, enabled = p.notifies) {
                        Toggle(theme, p.notifiesNeedsOnly, "Only when a thread needs you", enabled = p.notifies) { on -> source.change { it.copy(notifiesNeedsOnly = on) } }
                    }
                    SettingRow(theme, "Sounds and lock screen", "In Android's settings", true, onClick = onSystem) { androidx.compose.foundation.layout.Row { OpensEnd(theme) } }
                }
            }
        }
        item { PageWords(theme, "The app stays connected to your machines in the background and shows a silent notification meanwhile. It uses the same connections as when it is open, no push service, and some battery.") }
        if (p.notifies && access.sleeps) {
            item {
                CardGroup(theme, Modifier.padding(top = 12.dp)) {
                    SettingRow(theme, "Let it run while the phone sleeps", "Else Android cuts the connection when the phone lies still, and notifications come late", false, onClick = onBattery) { androidx.compose.foundation.layout.Row { OpensEnd(theme) } }
                }
            }
        }
        if (p.notifies && access.autostart) item { PageWords(theme, "This phone has an Autostart switch of its own: with it on, notifications go on after the phone has ended the app.") }
    }
}
