package dev.terncode.sync.thread

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.ThreadSnapshot
import dev.terncode.protocol.model.ThreadStreamItem
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

enum class ThreadStatus { Empty, Cached, Synchronizing, Live, Deleted }

/** What the UI shows of a thread. Immutable. */
class ThreadState internal constructor(
    val data: ThreadData?,
    val status: ThreadStatus,
    val error: String? = null,
    val history: ThreadHistory = ThreadHistory.EMPTY,
    val sequence: Long = 0,
) {
    internal fun copy(
        data: ThreadData? = this.data,
        status: ThreadStatus = this.status,
        error: String? = this.error,
        history: ThreadHistory = this.history,
        sequence: Long = this.sequence,
    ) = ThreadState(data, status, error, history, sequence)

    internal fun isSameAs(other: ThreadState) =
        data === other.data && status == other.status && error == other.error && history == other.history && sequence == other.sequence

    companion object {
        val EMPTY = ThreadState(null, ThreadStatus.Empty)

        internal fun statusWithoutLiveData(data: ThreadData?) = if (data == null) ThreadStatus.Empty else ThreadStatus.Cached
    }
}

/** Told on the sync thread after every change that can be seen; [change] is what differs from the state told before. */
fun interface ThreadListener {
    fun changed(state: ThreadState, change: ThreadChange)
}

internal fun isWorkActive(status: ItemStatus) = status == ItemStatus.Pending || status == ItemStatus.Running || status == ItemStatus.Waiting

/** One value of a thread stream, read and completed off the sync thread. */
sealed interface ThreadInput {
    /** How long its text was. */
    val chars: Int get() = 0

    class Event internal constructor(internal val event: ThreadStreamItem.Event, override val chars: Int) : ThreadInput

    /** [history] is null for a complete timeline. */
    class Snapshot internal constructor(internal val data: ThreadData, internal val sequence: Long, internal val history: ThreadHistory?, override val chars: Int) : ThreadInput

    data object Synchronized : ThreadInput

    /** A kind of value this client does not know: passed over and counted. */
    class Unknown internal constructor(val kind: String, override val chars: Int) : ThreadInput

    companion object {
        /** Throws [dev.terncode.protocol.decode.direct.DecodeException]. Safe to call from several threads. */
        fun decode(text: String): ThreadInput = when (val item = DirectDecoder.threadItem(text)) {
            is ThreadStreamItem.Event -> Event(item, text.length)
            is ThreadStreamItem.Snapshot -> of(item.snapshot, text.length)
            is ThreadStreamItem.Synchronized -> Synchronized
            is ThreadStreamItem.Unknown -> Unknown(item.kind, text.length)
        }

        /** The body of an HTTP snapshot. */
        fun decodeSnapshot(text: String): Snapshot = of(DirectDecoder.threadSnapshot(text), text.length)

        internal fun of(snapshot: ThreadSnapshot, chars: Int, data: ThreadData = BoundedSnapshot.restore(snapshot)) = Snapshot(
            data,
            snapshot.snapshotSequence,
            if (!snapshot.isBounded) null
            else ThreadHistory(snapshot.historyCursor, snapshot.hasMoreHistory ?: false, latestLocalTurnOrdinal = snapshot.latestLocalTurnOrdinal),
            chars,
        )
    }
}

/** A window of a thread as it is kept between visits. [paging] is null when the server has not shown that it pages. */
class CachedThread internal constructor(internal val data: ThreadData, val sequence: Long, internal val paging: ThreadHistory?) {
    val threadId: String get() = data.thread.id

    /** For the store's own thread: JSON in the form of the wire, so there is one format. */
    fun encode(): String {
        val snapshot = ThreadSnapshot(sequence, data.toProjection())
        if (paging != null) snapshot.withHistory(paging.historyCursor, paging.hasMoreHistory, paging.latestLocalTurnOrdinal)
        return JSON.encodeToString(ThreadSnapshot.serializer(), snapshot)
    }

    internal val history: ThreadHistory get() = paging ?: ThreadHistory.EMPTY

    /** As it is shown before the stream says anything. */
    internal fun shown() = ThreadState(data, ThreadStatus.Cached, null, history, sequence)

    companion object {
        /** Throws if the text is damaged or of another version: then there is no cache. */
        fun decode(text: String): CachedThread {
            val snapshot = DirectDecoder.threadSnapshot(text)
            // What a body was not there for when the server left it out stays as it was shown.
            return ThreadInput.of(snapshot, text.length, BoundedSnapshot.data(snapshot)).let { CachedThread(it.data, it.sequence, it.history) }
        }

        @OptIn(ExperimentalSerializationApi::class)
        private val JSON = Json(ProtocolJson.turnItems) { explicitNulls = false }
    }
}
