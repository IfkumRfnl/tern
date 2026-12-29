package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.devices.Device
import dev.terncode.feature.devices.DevicePage
import dev.terncode.feature.devices.DeviceStream
import dev.terncode.feature.devices.DevicesModel
import dev.terncode.feature.devices.DevicesPage
import dev.terncode.nav.Destination
import kotlinx.coroutines.launch

/** Devices: `Devices/<machine>/<thread>`, one as `…/<host>/<id>/<ios>/<name>/<only>`. */
internal class DevicesFeature(private val app: AppModel) : Feature {
    private val lists = Opened<DevicesModel>(app)
    private val streams = Opened<DeviceStream>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val calls = remember(to) { backend.calls(to[0]) }
        if (to[2].isEmpty()) {
            val model = lists.of(to) { DevicesModel(calls, to[1]) { app.overlays?.toast(it) } }
            return DevicesPage(theme, model, overlays, { d -> app.stack.push(Destination.At(FeatureKey.Devices, to[0], to[1], d.host, d.id, if (d.ios) "ios" else "", d.name, if (d.only) "only" else "")) }, onBack)
        }
        val device = remember(to) { Device(to[2], "", to[3], to[4] == "ios", to[5], "", true, false, to[6] == "only") }
        val stream = streams.of(to) { DeviceStream(calls, device) }
        // Nothing streams to a phone that nobody looks at.
        val front = rememberFront(app, to)
        DevicePage(theme, stream, overlays, front, {
            app.scope.launch { DevicesModel.shutDown(calls, device)?.let { app.overlays?.toast(it) } }
            onBack()
        }, onBack)
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit
}
