package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.account.PairingScreen
import dev.terncode.feature.account.PairingSource
import dev.terncode.feature.account.PairingState
import dev.terncode.live.Backend
import dev.terncode.nav.Destination
import kotlinx.coroutines.flow.StateFlow

/** Adding a machine. */
internal class PairingFeature(private val app: AppModel) : Feature {
    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val backend = app.phone?.backend ?: return
        val source = remember(backend) { Desk(backend) }
        val account: () -> Unit = { app.stack.push(Destination.Account) }
        PairingScreen(theme, source, onBack, account.takeIf { backend.connects }) { machine ->
            app.overlays?.toast("Paired with $machine")
            if (app.stack.top.value == at) onBack()
        }
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit
}

private class Desk(private val backend: Backend) : PairingSource {
    override val state: StateFlow<PairingState> get() = backend.desk.state
    override val about: String get() = backend.policy.about
    override val takesCode: Boolean get() = backend.policy.takesCode

    override fun look(input: String) = backend.desk.look(input)

    override fun confirm() = backend.desk.confirm()

    override fun reset() = backend.desk.reset()

    override fun resetKeys() = backend.desk.resetKeys()
}
