package dev.terncode.testing.outbox

/** The socket of a world. */
internal class WorldTransport(private val world: OutboxWorld, private val points: CrashPoints) : OutboxTransport {
    val replies = ArrayDeque<Pair<String, Reply>>()

    /** Those of sockets that are gone. */
    val lost = ArrayDeque<Pair<String, Reply>>()
    val wanted = LinkedHashSet<String>()
    var isSocketDying = false

    override fun send(command: OutgoingCommand) {
        points.pass("before send")
        world.rules.check(command)
        world.rules.sending(command)
        world.sent += OutboxWorld.Sent(command, world.now, world.connection)
        val fate = world.fates.removeFirstOrNull() ?: Fate.Answered
        val reply = if (fate.arrives) world.server.handle(command) else null
        answer(fate, reply)?.let { (if (fate.isAnswered) replies else lost) += command.commandId to it }
        if (fate.endsSocket) isSocketDying = true
        points.pass("after send")
        if (!fate.throws) return
        world.rules.threw(command.commandId)
        throw TransportFailed(fate.name)
    }

    private fun answer(fate: Fate, reply: Reply?): Reply? = when (fate) {
        Fate.AppliedThenRefused -> if (reply is Reply.Accepted) Reply.Refused("Failed to dispatch orchestration command.", Refusal.Ambiguous) else reply
        Fate.Busy -> Reply.Refused(BUSY, Refusal.Ambiguous)
        Fate.RefusedEarly -> Reply.Refused("Provider instance \"fake\" is disabled.", Refusal.BeforeAnything)
        else -> reply
    }

    override fun replyOverdue(commandId: String) {
        if (world.strict) world.rules.checkOverdue(commandId)
        world.overdue += commandId
        isSocketDying = true
    }

    override fun wantsLookUp(threadId: String) {
        wanted += threadId
    }

    fun disconnected() {
        isSocketDying = false
        lost += replies
        replies.clear()
        wanted.clear()
    }

    private companion object {
        const val BUSY = "The T3 Code server database is busy (SQLITE_BUSY). Wait a moment, then retry."
    }
}
