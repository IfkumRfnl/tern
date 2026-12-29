package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.account.AccountScreen
import dev.terncode.feature.account.AccountSource
import dev.terncode.feature.account.AccountState
import dev.terncode.feature.account.WelcomeScreen
import dev.terncode.live.AccountDesk
import dev.terncode.live.Backend
import dev.terncode.nav.Destination
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The T3 account. */
internal class AccountFeature(private val app: AppModel) : Feature {
    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val backend = app.phone?.backend ?: return
        val inbox by backend.inbox.state.collectAsState()
        val account by backend.account.state.collectAsState()
        val isFront = app.stack.top.value == at
        if (at == WELCOME) {
            // Paired or signed in on the screen above: this one has done its work.
            val isDone = inbox.environments.isNotEmpty() || account is AccountState.SignedIn
            LaunchedEffect(isDone, isFront) { if (isDone && isFront) onBack() }
            return WelcomeScreen(theme, { app.stack.push(Destination.Account) }, { app.stack.push(Destination.Pairing) }, onBack)
        }
        val source = remember(backend) { Front(backend) }
        // Signed out here, and no machine is left: there is nothing to go back to (T3 094be7564). What the sign-out could not end stays to be read.
        var wasIn by remember { mutableStateOf(false) }
        val isOut = (account as? AccountState.SignedOut)?.let { it.words.isEmpty() && it.byHand.isEmpty() } == true && inbox.environments.isEmpty()
        LaunchedEffect(account, isOut, isFront) {
            if (account is AccountState.SignedIn) wasIn = true else if (wasIn && isOut && isFront) app.stack.show(WELCOME)
        }
        AccountScreen(theme, source, onBack) { machines ->
            app.overlays?.toast(if (machines == 1) "Signed in: 1 machine" else "Signed in: $machines machines")
            if (app.stack.top.value != at) return@AccountScreen
            onBack()
            // It was opened from there, and what it is for is done.
            while (app.stack.top.value == Destination.Pairing || app.stack.top.value == WELCOME) app.stack.pop()?.let(app.stack::gone)
        }
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    companion object {
        /** For who has no machine and no account. */
        val WELCOME: Destination = Destination.At(FeatureKey.Account, "welcome")
    }
}

private class Front(private val backend: Backend) : AccountSource {
    private val desk: AccountDesk = backend.account
    override val state: StateFlow<AccountState> get() = desk.state
    override val closed: String? = if (backend.connects) null else "This build does not sign in."
    override fun opened() = backend.whenStarted(desk::opened)
    override val done: Flow<Int> get() = desk.done
    override fun start(email: String, strategy: String?) = desk.start(email, strategy)
    override fun choose(strategy: String) = desk.choose(strategy)
    override fun answer(code: String) = desk.answer(code)
    override fun cancel() = desk.cancel()
    override fun refresh() = desk.refresh()
    override fun add(machineId: String) = desk.add(machineId)
    override fun deregister(machineId: String) = desk.deregister(machineId)
    override fun signOut() = desk.signOut()
}
