package dev.terncode.sync.thread

import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.UserInputRequestItem
import dev.terncode.sync.StreamFailure
import dev.terncode.sync.cut
import dev.terncode.sync.outbox.OutboxLimits
import dev.terncode.sync.retryDelay

/** What the present connection says about a thread: nothing yet, all of it, that it is not there, or that it may not be followed. */
internal enum class LookUp { Open, Synchronized, Gone, Impossible }

/** Who follows a thread, and what they are told. For the outbox alone it is asked for seldom once it has failed for long (docs/decisions/011.3). */
internal interface ThreadInterest {
    val isShown: Boolean get() = true

    /** By the outbox. */
    val isWanted: Boolean get() = false

    /** The look-up is another one, or came out the same once more. */
    fun lookedUp() = Unit

    /** An attempt failed, and the next may not. */
    fun failed() = Unit

    companion object { val SHOWN = object : ThreadInterest { } }
}

/** What went wrong on the present connection, and what follows from it. */
internal class ThreadKnowledge {
    /** The thread is not there. */
    var isGone = false

    /** Asking again would not help, as far as one can tell. */
    var isBarred = false
        private set

    /** A snapshot could not be read, and none has been since. */
    var isNewer = false
        private set

    /** In a row. */
    private var failures = 0
    private var failingSince = 0L

    /** Since when it has worked. */
    private var workedAt = NEVER
    private var last = LookUp.Open
    private var isRepeated = false

    fun newConnection() {
        isBarred = false
        isGone = false
        failures = 0
        workedAt = NEVER
    }

    /** Values came, and could be applied. The waits start anew when that lasts: one that breaks each time it is caught up would be asked for four times a second. */
    fun worked(now: Long) {
        if (workedAt == NEVER || workedAt > now) workedAt = now
        isBarred = false
    }

    fun snapshotCame() {
        isGone = false
        isNewer = false
    }

    /** [isFirstValue]: what could not be read is what a new subscription begins with, a snapshot. */
    fun ended(failure: StreamFailure, isFirstValue: Boolean) {
        isBarred = failure is StreamFailure.Refused && failure.authorization
        if (failure == StreamFailure.Unreadable && isFirstValue) isNewer = true
    }

    /** How long to wait for the next attempt. Null: do not. */
    fun failed(now: Long, interest: ThreadInterest): Long? {
        if (workedAt != NEVER && now - workedAt >= LONG) failures = 0
        workedAt = NEVER
        if (failures == 0 || now < failingSince) failingSince = now
        val delay = retryDelay(failures++)
        return when {
            // A new connection would help.
            isBarred -> SLOW.takeIf { interest.isWanted }
            interest.isWanted && !interest.isShown && now - failingSince >= LONG -> SLOW
            else -> delay
        }
    }

    fun message(failure: StreamFailure): String =
        if (isNewer) NEWER else (failure as? StreamFailure.Refused)?.message?.let { cut(it, OutboxLimits.REFUSAL) } ?: SYNC_ERROR

    fun lookUp(isCaughtUp: Boolean): LookUp = when {
        isGone -> LookUp.Gone
        isCaughtUp -> LookUp.Synchronized
        isBarred -> LookUp.Impossible
        else -> LookUp.Open
    }

    /** It was looked at once more, and came out the same. */
    fun repeated() {
        isRepeated = true
    }

    /** Whether it is another one than the last time, or the same once more. */
    fun isNew(now: LookUp): Boolean = (now != last || isRepeated).also {
        last = now
        isRepeated = false
    }

    companion object {
        const val NEWER = "This thread uses a newer protocol"
        private const val SYNC_ERROR = "Could not synchronize the thread."
        const val SLOW = 60_000L
        private const val LONG = 30_000L
        private const val NEVER = Long.MIN_VALUE

        /** Old bounded caches can lack a pending question's card; replay alone cannot bring it back. */
        fun lacksPendingQuestion(data: ThreadData?): Boolean {
            if (data == null) return false
            val pending = data.records.requests.filter { it.kind == "user_input" && it.status == RequestStatus.Pending }.mapTo(HashSet()) { it.id }
            if (pending.isEmpty()) return false
            for (item in data.items) if (item is UserInputRequestItem) pending -= item.requestId
            return pending.isNotEmpty()
        }
    }
}
