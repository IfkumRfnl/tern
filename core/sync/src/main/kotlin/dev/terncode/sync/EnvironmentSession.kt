package dev.terncode.sync

import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.shell.ShellIdentity
import dev.terncode.sync.shell.ShellListener

/**
 * `Blocked`: trying again by itself would not help. `Paused`: the process died while it was being connected, and only the user
 * connects it again ([EnvironmentSession.retryNow]). The other states are those of PLAN.md 4.3.
 */
enum class SessionState { Idle, Resolving, Authorizing, Opening, ConfigSync, Ready, Backoff, Blocked, Paused }

/** [route] is the one in use; [problem] is why the last attempt ended, until the next success. */
data class SessionStatus(val state: SessionState, val route: Route? = null, val problem: SessionProblem? = null)

/**
 * The connection to one machine: finds a route, gets in, opens the socket, waits for the configuration, and
 * does it again when it is lost. Owns the machine's [EnvironmentSync] and tells it when there is a socket. Every call must
 * be made on the machine's sync thread.
 */
class EnvironmentSession(
    private val environmentId: String,
    private val routes: () -> List<Route>,
    private val ports: SessionPorts,
    shellListener: ShellListener,
    private val listener: Listener,
) {
    interface Listener {
        fun changed(status: SessionStatus)

        /** Every value of the configuration stream, the first one included. */
        fun configuration(value: ConfigurationValue)

        /** A command of the user appeared, changed its status or is gone: see [EnvironmentSync.commands]. */
        fun commandChanged(threadId: String, commandId: String) = Unit
    }

    private val clock = ports.sync.clock

    val sync = EnvironmentSync(
        ports.sync,
        OutboxPorts(
            Commands(), ports.outbox, clock::nowMillis, ports.nextId, { thread, command -> listener.commandChanged(thread, command) }, ports.sync.problems::happened,
            clock::elapsedMillis, ready = ports.ready,
        ),
        shellListener,
    )

    var status = SessionStatus(SessionState.Idle)
        private set

    private var running = false
    private var begun = false
    private var isClosed = false

    /** The app is not in front. [begunAway]: nor was it when the present attempt began. */
    private var isAway = false
    private var begunAway = false

    /** Answers of an attempt that ended are not listened to. */
    private var attempt = 0
    private var failures = 0

    /** Attempts that failed since it was last connected for a while. */
    val retries: Int get() = failures
    private var step: Cancellable? = null
    private var guard: Cancellable? = null
    private var wait: Cancellable? = null
    private var pulse: Pulse? = null
    private var socket: LinkSocket? = null

    /** Looks for a socket in the place of one that may be dead: see [replaceSilent]. */
    private var spare: Replacement? = null
    private val mark = Marked(ports)
    private val avoided = Avoided(clock)

    /** What the machine said it is when it was found: enough to ask for its rows before its configuration is there. */
    private var shown: ShellIdentity? = null

    /** The look for a better route than the one in use, and when the next one is due: see [lookForBetter]. */
    private var better: Cancellable? = null
    private var betterDue: Cancellable? = null
    private var betterPause = BETTER_FIRST

    /** A ticket asked for while the route is still being asked who is there: see [askEarly]. */
    private var early: EarlyTicket? = null

    /**
     * Connects and stays connected, unless the process died while it did that the last time. The cached rows are shown at
     * the first call, before any network.
     */
    fun start() {
        isAway = false
        if (running || isClosed) return
        running = true
        if (!begun) {
            begun = true
            // A new token: whatever was wrong with the last one is over. A socket that is open stays.
            ports.link.whenPaired(::retryNow)
            // An app in the background that is ended is no crash.
            sync.flushed = mark::clear
            sync.start()
        }
        if (mark.wasLeft) tell(SessionStatus(SessionState.Paused)) else connect()
    }

    /** Lets go of the machine. What waits to be written is written. */
    fun stop() {
        if (!running) return
        running = false
        end()
        sync.disconnected()
        sync.flush()
        tell(SessionStatus(SessionState.Idle))
    }

    /** Lets go of the machine for good. Nothing is told after this. */
    fun close() {
        stop()
        isClosed = true
        sync.close()
    }

    /** The user turns to this machine (a message, a thread of it): the pause before the next attempt, minutes at the most, is over. */
    fun wanted() {
        if (running && status.state == SessionState.Backoff) connect()
    }

    /** The user asks: also for a machine that is [SessionState.Paused], so this is not for anything that happens by itself. */
    fun retryNow() {
        if (!running || status.state == SessionState.Ready) return
        avoided.clear()
        connect()
    }

    /** The machine told of addresses that it has, or does not have any more. */
    fun routesChanged() {
        if (!running) return
        when (status.state) {
            SessionState.Resolving -> (step as? RouteRace)?.add(usable())
            SessionState.Ready -> lookForBetter()
            else -> if (status.problem == SessionProblem.NoRoute) connect()
        }
    }

    /** The app is not in front any more. What waits to be written is written. */
    fun background() {
        isAway = true
        sync.flush()
    }

    /**
     * The app came to the foreground: whatever happened meanwhile, find out now. An attempt that began while the app was
     * away begins again: Android may have cut its network, and it would only run into its limit.
     */
    fun foreground() {
        isAway = false
        if (!running) return
        if (begunAway && status.state in CONNECTING) {
            avoided.clear()
            return connect()
        }
        when (status.state) {
            SessionState.Backoff, SessionState.Blocked -> {
                if (begunAway) avoided.clear()
                connect()
            }
            SessionState.Ready -> {
                mark.set()
                probe(resume = true)
                sync.resubscribe()
            }
            SessionState.Authorizing, SessionState.Opening, SessionState.ConfigSync -> mark.set()
            SessionState.Idle, SessionState.Resolving, SessionState.Paused -> Unit
        }
    }

    /** The default network is another one. A socket can live on (a VPN): it has until another is there to show it, see [probe]. */
    fun networkChanged() {
        if (!running) return
        avoided.clear()
        when (status.state) {
            SessionState.Ready -> {
                probe(resume = false)
                betterPause = BETTER_FIRST
                lookForBetter()
            }
            SessionState.Idle, SessionState.Blocked, SessionState.Paused -> Unit
            else -> connect()
        }
    }

    private fun tell(next: SessionStatus) {
        if (next == status) return
        status = next
        ports.sync.guarded("tell of a connection") { listener.changed(next) }
    }

    private fun end() {
        attempt++
        step?.cancel()
        guard?.cancel()
        wait?.cancel()
        pulse?.stop()
        socket?.close()
        early?.cancel()
        early = null
        spare?.cancel()
        spare = null
        better?.cancel()
        better = null
        betterDue?.cancel()
        betterDue = null
        step = null
        guard = null
        wait = null
        pulse = null
        socket = null
        mark.ended()
    }

    /** Ends the attempt if the step that begins now takes longer. */
    private fun within(millis: Long) {
        guard?.cancel()
        val mine = attempt
        guard = clock.after(millis) { if (mine == attempt) fail(SessionProblem.Unreachable) }
    }

    private fun connect() {
        end()
        begunAway = isAway
        val mine = attempt
        tell(SessionStatus(SessionState.Resolving, problem = status.problem))
        sync.shell.connecting()
        val known = usable()
        if (known.isEmpty()) return block(SessionProblem.NoRoute)
        within(RESOLVE_LIMIT)
        val race = RouteRace(environmentId, known, ports.link, clock) { route, machine, problem ->
            if (mine == attempt) if (route != null && machine != null) found(route, machine) else fail(problem)
        }
        step = race
        race.start()
        known.firstOrNull { it.isSecure }?.let { askEarly(it, mine) }
    }

    private fun usable(): List<Route> = avoided.without(routes())

    /**
     * The ticket of the first route with a proven name is asked for at once, beside the question who is there, so the two round trips are one
     * (measured 2026-12-02 over T3 Connect: 150 to 180 ms each). Only over TLS, where the name is proven: a token never goes
     * in the clear to an address that has not said which machine it is. The socket is opened only after it has.
     */
    private fun askEarly(route: Route, mine: Int) {
        val ticket = EarlyTicket(route, clock.elapsedMillis())
        early = ticket
        ticket.call = ports.link.authorize(route) { answer -> if (mine == attempt) ticket.answered(answer) }
    }

    private class EarlyTicket(val route: Route, val askedAt: Long) {
        var call: Cancellable? = null
        var answer: LinkAnswer<SocketTicket>? = null
        var waiting: ((LinkAnswer<SocketTicket>) -> Unit)? = null

        fun answered(given: LinkAnswer<SocketTicket>) {
            answer = given
            waiting?.invoke(given)
            waiting = null
        }

        fun cancel() {
            waiting = null
            call?.cancel()
        }
    }

    private fun found(route: Route, machine: Machine) {
        if (machine.protocol != PROTOCOL) return block(if (machine.protocol > PROTOCOL) SessionProblem.ClientTooOld else SessionProblem.ServerTooOld)
        val mine = attempt
        tell(SessionStatus(SessionState.Authorizing, route, status.problem))
        // What it sent until now was a description of 1 MiB at most.
        mark.set()
        within(AUTHORIZE_LIMIT)
        ports.link.use(route)
        val authorized = { answer: LinkAnswer<SocketTicket> ->
            if (mine == attempt) when (answer) {
                is LinkAnswer.Given -> open(route, answer.value)
                is LinkAnswer.Failed -> if (answer.problem in LASTING) block(answer.problem) else fail(answer.problem)
            }
        }
        // One that hangs this long hangs on a connection that is dead: the same thing took the question who is there its second try.
        val asked = early?.takeIf { it.route == route && (it.answer != null || clock.elapsedMillis() - it.askedAt < TICKET_PATIENCE) }
        if (asked == null) {
            early?.cancel()
            early = null
            step = ports.link.authorize(route, authorized)
        } else {
            step = Cancellable { asked.cancel() }
            asked.answer?.let(authorized) ?: run { asked.waiting = authorized }
        }
        // The rows are asked for while the ticket is on its way.
        shown = machine.shell
        machine.shell?.let(sync.shell::prepared)
    }

    private fun open(route: Route, ticket: SocketTicket) {
        step = null
        early = null
        val mine = attempt
        tell(SessionStatus(SessionState.Opening, route, status.problem))
        within(OPEN_LIMIT)
        socket = ports.link.open(
            route, ticket,
            object : SocketEvents {
                override fun opened() {
                    if (mine == attempt) synchronizeConfiguration(route)
                }

                override fun closed() {
                    if (mine == attempt) fail(SessionProblem.Lost)
                }
            },
        )
    }

    private var configAskedAt = 0L

    private fun synchronizeConfiguration(route: Route) {
        val mine = attempt
        val open = socket ?: return
        configAskedAt = System.currentTimeMillis()
        tell(SessionStatus(SessionState.ConfigSync, route, status.problem))
        awaitConfiguration(open)
        // The rows do not wait for the configuration, which is large.
        shown?.let(sync::opened)
        pulse = Pulse(open, clock) { if (mine == attempt) fail(SessionProblem.Lost) }.also { it.start() }
        open.configuration(object : StreamSink<ConfigurationValue> {
            override fun received(values: List<ConfigurationValue>) {
                for (value in values) if (mine == attempt) configured(route, value)
            }

            // It ends when the server cannot go on or sends what cannot be read: the next socket shows whether that lasts.
            override fun failed(failure: StreamFailure) {
                if (mine == attempt) fail(SessionProblem.Lost)
            }
        })
    }

    /** It is large, and a slow line may take minutes for it: only one that brings no more than answers to pings is given up. */
    private fun awaitConfiguration(open: LinkSocket) {
        guard?.cancel()
        val mine = attempt
        val before = open.received
        guard = clock.after(CONFIG_LIMIT) {
            if (mine != attempt) return@after
            if (open.received - before > CONFIG_MOVES) awaitConfiguration(open) else fail(SessionProblem.Unreachable)
        }
    }

    private fun configured(route: Route, value: ConfigurationValue) {
        val config = value.config
        if (status.state != SessionState.Ready && config != null) {
            if (config.environmentId != environmentId) return fail(SessionProblem.OtherMachine)
            // Only the first snapshot's time is fresh; it is taken before the timers start (T3 rpc/session.ts).
            ServerClock.record(environmentId, config.serverTime?.let(ServerClock::millis), configAskedAt, System.currentTimeMillis())
            ready(route, config)
        }
        ports.sync.guarded("tell of a configuration") { listener.configuration(value) }
    }

    private fun ready(route: Route, config: ServerConfig) {
        val mine = attempt
        guard?.cancel()
        // A machine that lets us in and throws us out again must not be asked four times a second.
        guard = clock.after(STABLE) { if (mine == attempt) stable() }
        tell(SessionStatus(SessionState.Ready, route))
        if (mine != attempt) return
        shown = config.traits.shell
        sync.connected(config.traits)
        betterPause = BETTER_FIRST
        if (mine == attempt) lookForBetter()
    }

    /**
     * A route that is better than the one in use is taken when it answers: the machine's own network instead of a tunnel
     * around the world. Looked for once connected, when routes are learned, when the network changes, and now and then.
     */
    private fun lookForBetter() {
        val used = status.route ?: return
        if (better != null) return
        betterDue?.cancel()
        betterDue = null
        val wanted = usable().filter { it.rank < used.rank }
        if (wanted.isEmpty()) return
        val mine = attempt
        betterDue = clock.after(betterPause) { if (mine == attempt) lookForBetter() }
        betterPause = minOf(betterPause * 2, BETTER_LAST)
        val race = RouteRace(environmentId, wanted, ports.link, clock) { route, machine, _ ->
            if (mine != attempt) return@RouteRace
            better = null
            if (route != null && machine?.protocol == PROTOCOL) better = ports.link.authorize(route) { answer ->
                if (mine != attempt) return@authorize
                better = null
                when {
                    answer !is LinkAnswer.Given -> avoided.add(route)
                    // Its answer would be lost with the socket, and it would have to be looked up.
                    sync.commands().any { sync.status(it) == OutboxStatus.InFlight } -> {
                        answer.value.discard()
                        betterDue?.cancel()
                        betterDue = clock.after(BETTER_BUSY) { if (mine == attempt) lookForBetter() }
                    }
                    else -> swap(route, answer.value, null)
                }
            }
        }
        better = race
        race.start()
    }

    /** Another socket in the place of the one that is open. */
    private fun swap(route: Route, ticket: SocketTicket, problem: SessionProblem?) {
        end()
        sync.disconnected()
        tell(SessionStatus(SessionState.Authorizing, route, problem))
        mark.set()
        ports.link.use(route)
        open(route, ticket)
    }

    private fun stable() {
        failures = 0
        val mine = attempt
        guard = clock.after(MINUTE - STABLE) { if (mine == attempt) mark.stable() }
    }

    /**
     * The socket is asked for a sign, and another is looked for beside it: at once when the network is another one (T3 #70499,
     * connection/supervisor.ts at ededc82fb3), after 150 ms when the app came back ([resume]; T3 #48468,
     * `RESUME_REPLACEMENT_AFTER`), since a healthy one answers sooner. The limits are T3's (`probeTimeoutFor`): around the
     * world an answer may take longer than three seconds on a line that works, and hanging up only makes it slower.
     */
    private fun probe(resume: Boolean) {
        val open = socket ?: return
        val used = status.route ?: return
        val mine = attempt
        val before = open.received
        open.ping()
        if (resume) clock.after(RESUME_REPLACEMENT_AFTER) { if (mine == attempt && open.received == before) replaceSilent(open, before, used, hasMoved = false) }
        else {
            // What was begun on the old network hangs.
            spare?.cancel()
            spare = null
            replaceSilent(open, before, used, hasMoved = true)
        }
        // Out of the machine's own network its address there is silent at once, and there may be another way that is not tried yet.
        val routes = usable()
        val limit = if (used.isSecure) FAR_PROBE_LIMIT else if (resume && routes.size > 1 && routes.none { it.isSecure }) NEARBY_PROBE_LIMIT else PROBE_LIMIT
        clock.after(limit) { if (mine == attempt && open.received == before) fail(SessionProblem.Lost) }
    }

    /**
     * Whichever comes first wins: a frame of the old socket, or a new one in its place. A route with a proven name is gone in by
     * directly, also when it is not the one in use: out of the house it is the one that works. On another network an address
     * without one may be another machine's, so that has to say who it is before it gets a token.
     */
    private fun replaceSilent(open: LinkSocket, before: Long, used: Route, hasMoved: Boolean) {
        if (spare != null) return
        val routes = usable()
        val direct = if (used.isSecure) listOf(used) else listOfNotNull(used.takeUnless { hasMoved }, routes.firstOrNull { it.isSecure })
        val asked = if (hasMoved && !used.isSecure) routes.filterNot { it.isSecure } else emptyList()
        if (direct.isEmpty() && asked.isEmpty()) return
        spare = Replacement(environmentId, direct, asked, ports.link, clock, { open.received == before }) { route, ticket ->
            spare = null
            if (route != null && ticket != null) swap(route, ticket, SessionProblem.Lost)
        }.also { it.start() }
    }

    private fun fail(problem: SessionProblem) {
        when (status.state) {
            SessionState.Authorizing, SessionState.Opening, SessionState.ConfigSync -> if (problem != SessionProblem.ApprovalPending) status.route?.let(avoided::add)
            SessionState.Resolving -> avoided.clear()
            else -> Unit
        }
        end()
        wait = clock.after(delay()) { connect() }
        sync.disconnected()
        tell(SessionStatus(SessionState.Backoff, problem = problem))
    }

    private fun block(problem: SessionProblem) {
        end()
        sync.disconnected()
        tell(SessionStatus(SessionState.Blocked, problem = problem))
    }

    private fun delay(): Long {
        val base = DELAYS[minOf(failures++, DELAYS.size - 1)]
        return (base * (1 + JITTER * (2 * ports.random() - 1))).toLong()
    }

    private inner class Commands : OutboxTransport {
        override fun send(command: OutboxCommand) {
            val mine = attempt
            val open = socket ?: return uncertain(mine)
            try {
                open.dispatch(command) { reply ->
                    if (mine == attempt) if (reply != null) sync.reply(command.commandId, reply) else uncertain(mine)
                }
            } catch (e: Exception) {
                // It may be on its way: only the next socket can be looked up on.
                uncertain(mine)
                throw e
            }
        }

        override fun replyOverdue(commandId: String) = uncertain(attempt)

        /** The socket is closed, so that the command is looked up before anything goes again. Not from inside the outbox. */
        private fun uncertain(mine: Int) {
            clock.after(0) { if (mine == attempt && status.state == SessionState.Ready) fail(SessionProblem.Lost) }
        }
    }

    private companion object {
        val CONNECTING = setOf(SessionState.Resolving, SessionState.Authorizing, SessionState.Opening, SessionState.ConfigSync)
        val LASTING = setOf(SessionProblem.NotPaired, SessionProblem.ClientTooOld, SessionProblem.ServerTooOld, SessionProblem.NoRoute)
        // Give a brief network interruption about half a minute of quick retries. A sleeping
        // machine gets progressively longer pauses, up to 200–300 seconds with jitter.
        val DELAYS = longArrayOf(
            250, 500, 1_000, 2_000, 4_000, 4_000, 4_000, 4_000, 4_000, 4_000,
            8_000, 16_000, 32_000, 64_000, 128_000, 250_000,
        )
        const val JITTER = 0.2
        const val STABLE = 30_000L
        const val MINUTE = 60_000L
        const val PROBE_LIMIT = 3_000L
        const val FAR_PROBE_LIMIT = 15_000L
        const val NEARBY_PROBE_LIMIT = 750L
        const val RESUME_REPLACEMENT_AFTER = 150L
        const val TICKET_PATIENCE = 1_200L
        const val BETTER_FIRST = 60_000L
        const val BETTER_LAST = 1_800_000L
        const val BETTER_BUSY = 5_000L
        const val RESOLVE_LIMIT = 15_000L
        const val AUTHORIZE_LIMIT = 15_000L
        const val OPEN_LIMIT = 15_000L
        const val CONFIG_LIMIT = 30_000L

        /** Bytes: more than the answers to the pings of that time. */
        const val CONFIG_MOVES = 4_096L
    }
}
