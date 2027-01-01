package dev.terncode.testing.outbox

/** Decision 008 as statements that hold after everything that happens, and where everything must end. */
internal class Invariants(private val world: OutboxWorld) {
    private val before = HashMap<String, Status>()
    private val told = HashMap<String, Status?>()

    private val third = ThirdRules(world)
    private val tracks get() = world.rules.tracks

    private fun fail(what: String): Nothing = world.fail(what)

    /** After a start nobody has heard of any change. */
    fun forget() {
        told.clear()
        before.clear()
        world.outbox.commands().forEach { before[it] = world.outbox.status(it) ?: fail("$it has no status") }
    }

    /** Right after a crash, before anything else happens: nothing the user sent is lost, and what is left stands in its order. */
    fun restarted() {
        for ((id, track) in tracks) {
            if (id !in world.submitted || track.isDiscarded || track.isLeaving || world.outbox.status(id) != null) continue
            checkConfirmed(id, track)
        }
        val known = world.outbox.commands().filter { it in world.submitted && tracks.getValue(it).tappedAt < 0 }
        val inOrder = world.submitted.keys.filter { it in known }
        if (known != inOrder) fail("after the crash the order is $known, and was $inOrder")
    }

    fun told(threadId: String, commandId: String) {
        world.outbox.status(commandId).let { told[commandId] = it }
        val expected = tracks[commandId]?.threadId ?: world.disk.injected[commandId]?.command?.threadId ?: return
        if (threadId != expected) fail("$commandId is of $expected, told as $threadId")
    }

    fun check() {
        val now = world.outbox.commands().associateWith { world.outbox.status(it) ?: fail("$it is listed and has no status") }
        (now.keys - world.submitted.keys - world.disk.injected.keys).firstOrNull()?.let { fail("$it was never accepted") }
        for ((id, status) in now) checkStatus(id, status)
        for (id in before.keys + now.keys) checkChange(id, before[id], now[id])
        told.clear()
        before.clear()
        before += now
    }

    private fun checkStatus(id: String, status: Status) {
        if (id in world.disk.injected) return
        if (status == Status.Unreadable && id in world.disk.foundUnreadable) return
        val track = tracks.getValue(id)
        if (world.third) checkThird(id, status, track)
        when (status) {
            Status.NotDelivered -> {
                if (!world.rules.isUrgent(id)) fail("$id was given up")
                if (!track.isKnownAbsent) fail("$id is called not delivered and nobody looked (008.1)")
                if (track.accepted && !track.mayHaveForgotten) fail("$id is called not delivered and was acknowledged")
                if (track.sends == 0 && world.crashes == 0) fail("$id is called not delivered and was never sent")
            }
            Status.NotSent -> if (track.sends > 0) fail("$id was sent")
            Status.InFlight -> if (!world.isOpen) fail("$id is in flight without a socket")
            Status.Unreadable -> fail("$id is readable")
            Status.Confirmed -> checkConfirmed(id, track)
            else -> Unit
        }
    }

    private fun checkThird(id: String, status: Status, track: Track) {
        if (status == Status.NotDelivered) third.checkNotDelivered(id, track)
        if (status == Status.Rejected) third.checkRejected(id, track)
    }

    /** 008.5 */
    private fun checkConfirmed(id: String, track: Track) {
        if (track.accepted) return
        if (world.submitted[id] is CreateThread && !world.server.isMissing(track.threadId)) return
        if (world.submitted[id] !is SendMessage) fail("$id is confirmed and was not acknowledged (008.5)")
        val isThere = world.server.runs.any { it.commandId == id }
        if (!isThere) fail("$id is confirmed and never arrived")
    }

    private fun checkChange(id: String, old: Status?, new: Status?) {
        if (old == new) return
        if (id !in told) fail("$id changed from $old to $new and nobody was told")
        if (told[id] != new) fail("$id was told as ${told[id]} and is $new")
        if (new != null || tracks[id]?.isDiscarded == true) return
        val track = tracks[id] ?: fail("$id was forgotten")
        checkConfirmed(id, track)
        val facts = world.shown[track.threadId]
        if (!track.accepted && (facts == null || !world.rules.effectIn(id, facts))) fail("$id was forgotten and is not in its thread")
    }

    fun checkSettled(threads: Collection<String>) {
        val facts = threads.associateWith(world.server::facts)
        for ((id, wanted) in world.submitted) if (tracks[id]?.isDiscarded != true) checkEnd(id, wanted, facts.getValue(wanted.threadId))
        val runs = world.server.runs
        for (run in runs) if (runs.count { it.messageId != null && it.messageId == run.messageId } > 1) fail("two runs for ${run.messageId}")
        val messages = world.submitted.values.filterIsInstance<SendMessage>()
        for (message in messages.toSet()) {
            val wanted = messages.count { it == message }
            val started = runs.count { message.text in it.payload }
            if (started > wanted) fail("$started runs for $wanted times \"${message.text}\"")
        }
    }

    private fun checkEnd(id: String, wanted: Wanted, facts: ThreadFacts) {
        val status = world.outbox.status(id)
        if (status == Status.Unreadable || third.mayStayOpen(id, tracks.getValue(id), status)) return
        val sentOnce = world.sends(id).isNotEmpty()
        val there = world.rules.effectIn(id, facts)
        val isLost = wanted.threadId in world.server.gone || wanted.threadId in world.server.unreadable
        when {
            wanted is StopRun || isLost -> checkUnseen(id, status, tracks.getValue(id))
            there && status != null && status != Status.Confirmed && !(wanted is AnswerRequest && status in ANSWERED) -> fail("$id is in the thread but $status")
            !there && status == null -> fail("$id was lost: $wanted")
            !there && status !in SETTLED -> fail("$id never came to an end: $status")
            // After a crash between the store and the send, "perhaps sent" is all it can know.
            !sentOnce && status == Status.NotDelivered && world.crashes == 0 -> fail("$id was given up without a send")
        }
        if (world.strict && there && wanted is AnswerRequest && !isLost) checkAnswer(id, status, tracks.getValue(id))
    }

    /** Nothing in a thread can show the effect, so the reply is all there is. */
    private fun checkUnseen(id: String, status: Status?, track: Track) {
        val hasArrived = track.accepted || world.server.runs.any { it.commandId == id }
        if (status == null && !hasArrived) fail("$id was lost")
        val ends = if (hasArrived) ANSWERED + Status.Acked + Status.Confirmed + null else ANSWERED
        val mayWait = track.threadId in world.server.unreadable && track.sends > 0
        if (status !in ends && !(mayWait && status == Status.Unknown)) fail("$id never came to an end: $status")
    }

    private fun checkAnswer(id: String, status: Status?, track: Track) {
        if (track.accepted && world.crashes == 0 && status != null && status != Status.Confirmed) fail("$id was acknowledged and is $status")
        if (!track.accepted && track.sends == 0 && world.crashes == 0 && status !in NEVER_SENT) fail("$id was never sent, its request is gone, and it is $status")
    }

    private companion object {
        val SETTLED = setOf(Status.Rejected, Status.NotDelivered, Status.NotSent)
        val ANSWERED = SETTLED + Status.AnsweredElsewhere
        val NEVER_SENT = setOf(Status.AnsweredElsewhere, Status.NotSent)
    }
}
