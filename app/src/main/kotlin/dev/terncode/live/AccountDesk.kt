package dev.terncode.live

import dev.terncode.account.SignInFlow
import dev.terncode.account.SignInFlow.Step
import dev.terncode.account.SignInFlow.Stop
import dev.terncode.account.SignOut
import dev.terncode.account.T3Account
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.RelayMachine
import dev.terncode.connect.Secret
import dev.terncode.feature.account.AccountState
import dev.terncode.feature.account.ConnectMachine
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Sign-in and the machines of the account, for the screen. One thing at a time, on a thread that may wait; every call returns
 * at once. A sign-in lives in its flow only, and an answer of the user's no longer than the call it is for.
 */
internal class AccountDesk(private val connect: T3Connect, private val io: (() -> Unit) -> Boolean, private val problem: (String, Throwable) -> Unit) {
    val state = MutableStateFlow<AccountState>(AccountState.Loading)
    /** Somebody has just signed in: so many machines were put on this phone. */
    val done = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    private val lock = Any()
    private var isBusy = false

    /** What the user asked for while something else was under way, and what must not be lost. */
    private val next = ArrayDeque<() -> Unit>()

    // Of the one who is busy.
    private var flow: SignInFlow? = null
    private var account: T3Account? = null
    private var listed: List<RelayMachine> = emptyList()

    /** What was offered last, and how the user said they want to sign in. */
    private var offered: Step.Choose? = null
    private var wanted: String? = null

    /** Just signed in: the machines appear on their own as soon as T3 has listed them, and the user is told. */
    private var isNew = false

    /** The screen came up, also anew after a rotation: a sign-in that is open goes on. */
    fun opened() = work { if (flow == null) home() }

    /** [strategy]: taken at once if T3 offers it. */
    fun start(email: String, strategy: String? = null) = work(AccountState.Working) {
        flow?.cancel()
        flow = null
        wanted = strategy
        // One account: whoever is signed in already sees that.
        if (connect.signedIn().isNotEmpty()) return@work home()
        val new = connect.flow()
        flow = new
        show(new.start(email))
    }

    fun choose(strategy: String) = work(AccountState.Working) { flow?.let { show(it.choose(strategy)) } ?: home() }

    /** As it was typed or pasted. */
    fun answer(text: String) {
        val isPassword = (state.value as? AccountState.Enter)?.strategy == "password"
        val clean = if (isPassword) text.filter { it != '\r' && it != '\n' } else text.filterNot { it.isWhitespace() }
        if (clean.isEmpty()) return
        work(AccountState.Working) { flow?.let { show(it.answer(Secret(clean))) } ?: home() }
    }

    /** A sign-in that is not complete is over. */
    fun cancel() = work {
        flow?.cancel()
        flow = null
        home()
    }

    fun refresh() = work { home() }

    /** The phone has a network again: what could not be asked is asked now (T3 44576f6ff). */
    fun reconnected() {
        if ((state.value as? AccountState.SignedIn)?.words == UNREACHED) refresh()
    }

    fun add(id: String) = work(isKept = true) {
        val a = account
        val machine = listed.firstOrNull { it.id == id }
        if (a == null || a.isSignedOut || machine == null) return@work home()
        connect.add(a, machine)
        signedIn(a)
    }

    /** Off the account, for every device. What this phone has of it by other ways stays. */
    fun deregister(id: String) = work(isKept = true) {
        val a = account
        if (a == null || a.isSignedOut) return@work home()
        val words = try {
            a.unlink(id)
            listed = listed.filter { it.id != id }
            ""
        } catch (e: ConnectFailure) {
            if (e.status == null) "T3 could not be reached." else "T3 did not take it off your account."
        }
        signedIn(a, words = words)
    }

