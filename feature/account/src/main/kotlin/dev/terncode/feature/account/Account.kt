package dev.terncode.feature.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.divider
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** A machine of the account. [added]: it is in the inbox of this phone. */
@Immutable
data class ConnectMachine(val id: String, val name: String, val added: Boolean) {
    override fun toString() = "ConnectMachine"
}

/** Where the sign-in stands. No code, no password and no token is ever in it. */
@Immutable
sealed interface AccountState {
    data object Loading : AccountState

    /** [byHand]: what a sign-out could not end. */
    data class SignedOut(val words: String = "", val byHand: List<String> = emptyList()) : AccountState

    /** Not known whether somebody is signed in. */
    data class Unavailable(val words: String) : AccountState
    data object Working : AccountState
    data class Choose(val strategies: List<String>, val newDevice: Boolean, val second: Boolean) : AccountState
    /** [others]: what may be answered instead. */
    data class Enter(val strategy: String, val wrong: Boolean, val left: Int, val newDevice: Boolean = false, val others: List<String> = emptyList()) : AccountState
    data class SignedIn(val email: String, val machines: List<ConnectMachine>, val loading: Boolean, val words: String) : AccountState {
        override fun toString() = "SignedIn"
    }
}

/** What the screen asks of the app. Main thread; every call returns at once. */
@Stable
interface AccountSource {
    val state: StateFlow<AccountState>

    /** Somebody has just signed in, and so many machines are on this phone now. */
    val done: Flow<Int>

    /** Null: this build signs in. Else why not. */
    val closed: String?

    fun opened()
    /** [strategy]: how the user wants to sign in, if T3 offers that. */
    fun start(email: String, strategy: String?)
    fun choose(strategy: String)
    fun answer(code: String)

    /** Back to the start of the sign-in. */
    fun cancel()
    fun refresh()
    fun add(machineId: String)

    /** Off the account. */
    fun deregister(machineId: String) = Unit
    fun signOut()
}

/** The T3 account: sign-in, the machines it lists, sign-out. Kept out of screenshots and of the recent apps. */
@Composable
fun AccountScreen(theme: Theme, source: AccountSource, onBack: () -> Unit, onDone: (machines: Int) -> Unit) {
    Secret()
    LaunchedEffect(source) { source.done.collect { onDone(it) } }
    AccountContent(theme, source, onBack)
}

@Composable
internal fun AccountContent(theme: Theme, source: AccountSource, onBack: () -> Unit) {
    val state by source.state.collectAsState()
    LaunchedEffect(source) { if (source.closed == null) source.opened() }
    // While an answer is on its way the screen stays what it is.
    val last = remember { arrayOf<AccountState>(AccountState.Loading) }
    if (state != AccountState.Working) last[0] = state
    val busy = state == AccountState.Working
    val closed = source.closed
    if (closed != null) return Plain(theme, onBack) { Words(theme, closed) }
    when (val form = last[0]) {
        AccountState.Loading -> Plain(theme, onBack, busy = true) { }
        is AccountState.SignedIn -> SignedIn(theme, form, busy, source, onBack)
        else -> SignInPage(theme, form, busy, source, onBack)
    }
}

@Composable
private fun Plain(theme: Theme, onBack: () -> Unit, busy: Boolean = false, end: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, "T3 account", onBack = onBack, end = end)
        HairlineProgress(theme, busy)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp),
            content = content,
        )
    }
}

private val Padded = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)

@Composable
private fun Words(theme: Theme, words: String, bad: Boolean = false) =
    Text(words, Type.bodyM, if (bad) theme.status.dangerText else theme.text.secondary, if (bad) Padded.semantics { liveRegion = LiveRegionMode.Polite } else Padded)

