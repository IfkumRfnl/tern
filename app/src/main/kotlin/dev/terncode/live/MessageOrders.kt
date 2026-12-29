package dev.terncode.live

import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus

/** What the user does with a message that was sent here: again, back into the field, or away. [forget]: the outbox may hold less now. */
internal class MessageOrders(private val backend: Backend, private val sends: Sends, private val forget: (Machine) -> Unit) {
    private val env = sends.key.environmentId
    private val id = sends.key.threadId
    private val draftKey = Drafts.key(env, id)

    private fun itemOf(machine: Machine, messageId: String) = machine.commands(id).firstOrNull { it.command.messageId == messageId }

    fun retry(messageId: String) {
        backend.on(env, { backend.notice("The machine is not there") }) { machine ->
            val item = itemOf(machine, messageId) ?: return@on forget(machine)
            // A message that waits for its thread to be made: that is what is tried again.
            val what = SentCommands.creation(machine.commands(id))?.takeIf { item.status == OutboxStatus.Queued && it.status != OutboxStatus.Queued } ?: item
            guarded {
                when {
                    what.status != OutboxStatus.Unknown -> machine.retry(what.command.commandId)
                    // The connection first; then the thread is looked up before anything goes.
                    !machine.isOnline -> machine.retryNow()
                    // The same command under the same id: the machine has a receipt if it came.
                    else -> machine.sendAgain(what.command.commandId)
                }
            }
        }
    }

    private fun guarded(work: () -> Unit) = try {
        work()
    } catch (_: Exception) {
        backend.notice("That could not be saved")
    }

    /**
     * The words go to the field when it is certain that the machine does not have the message: they are on the disk before
     * the outbox lets go of it, and stay there until the field has them.
     */
    fun takeBack(messageId: String, typed: Draft?, attachments: List<Attachment> = emptyList()) {
        val words = typed ?: return
        backend.on(env, { if (!sends.takeBack(messageId, null)) backend.notice(NOT_EDITABLE) }) { machine ->
            val item = itemOf(machine, messageId)
            if (item == null) {
                // The outbox has forgotten it: it was delivered, unless it never came there.
                if (!sends.takeBack(messageId, machine)) backend.notice("It has been delivered, so it cannot be edited")
                return@on forget(machine)
            }
            // Only these are certain; anything else may have arrived, whatever the screen still shows.
            if (item.status !in EDITABLE || item.mayHaveArrived || !item.canDiscard) return@on backend.notice(NOT_EDITABLE)
            // A thread that cannot be made takes no second try: the words are for a new one.
            val isLost = SentCommands.creation(machine.commands(id))?.let { it.status != OutboxStatus.Queued } == true
            val to = if (isLost) Drafts.NEW else draftKey
            if (!backend.words.put(KeptWord(messageId, sends.key, to, words, WordsFrom.Outbox))) return@on backend.notice("The words could not be saved")
            backend.attachments.keep(messageId)
            if (dropped(machine, item, keepsThread = !isLost)) {
                backend.words.ready(messageId)
                backend.attachments.give(messageId, to, env, attachments, isRefused = true)
                if (isLost) backend.notice("The words are in the new thread")
            } else {
                backend.words.drop(messageId)
                backend.attachments.stored(messageId)
                backend.notice(NOT_EDITABLE)
            }
            forget(machine)
        }
    }

    /** With the thread it would have made, which nothing else waits for, unless the next words are for that thread too. */
    private fun dropped(machine: Machine, item: OutboxItem, keepsThread: Boolean = false): Boolean {
        val making = SentCommands.creation(machine.commands(id))
        if (making != null && item.status == OutboxStatus.Queued && making.status != OutboxStatus.Queued && !making.canDiscard) return false
        if (!discarded(machine, item.command.commandId)) return false
        if (making != null && making.canDiscard && !keepsThread) discarded(machine, making.command.commandId)
        return true
    }

    private fun discarded(machine: Machine, commandId: String) = try {
        machine.discard(commandId)
    } catch (_: Exception) {
        false
    }

    /** [isTold]: the user knows that it may have been delivered. Else it was said that it was not sent, and that must still be so. */
    fun discard(messageId: String, isTold: Boolean) = backend.on(env, { sends.drop(messageId, null) }) { machine ->
        val item = itemOf(machine, messageId)
        // What the machine may have is not taken from under it.
        val left = item?.takeIf { !it.mayHaveArrived }?.let { SentCommands.head(it)?.attachments }.orEmpty()
        when {
            item != null && !isTold && (item.mayHaveArrived || item.status == OutboxStatus.Unknown) -> backend.notice("It may have been delivered by now")
            item != null && !dropped(machine, item) -> backend.notice(if (item.status == OutboxStatus.Queued || item.status == OutboxStatus.InFlight) "It is on its way" else "The machine is being asked about it")
            item == null && !sends.drop(messageId, machine) -> backend.notice("It has been delivered")
            item != null -> backend.attachments.dropped(messageId, env, left)
        }
        forget(machine)
    }

    private companion object {
        const val NOT_EDITABLE = "It may have been delivered, so it cannot be edited"
        val EDITABLE = setOf(OutboxStatus.NotDelivered, OutboxStatus.NotSent, OutboxStatus.Rejected, OutboxStatus.Queued)
    }
}
