// When a device is asked about follows T3 Code apps/mobile/src/features/connection/ConnectDeviceApprovalCoordinator.tsx at 58a4e59 (MIT, see NOTICE).
package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.words
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.feature.settings.Access
import dev.terncode.feature.settings.AccessOrders
import dev.terncode.live.Backend

/** Asks about devices that wait to be let in to a machine which wants that. Only for such a machine anything is asked of it. */
@Composable
internal fun Admitting(backend: Backend, overlays: Overlays) {
    val inbox by backend.inbox.state.collectAsState()
    val online = inbox.environments.filter { it.link.online }.map { it.id }
    val shown = remember { HashSet<String>() }
    for (id in online) androidx.compose.runtime.key(id) { Watch(remember { backend.calls(id) }, overlays, shown) }
}

@Composable
private fun Watch(calls: MachineCalls, overlays: Overlays, shown: HashSet<String>) {
    val config by calls.config.collectAsState()
    val isOn = config.at("settings").flag("requireConnectDeviceApproval")
    val owner = LocalLifecycleOwner.current
    if (isOn) LaunchedEffect(calls, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var now = Access()
            calls.follow("subscribeAuthAccess").collect { told ->
                if (told !is Told.Value) return@collect
                now = now.after(told.value)
                // Each once: what was put away is still in the settings of the machine.
                for (link in now.waiting) if (shown.add(link.words("id"))) ask(calls, overlays, link.words("id"), Access.request(link))
            }
        }
    }
}

private fun ask(calls: MachineCalls, overlays: Overlays, id: String, request: Pair<String, String>) {
    val orders = AccessOrders(calls)
    overlays.choose(
        "Let ${request.first} in?",
        listOf(Choice(false, "Deny", "It wants to reach ${calls.name} through T3 Connect", Icons.Close), Choice(true, "Let it in…", "If it shows the code ${request.second}", Icons.Check)),
    ) { yes ->
        fun tell(words: String, job: suspend () -> String?) = overlays.launch { overlays.toast(job() ?: words) }
        // It came by itself, perhaps under a finger: letting in takes two taps.
        if (yes) overlays.confirm("Does it show ${request.second}?", "${request.first} can then do on ${calls.name} what you can.", "Let it in") { tell("It is let in") { orders.approve(id) } }
        else tell("Denied") { orders.revokeLink(id) }
    }
}
