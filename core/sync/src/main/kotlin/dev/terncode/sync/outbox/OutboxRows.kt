package dev.terncode.sync.outbox

import dev.terncode.sync.outbox.OutboxStatus.Acked
import dev.terncode.sync.outbox.OutboxStatus.InFlight
import dev.terncode.sync.outbox.OutboxStatus.NotDelivered
import dev.terncode.sync.outbox.OutboxStatus.NotSent
import dev.terncode.sync.outbox.OutboxStatus.Queued
import dev.terncode.sync.outbox.OutboxStatus.Rejected
import dev.terncode.sync.outbox.OutboxStatus.Unknown
import java.util.zip.CRC32

/** An entry as a row of the store, with a checksum over command and state, and back. */
internal object OutboxRows {
    private const val VERSION = "3"

    /** Of before decision 011: without the last numbers and the rollback. */
    private const val OLD_VERSION = "2"
    private const val SEPARATOR = "\u001f"
    private const val FIELDS = 14
    private const val OLD_FIELDS = 11
    private const val NO_BYTE_OF_UTF8 = 0xff
    private val FLAGS = Regex("[mrqc]s?o?u?t?p?")
    private val UNDECIDED = setOf(InFlight, Unknown)
    private val WITH_SENDS = setOf(InFlight, Unknown, Acked, NotDelivered, Rejected)

    fun row(entry: OutboxEntry): OutboxRow = with(entry) {
        val request = (effect as? Effect.Request)?.requestId.orEmpty()
        val rollback = firstRollback
        val fields = listOf(
            sends, status.name, firstSentAt, lastSentAt, retriedAt, place, since, flags(entry), ackSequence, total, firstServerAt,
            request.length, (rollback?.length ?: -1) + 1, request + rollback.orEmpty() + message,
        ).joinToString(SEPARATOR)
        OutboxRow(command, VERSION + SEPARATOR + check(command, fields) + SEPARATOR + fields)
    }

    private fun flags(entry: OutboxEntry) = buildString {
        append(
            when (entry.effect) {
                Effect.Message -> 'm'
                Effect.Receipt -> 'r'
                Effect.Create -> 'c'
                is Effect.Request -> 'q'
            },
        )
        if (entry.everSent) append('s')
        if (entry.overtaken) append('o')
        if (entry.isUrgent) append('u')
        if (entry.isTapped && entry.status in UNDECIDED) append('t')
        if (entry.wasRejectedBefore && entry.status == Rejected) append('p')
    }

    /** A command found in the store after a start. In flight means: nobody is left to hear the answer. */
    fun entry(row: OutboxRow): OutboxEntry = read(row) ?: unreadable(row.command)

    /** Of a row that is kept as it is and shown. */
    fun unreadable(command: OutboxCommand) = OutboxEntry(command, Effect.Message, false, OutboxStatus.Unreadable)

    /** Of the whole row: neither a text nor a state that was damaged may be acted on. */
    private fun check(command: OutboxCommand, fields: String): String {
        val crc = CRC32()
        for (text in listOf(command.commandId, command.threadId, command.messageId.orEmpty(), command.payload, fields)) {
            crc.update(text.toByteArray())
            crc.update(NO_BYTE_OF_UTF8)
        }
        return crc.value.toString()
    }

    private fun read(row: OutboxRow): OutboxEntry? {
        val parts = row.state.split(SEPARATOR, limit = 3)
        if (parts.size != 3 || parts[1] != check(row.command, parts[2])) return null
        val fields = when (parts[0]) {
            VERSION -> parts[2].split(SEPARATOR, limit = FIELDS).takeIf { it.size == FIELDS }
            OLD_VERSION -> parts[2].split(SEPARATOR, limit = OLD_FIELDS).takeIf { it.size == OLD_FIELDS }?.let(::ofOld)
            else -> null
        } ?: return null
        if (!FLAGS.matches(fields[7])) return null
        val status = OutboxStatus.entries.firstOrNull { it.name == fields[1] } ?: return null
        val entry = Fields(fields).entry(row.command, status)?.takeIf(::makesSense) ?: return null
        if (status == InFlight) entry.status = Unknown
        return entry
    }

    /** How often an old one was sent in all is not in it: as if twice, so that no refusal is taken for that of a first send. */
    private fun ofOld(fields: List<String>): List<String> {
        val total = if ('s' in fields[7]) "2" else "0"
        return fields.take(9) + listOf(total, "0", fields[9], "0", fields[10])
    }

    private class Fields(private val all: List<String>) {
        private val text = all[13]
        private val flags = all[7]

        private fun number(at: Int): Long? = all[at].toLongOrNull()?.takeIf { it >= 0 }

        private fun count(at: Int): Int? = number(at)?.let { minOf(it, Int.MAX_VALUE.toLong()).toInt() }

        fun entry(command: OutboxCommand, status: OutboxStatus): OutboxEntry? {
            val request = count(11)?.takeIf { it <= text.length } ?: return null
            val rollback = count(12)?.takeIf { maxOf(it - 1, 0) <= text.length - request } ?: return null
            val entry = OutboxEntry(command, effect(text.take(request)), 'u' in flags, status)
            if (!numbers(entry)) return null
            entry.firstRollback = if (rollback == 0) null else text.substring(request, request + rollback - 1)
            entry.message = text.substring(request + maxOf(rollback - 1, 0))
            entry.overtaken = 'o' in flags
            // One of before T-0104e can say so of a command that is over.
            entry.isTapped = 't' in flags && status in UNDECIDED
            entry.wasRejectedBefore = 'p' in flags
            return entry.takeIf { ('s' in flags) == it.everSent }
        }

        private fun numbers(to: OutboxEntry): Boolean {
            to.sends = count(0) ?: return false
            to.firstSentAt = number(2) ?: return false
            to.lastSentAt = number(3) ?: return false
            to.retriedAt = number(4) ?: return false
            to.place = number(5) ?: return false
            to.since = number(6) ?: return false
            to.ackSequence = number(8) ?: return false
            to.total = count(9) ?: return false
            to.firstServerAt = number(10) ?: return false
            return true
        }

        private fun effect(request: String): Effect = when (flags[0]) {
            'm' -> Effect.Message
            'r' -> Effect.Receipt
            'c' -> Effect.Create
            else -> Effect.Request(request)
        }
    }

    private fun makesSense(entry: OutboxEntry): Boolean = with(entry) {
        val sent = if (status == Queued || status == NotSent) !everSent else everSent || status !in WITH_SENDS
        sent && sends in 0..OutboxEntry.MAX_SENDS && status != OutboxStatus.Unreadable && (effect != Effect.Message || command.messageId != null) &&
            (!wasRejectedBefore || status == Rejected)
    }
}
