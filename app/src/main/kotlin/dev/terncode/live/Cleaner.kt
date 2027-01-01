package dev.terncode.live

import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus

/** Commands that ended badly and are not messages: the user is told, and they are dropped. [over] hears of each once, before that. */
internal class Cleaner(private val notice: (String) -> Unit, private val over: (Machine, String, OutboxItem) -> Unit = { _, _, _ -> }) : MachineWatcher {
    private val told = HashSet<String>()

    override fun command(machine: Machine, threadId: String, commandId: String) {
        val item = machine.commands(threadId).firstOrNull { it.command.commandId == commandId }
        if (item == null || !SentCommands.isOver(item)) {
            told -= commandId
            return
        }
        if (told.add(commandId)) {
            words(item)?.let(notice)
            over(machine, threadId, item)
        }
        // Not from inside the outbox. An answer that was refused can only be dropped after its thread was looked up: it is told then.
        if (item.canDiscard) machine.post { machine.discard(commandId) }
    }

    private fun words(item: OutboxItem): String? = when (item.status) {
        OutboxStatus.NotDelivered -> nameOf(item)?.let { if (item.mayHaveArrived) "$it: not confirmed" else "$it: not delivered" }
        OutboxStatus.Rejected -> nameOf(item)?.let { "$it: refused. ${item.refusal.orEmpty().lineSequence().first().take(80)}".trimEnd() }
        // Nothing of the user's is lost with it.
        OutboxStatus.AnsweredElsewhere -> null
        else -> nameOf(item)?.let { "$it: not sent" }
    }

    /** What it was, for the user; null for what the user has not asked for. */
    private fun nameOf(item: OutboxItem): String? = when (val type = SentCommands.head(item)?.type) {
        "thread.visit" -> null
        "run.interrupt" -> "Stop"
        "queued-run.edit" -> "Editing the queued message"
        "queued-run.cancel" -> "Taking out of the queue"
        "runtime-request.respond", "thread.user-input.dismiss" -> "Your answer"
        "thread.runtime-mode.set" -> "Access"
        null -> "Something you did"
        else -> type.removePrefix("thread.").replace('-', ' ').replaceFirstChar(Char::uppercase)
    }
}
