package dev.terncode.sync.shell

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.ShellProject
import dev.terncode.protocol.model.ShellSnapshot
import dev.terncode.protocol.model.ShellStreamItem
import dev.terncode.protocol.model.ShellThread
import dev.terncode.sync.list.Chunked
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

enum class ShellStatus { Empty, Cached, Synchronizing, Live }

/** The rows of the inbox and the projects. Immutable; rows that did not change are the same objects. The archive has its own query. */
class ShellData internal constructor(
    val sequence: Long,
    val threads: Chunked<ShellThread>,
    val projects: Chunked<ShellProject>,
    val olderSettled: RawJson?,
) {
    internal fun with(sequence: Long = this.sequence, threads: Chunked<ShellThread> = this.threads, projects: Chunked<ShellProject> = this.projects) =
        ShellData(sequence, threads, projects, olderSettled)

    internal companion object {
        fun of(s: ShellSnapshot) = ShellData(s.snapshotSequence, Chunked.of(s.threads), Chunked.of(s.projects), s.olderSettled)
    }
}

/**
 * [generation] changes with every full snapshot, 0 until the first, and when there were too many removals to name;
 * [removedAt] has the sequences of the removals since. Whoever read something for an older generation reads it again.
 */
class ShellState internal constructor(
    val data: ShellData?,
    val status: ShellStatus,
    val error: String? = null,
    val generation: Long = 0,
    val removedAt: Map<String, Long> = emptyMap(),
) {
    internal fun copy(
        data: ShellData? = this.data,
        status: ShellStatus = this.status,
        error: String? = this.error,
        generation: Long = this.generation,
        removedAt: Map<String, Long> = this.removedAt,
    ) = ShellState(data, status, error, generation, removedAt)

    companion object {
        val EMPTY = ShellState(null, ShellStatus.Empty)

        internal fun statusWithoutLiveData(data: ShellData?) = if (data == null) ShellStatus.Empty else ShellStatus.Cached
    }
}

/** What differs between two states of the shell. The order of threads and projects is the reader's own. */
class ShellChange internal constructor(val everything: Boolean, val threads: Set<String>, val projects: Set<String>) {
    val isEmpty: Boolean get() = !everything && threads.isEmpty() && projects.isEmpty()

    operator fun plus(next: ShellChange) = ShellChange(everything || next.everything, threads + next.threads, projects + next.projects)

    companion object {
        val EMPTY = ShellChange(false, emptySet(), emptySet())
    }
}

fun interface ShellListener {
    fun changed(state: ShellState, change: ShellChange)
}

/** One value of the shell stream, read off the sync thread. */
class ShellInput internal constructor(internal val item: ShellStreamItem) {
    companion object {
        /** Throws [dev.terncode.protocol.decode.direct.DecodeException]. Safe to call from several threads. */
        fun decode(text: String) = ShellInput(DirectDecoder.shellItem(text))
    }
}

/** What a server's shell depends on. Rows of another identity cannot be resumed from. */
data class ShellIdentity(val serverVersion: String, val databaseMigration: String?, val omitIdleSubagents: Boolean, val omitOlderSettled: Boolean)

/** The server snapshot the rows descend from, directly or through the cache. */
data class ShellOrigin(val identity: ShellIdentity, val snapshotAt: Long)

class CachedShell internal constructor(val data: ShellData, val origin: ShellOrigin?) {
    /** For the store's own thread: rows and projects, in the form of the wire. */
    fun encode(): String = JSON.encodeToString(ShellSnapshot.serializer(), ShellSnapshot.of(data.sequence, data.threads, data.projects, data.olderSettled))

    companion object {
        fun decode(text: String, origin: ShellOrigin?): CachedShell = CachedShell(ShellData.of(checkNotNull(DirectDecoder.shellSnapshot(text))), origin)

        /** One row, for a store that keeps them apart. */
        fun encodeRow(row: ShellThread): String = JSON.encodeToString(ShellThread.serializer(), row)

        @OptIn(ExperimentalSerializationApi::class)
        private val JSON = Json(ProtocolJson.plain) { explicitNulls = false }
    }
}
