package dev.terncode.testing

import dev.terncode.testing.ThirdFault as Fault
import dev.terncode.testing.outbox.OutboxPorts
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.RowUnreadable
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.StoreFailed
import dev.terncode.testing.outbox.StoredCommand

/** The rows of [ThirdToyOutbox], in memory and in the store. */
internal abstract class ThirdToyBase(protected val ports: OutboxPorts, protected val fault: Fault?) {
    protected val rows = ArrayList<ThirdRow>()
    protected val now get() = ports.clock.nowMillis()
    protected val wait = StoreWait(fault) { now }
    protected var isStart = true

    init {
        if (fault == Fault.ReadsAllRows) ports.store.readAll().forEach(::found) else readRows()
        isStart = false
    }

    private fun readRows() {
        for (key in ports.store.keys()) try {
            ports.store.read(key.commandId)?.let(::found)
        } catch (_: RowUnreadable) {
            if (fault == Fault.StopsAtRow) return
            if (fault == Fault.DropsRow) continue
            val command = OutgoingCommand(key.commandId, key.threadId, null, "")
            rows += ThirdRow(command, ThirdState(if (fault == Fault.RowBlocks) Status.Unknown else Status.Unreadable, now, ThirdKind.Stop))
            if (fault == Fault.RewritesRow) ports.store.delete(key.commandId)
        }
    }

    private fun found(stored: StoredCommand) {
        val state = ThirdState.read(stored.state)
        rows += when {
            state == null -> ThirdRow(stored.command, ThirdState(Status.Unreadable, now, ThirdKind.Stop))
            state.status == Status.InFlight -> ThirdRow(stored.command, state.copy(status = Status.Unknown))
            else -> ThirdRow(stored.command, state)
        }
        if (fault == Fault.ForgetsLastSend) rows.last().let { it.state = it.state.copy(sent = it.state.sent.copy(last = 0)) }
    }

    protected fun stored(row: ThirdRow, state: ThirdState) = StoredCommand(row.command, state.text())

    protected fun tell(row: ThirdRow) = try {
        ports.listener.changed(row.thread, row.command.commandId)
    } catch (_: RuntimeException) {
        // Its own affair.
    }

    protected fun install(row: ThirdRow, next: ThirdState) {
        val isShown = row.state.status != next.status
        row.state = next
        if (isShown) tell(row)
    }

    /** What must be on disk before it counts. */
    protected fun put(row: ThirdRow, next: ThirdState): Boolean {
        if (!wait.isOpen) return false
        try {
            ports.store.write(stored(row, next))
        } catch (_: StoreFailed) {
            wait.failed()
            return false
        }
        wait.worked()
        install(row, next)
        return true
    }

    /** What is so, whether it can be stored or not: the next start finds the older state and looks the command up again. */
    protected fun force(row: ThirdRow, next: ThirdState) {
        if (row.state == next) return
        try {
            ports.store.write(stored(row, next))
        } catch (_: StoreFailed) {
            // See above.
        }
        install(row, next)
    }
}