@Composable
private fun SignedIn(theme: Theme, at: AccountState.SignedIn, busy: Boolean, source: AccountSource, onBack: () -> Unit) {
    val isWorking = busy || at.loading
    Plain(theme, onBack, isWorking, { IconButton(theme, Icons.Refresh, "Refresh", size = 20.dp, color = if (isWorking) theme.text.tertiary else theme.text.secondary) { if (!isWorking) source.refresh() } }) {
        Who(theme, at.email)
        if (at.words.isNotEmpty()) Words(theme, at.words, bad = true)
        if (at.machines.isNotEmpty()) {
            SectionHeader(theme, "Machines", count = at.machines.size.toString(), place = HeaderPlace.Group)
            CardGroup(theme) { at.machines.forEachIndexed { i, m -> MachineRow(theme, m, i > 0, source) } }
        } else if (!at.loading && at.words.isEmpty()) Words(theme, "T3 lists no machine for this account. Turn on T3 Connect on the machine first.")
        SectionHeader(theme, "Account", place = HeaderPlace.Group)
        Leave(theme, source)
    }
}

/** `.acct` */
@Composable
private fun Who(theme: Theme, email: String) = Row(
    Modifier.fillMaxWidth().padding(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 4.dp).semantics(mergeDescendants = true) { },
    Arrangement.spacedBy(14.dp),
    Alignment.CenterVertically,
) {
    val colors = theme.marks.avatar[(email.hashCode() and Int.MAX_VALUE) % theme.marks.avatar.size]
    Box(Modifier.size(48.dp).surface(colors.fill, radius = 14.dp).clearAndSetSemantics { }, Alignment.Center) {
        Text(initials(email).ifEmpty { "T" }, Initial, colors.letter, maxLines = 1)
    }
    Column(Modifier.weight(1f)) {
        Text(email.ifEmpty { "Signed in" }, Type.titleM, theme.text.primary, maxLines = 1)
        Text("T3 account", Type.labelM, theme.text.secondary, maxLines = 1)
    }
}

/** Of the name and of the domain, so that two accounts of one name differ (T3 `emailInitials`). */
private fun initials(email: String) = (email.substringBefore('@').take(1) + email.substringAfter('@', "").take(1)).uppercase()

private val Initial = Type.ui(18f, 18f, 600)

/** Off the account takes two taps. */
@Composable
private fun MachineRow(theme: Theme, m: ConnectMachine, divided: Boolean, source: AccountSource) = Column(if (divided) Modifier.divider(theme, 48.dp) else Modifier) {
    var asks by remember { mutableStateOf(false) }
    ListRow(theme, m.name, icon = Icons.Laptop, sub = if (m.added) "In your inbox" else "Not on this phone", onClick = { asks = !asks }) {
        if (m.added) Icon(Icons.Check, theme.accent.text, size = 18.dp) else Button(theme, "Add", kind = ButtonKind.Primary, small = true) { source.add(m.id) }
    }
    if (asks) {
        Words(theme, "Take ${m.name} off your account? T3 Connect to it ends on every device, its tunnel goes, and a place for a machine becomes free. Direct pairings stay.")
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
            Button(theme, "Keep", Modifier.weight(1f)) { asks = false }
            Button(theme, "Take it off", Modifier.weight(1f), ButtonKind.Danger, guarded = !rememberSettled(Unit)) {
                asks = false
                source.deregister(m.id)
            }
        }
    }
}

/** It takes two taps. */
@Composable
private fun Leave(theme: Theme, source: AccountSource) {
    var asks by remember { mutableStateOf(false) }
    if (!asks) return CardGroup(theme) { ListRow(theme, "Sign out", icon = Icons.Logout, onClick = { asks = true }) }
    Words(theme, "Machines that this phone reaches only through this account leave it, with what was loaded of them. Machines that were paired directly stay.")
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
        Button(theme, "Keep", Modifier.weight(1f)) { asks = false }
        Button(theme, "Sign out", Modifier.weight(1f), ButtonKind.Danger, guarded = !rememberSettled(Unit)) { source.signOut() }
    }
}
