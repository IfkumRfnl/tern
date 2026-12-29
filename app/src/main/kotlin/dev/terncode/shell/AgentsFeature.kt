package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.cards.AgentsPage
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.live.LiveAgents
import dev.terncode.nav.Destination

/** The agents of a thread: `Agents/environment/thread`. */
internal class AgentsFeature(private val app: AppModel) : Feature {
    private val open = Opened<LiveAgents>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val overlays = app.overlays ?: return
        val backend = app.phone?.backend ?: return
        val source = open.of(to) { LiveAgents(backend, ThreadKey(to[0], to[1])) }
        AgentsPage(theme, source, overlays, { machine, thread, place, title ->
            app.stack.push(if (machine.isEmpty() || machine == to[0]) Destination.Thread(to[0], thread) else if (backend.machine(machine) != null) Destination.Thread(machine, thread) else Destination.At(FeatureKey.Linked, to[0], machine, thread, place.ifEmpty { "another machine" }, title))
        }, onBack)
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit
}

/** What the screens of one feature have open: kept while its place is on the stack, so an activity that is made anew asks for nothing. Main thread. */
internal class Opened<T : AutoCloseable>(private val app: AppModel) {
    private val all = HashMap<Destination, T>()

    @Composable
    fun of(at: Destination, make: () -> T): T {
        val it = remember(at) { all.getOrPut(at, make) }
        DisposableEffect(at) { onDispose { if (app.stack.staying.none { e -> e.value == at }) all.remove(at)?.close() } }
        return it
    }
}
