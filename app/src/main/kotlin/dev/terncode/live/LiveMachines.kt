package dev.terncode.live

import dev.terncode.BuildConfig
import dev.terncode.calls.at
import dev.terncode.calls.text
import dev.terncode.connect.FailureTraces
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxEnvironment
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.settings.MachineRow
import dev.terncode.feature.settings.MachineStays
import dev.terncode.feature.settings.MachinesSource
import dev.terncode.feature.settings.PullRoutes
import dev.terncode.feature.settings.RouteRow
import dev.terncode.net.KnownRoute
import dev.terncode.net.RouteKind
import dev.terncode.net.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** The machines of the phone for the settings. */
internal class LiveMachines(private val backend: Backend, private val onAdd: () -> Unit) : MachinesSource, AutoCloseable {
    private val flow = MutableStateFlow(rows())
    override val machines: StateFlow<List<MachineRow>> get() = flow
    private val watch = backend.inbox.observe { flow.value = rows() }

    private fun rows(): List<MachineRow> = backend.inbox.state.value.environments.map(::row)

    private fun row(e: InboxEnvironment): MachineRow {
        val machine = backend.machine(e.id)
        val used = machine?.status?.route
        val routes = machine?.let { Routes.decode(it.record.routesJson) }.orEmpty().sortedBy { it.kind }.map { RouteRow(it.route.id, name(it), it.address, it.route == used && e.link.online) }
        val isOn = machine?.record?.isEnabled != false
        val status = when {
            !isOn -> "Off"
            else -> when (e.link.status) {
                LinkStatus.Online -> listOf("Connected", e.link.route).filter { it.isNotEmpty() }.joinToString(" · ")
                LinkStatus.Connecting -> "Connecting"
                else -> e.link.problem.ifEmpty { "Offline" }
            }
        }
        val ways = machine?.let { Routes.decode(it.record.routesJson) }.orEmpty().map(::name).distinct()
        // T3's diagnosis: the trace id of the failure, so that a report can name the request.
        if (e.link.online) FailureTraces.clear(e.id)
        val trace = FailureTraces.of(e.id)?.takeIf { isOn }
        val diagnosis = machine?.takeIf { isOn }?.let {
            val version = backend.calls(e.id).config.value.at("environment").text("serverVersion")
            Diagnoses.of(e.name, it.status, it.isOnlyConnect, ways, version, BuildConfig.VERSION_NAME, trace, it.retries)
        }
        return MachineRow(e.id, e.name, status, e.link.online, routes, e.shown, isOn, diagnosis, trace, e.pinned, machine?.let { backend.pullTrusts.of(e.id, it.record.routesJson) }?.let { PullRoutes.entries[it.ordinal] } ?: PullRoutes.Off)
    }

    private fun name(r: KnownRoute) = when (r.kind) {
        RouteKind.Loopback -> "This phone"
        RouteKind.Lan -> "Local network"
        RouteKind.Tailnet -> "Tailnet"
        RouteKind.Public -> "Internet"
        RouteKind.Connect -> "T3 Connect"
        null -> "Unknown"
    }

    override fun reconnect(id: String) = backend.inbox.dispatch(InboxAction.Reconnect(id))

    override fun show(id: String, on: Boolean) = backend.inbox.dispatch(InboxAction.ShowEnvironment(id, on))

    override fun removeRoute(id: String, routeId: String) = backend.removeRoute(id, routeId)

    override suspend fun remove(id: String, anyway: Boolean): MachineStays? = backend.removeMachine(id, anyway)

    override fun add() = onAdd()

    override fun pin(id: String, on: Boolean) = backend.pinMachine(id, on)

    override suspend fun routePulls(id: String, to: PullRoutes): Boolean {
        val record = backend.machine(id)?.record ?: return false
        val saved = withContext(Dispatchers.IO) { backend.pullTrusts.set(id, record.routesJson, PullTrust.entries[to.ordinal]) }
        flow.value = rows()
        return saved
    }

    override suspend fun switch(id: String, on: Boolean) {
        withContext(Dispatchers.IO) { MachineSwitch.switch(backend, id, on) }
        flow.value = rows()
    }

    override fun close() = watch.close()
}