    /** Of all there are. */
    fun signOut() = work(AccountState.Working, isKept = true) {
        val ends = connect.signedIn().map(connect::signOut)
        account = null
        listed = emptyList()
        state.value = AccountState.SignedOut(byHand = ends.filterIsInstance<SignOut.NotConfirmed>().flatMap { it.endByHand }.distinct())
    }

    private fun home() {
        val a = connect.signedIn().firstOrNull()
        account = a
        if (a == null) {
            listed = emptyList()
            state.value = AccountState.SignedOut()
            return
        }
        signedIn(a, isLoading = true)
        val words = try {
            // Every listing puts what the account has on the phone (T3 6ae7dc614), also what appeared since.
            listed = connect.machines(a)
            toldNew()
            ""
        } catch (e: ConnectFailure) {
            if (a.isSignedOut) {
                account = null
                listed = emptyList()
                state.value = AccountState.SignedOut("T3 has ended this sign-in. Sign in again.")
                return
            }
            if (e.status == null) UNREACHED else "T3 did not list your machines."
        }
        signedIn(a, words = words)
    }

    private fun toldNew() {
        if (!isNew) return
        isNew = false
        if (listed.isNotEmpty()) done.tryEmit(listed.size)
    }

    private fun signedIn(a: T3Account, isLoading: Boolean = false, words: String = "") {
        state.value = AccountState.SignedIn(a.email.orEmpty(), listed.map { ConnectMachine(it.id, PairingDesk.shown(it.label), connect.has(a, it.id)) }, isLoading, words)
    }

    private fun show(step: Step) {
        when (step) {
            is Step.Choose -> {
                offered = step
                // What the user asked for, or the only way there is.
                val at = wanted?.takeIf { it in step.strategies } ?: step.strategies.singleOrNull()
                wanted = null
                if (at == null) state.value = AccountState.Choose(step.strategies, step.newDevice, step.second) else flow?.let { show(it.choose(at)) }
            }
            is Step.Answer -> state.value = AccountState.Enter(step.strategy, step.wrong, step.left, offered?.newDevice == true, offered?.strategies.orEmpty() - step.strategy)
            is Step.Stopped -> {
                flow = null
                state.value = AccountState.SignedOut(words(step.reason))
            }
            is Step.Done -> {
                flow = null
                isNew = true
                home()
            }
        }
    }

    /** [isKept]: done afterwards when something is under way. */
    private fun work(shown: AccountState? = null, isKept: Boolean = false, task: () -> Unit) {
        val run = {
            if (shown != null) state.value = shown
            task()
        }
        val before = synchronized(lock) {
            if (isBusy) {
                if (isKept) next.addLast(run)
                return
            }
            isBusy = true
            state.value
        }
        if (shown != null) state.value = shown
        if (io { all(run) }) return
        state.value = before
        synchronized(lock) { isBusy = false }
    }

    private fun all(first: () -> Unit) {
        var run = first
        while (true) {
            try {
                run()
            } catch (e: Exception) {
                problem("the account", e)
                flow?.cancel()
                flow = null
                // Whether somebody is signed in is not known now: no form.
                state.value = AccountState.Unavailable("That did not work on this phone.")
            }
            run = synchronized(lock) {
                val more = next.removeFirstOrNull()
                if (more == null) isBusy = false
                more
            } ?: return
        }
    }

    companion object {
        private const val UNREACHED = "T3 could not be reached."

        fun words(stop: Stop): String = when (stop) {
            Stop.NoUsableMethod -> "T3 offers no way to sign in here for this account. Add a password or an email code in T3's own account page."
            Stop.TooManyWrong -> "Three wrong answers. Start again."
            Stop.NotNamed, Stop.Unsupported -> "T3's sign-in asks for something this app cannot do. You can still pair a machine directly."
            Stop.Refused -> "T3 did not accept that. Start again."
            Stop.WaitFirst -> "T3 asks to wait a while before trying again."
            Stop.Offline -> "T3 could not be reached."
            Stop.NotStored -> "The sign-in could not be stored on this phone."
        }
    }
}
