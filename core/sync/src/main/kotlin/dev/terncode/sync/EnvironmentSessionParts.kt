package dev.terncode.sync

/** The mark as this process has set it. One that was there before is not its own: it is left until the machine is connected again. */
internal class Marked(private val ports: SessionPorts) {
    private var isOurs = false

    /** It was well for a minute, until the attempt ends. */
    private var isStable = false

    /** By a process that died. */
    val wasLeft: Boolean get() {
        var isSet = false
        if (!isOurs) ports.sync.guarded("read a mark") { isSet = ports.mark.isSet }
        return isSet
    }

    fun set() {
        if (isOurs || isStable) return
        ports.sync.guarded("set a mark") {
            ports.mark.set()
            isOurs = true
        }
    }

    fun stable() {
        isStable = true
        clear()
    }

    fun ended() {
        isStable = false
        clear()
    }

    fun clear() {
        if (!isOurs) return
        isOurs = false
        ports.sync.guarded("clear a mark") { ports.mark.clear() }
    }
}

/**
 * Asks all the routes at once who is there. The first that is the right machine wins. A nearby address that is not there
 * says nothing for as long as a connection may take: once every address with a name has failed, it gets a short while only.
 */
internal class RouteRace(
    private val environmentId: String,
    private val routes: List<Route>,
    private val link: EnvironmentLink,
    private val clock: SyncClock,
    private val done: (Route?, Machine?, SessionProblem) -> Unit,
) : Cancellable {
    private val calls = ArrayList<Cancellable>()
    private val asked = HashSet<Route>()
    private val waiting = HashSet<Route>()
    private var nearby: Cancellable? = null
    private var problem = SessionProblem.Unreachable
    private var over = false

    fun start() = add(routes)

    /** Routes that were learned meanwhile run along. */
    fun add(more: List<Route>) {
        if (over) return
        for (route in more) if (asked.add(route)) {
            waiting += route
            calls += link.describe(route) { answered(route, it) }
        }
    }

    private fun answered(route: Route, answer: LinkAnswer<Machine>) {
        if (over || !waiting.remove(route)) return
        if (answer is LinkAnswer.Given) {
            if (answer.value.environmentId == environmentId) return finish(route, answer.value)
            problem = SessionProblem.OtherMachine
        }
        if (waiting.isEmpty()) finish(null, null)
        else if (nearby == null && route.isSecure && waiting.none { it.isSecure }) nearby = clock.after(NEARBY) { if (!over) finish(null, null) }
    }

    private fun finish(route: Route?, machine: Machine?) {
        cancel()
        done(route, machine, problem)
    }

    override fun cancel() {
        over = true
        nearby?.cancel()
        calls.forEach(Cancellable::cancel)
    }

    private companion object { const val NEARBY = 2_500L }
}

/** The orchestration protocol this client speaks. */
internal const val PROTOCOL = 2

/**
 * A way in beside a socket that may be dead, for as long as [isSilent] says so. All of [direct] are gone in by at once, and the
 * first of [asked] that is the right machine. When all have failed they are tried again, after 250 ms and then longer: the new
 * network is often not ready yet (T3 connection/supervisor.ts at ededc82fb3, MIT, see NOTICE). [done] gets nulls when the old
 * socket came back or nothing can pass.
 */
internal class Replacement(
    private val environmentId: String,
    private val direct: List<Route>,
    private val asked: List<Route>,
    private val link: EnvironmentLink,
    private val clock: SyncClock,
    private val isSilent: () -> Boolean,
    private val done: (Route?, SocketTicket?) -> Unit,
) : Cancellable {
    private val calls = HashMap<Route, Cancellable>()
    private var other: Cancellable? = null
    private var waiting = 0
    private var tries = 0
    private var mayPass = false
    private var isOver = false

    fun start() {
        mayPass = false
        waiting = direct.size + if (asked.isEmpty()) 0 else 1
        direct.forEach(::enter)
        if (asked.isNotEmpty()) other = RouteRace(environmentId, asked, link, clock) { route, machine, _ ->
            if (!isOver) if (route != null && machine?.protocol == PROTOCOL) enter(route) else failed(SessionProblem.Unreachable)
        }.also { it.start() }
    }

    private fun enter(route: Route) {
        calls[route] = link.authorize(route) { answer ->
            if (isOver) return@authorize
            when (answer) {
                is LinkAnswer.Failed -> failed(answer.problem)
                is LinkAnswer.Given -> if (isSilent()) {
                    // What it gave would end with it.
                    calls.remove(route)
                    finish(route, answer.value)
                } else finish(null, null)
            }
        }
    }

    private fun failed(problem: SessionProblem) {
        if (problem == SessionProblem.Unreachable) mayPass = true
        if (--waiting > 0) return
        if (!mayPass || !isSilent()) return finish(null, null)
        other = clock.after(FIRST shl minOf(tries++, MOST)) { if (!isOver) if (isSilent()) start() else finish(null, null) }
    }

    private fun finish(route: Route?, ticket: SocketTicket?) {
        cancel()
        done(route, ticket)
    }

    override fun cancel() {
        isOver = true
        other?.cancel()
        calls.values.forEach(Cancellable::cancel)
    }

    private companion object {
        const val FIRST = 250L
        const val MOST = 4
    }
}

/**
 * Routes that said who they are and then did not let us in: left alone for five minutes, as long as there is another way that
 * is not as good. Without this a nearby address that answers and does not work would win every attempt.
 */
internal class Avoided(private val clock: SyncClock) {
    private val until = HashMap<Route, Long>()

    fun add(route: Route) {
        until[route] = clock.elapsedMillis() + PAUSE
    }

    fun clear() = until.clear()

    fun without(routes: List<Route>): List<Route> {
        if (until.isEmpty()) return routes
        val now = clock.elapsedMillis()
        until.values.removeAll { it <= now }
        val last = routes.maxOfOrNull { it.rank } ?: return routes
        return routes.filter { it.rank == last || it !in until }
    }

    private companion object { const val PAUSE = 300_000L }
}

/**
 * Notices a socket that died without saying so: nothing comes, not even a part of a message. A silent one is asked to say something every five seconds, so a healthy
 * one is never silent for long; three silent looks in a row are 15 to 20 seconds without a frame. While a file has the line
 * the answers wait behind it, and a minute may pass. Counts looks, not the time of day: a phone that slept has not waited
 * for an answer.
 */
internal class Pulse(private val socket: LinkSocket, private val clock: SyncClock, private val dead: () -> Unit) {
    private var seen = socket.received
    private var silent = 0
    private var queued = 0
    private var timer: Cancellable? = null

    fun start() {
        timer = clock.after(EVERY, ::look)
    }

    fun stop() {
        timer?.cancel()
    }

    private fun look() {
        val now = socket.received
        if (now != seen) {
            seen = now
            silent = 0
            queued = 0
        } else if (if (socket.isBesideFile) ++queued == QUEUED else ++silent == LIMIT) return dead()
        else socket.ping()
        start()
    }

    private companion object {
        const val EVERY = 5_000L
        const val LIMIT = 3
        const val QUEUED = 12
    }
}
