package dev.terncode.live

import dev.terncode.feature.composer.model.ContextReferences
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.inbox.model.ThreadKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One piece of T3's message context (contracts composerContext.ts): a reply quoted, output of a terminal. [record] as it goes.
 * An [inline] one is named in the words, as T3 names a pick of `#` or `@`; it shows no chip of its own.
 */
internal class ContextPiece(val id: String, val label: String, val record: JsonObject, val inline: Boolean = false)

/**
 * What waits to go with the next message of each thread, beside its words. With a [keep] it is on the disk too, as T3's drafts
 * keep their context chips, so a process that dies does not lose them.
 */
internal class ContextDesk(private val keep: ComposerKeep? = null) {
    private val pieces = ConcurrentHashMap<ThreadKey, List<ContextPiece>>()
    private val watchers = CopyOnWriteArrayList<() -> Unit>()

    operator fun get(key: ThreadKey): List<ContextPiece> = pieces.computeIfAbsent(key) { keep?.get(it)?.contexts.orEmpty() }

    fun add(key: ThreadKey, piece: ContextPiece) {
        get(key)
        // T3 keeps 200 at most; one more of the same is not two.
        kept(key, pieces.compute(key) { _, now -> (now.orEmpty().filter { it.id != piece.id } + piece).takeLast(MOST) })
    }

    fun remove(key: ThreadKey, id: String) {
        get(key)
        kept(key, pieces.computeIfPresent(key) { _, now -> now.filter { it.id != id } })
    }

    /** The draft they were for is thrown away. */
    fun clear(key: ThreadKey) {
        if (get(key).isEmpty()) return
        pieces[key] = emptyList()
        kept(key, emptyList())
    }

    /** The chips of the composer: what the words do not name already. */
    fun chips(key: ThreadKey): List<ContextPiece> = get(key).filter { !it.inline }

    /**
     * The message as it goes, with the chips its words do not name named before them, and its `OrchestrationMessageContext`:
     * only what the words name, as the agent reads nothing else. Taken: it goes once.
     */
    fun takeFor(key: ThreadKey, message: OutgoingMessage): Pair<OutgoingMessage, JsonObject?> {
        val now = get(key).takeIf { it.isNotEmpty() } ?: return message to null
        pieces[key] = emptyList()
        kept(key, emptyList())
        val bound = ContextReferences.bind(message.text, now.map { it.record to it.inline })
        val context = bound.records.takeIf { it.isNotEmpty() }?.let { records ->
            buildJsonObject {
                put("version", 1)
                put("records", buildJsonArray { records.forEach { add(it) } })
            }
        }
        return message.copy(references = bound.before) to context
    }

    /** What goes with a message: T3's `OrchestrationMessageContext`, or null. Taken: it goes once. */
    fun take(key: ThreadKey): JsonObject? {
        val now = get(key).takeIf { it.isNotEmpty() } ?: return null
        pieces[key] = emptyList()
        kept(key, emptyList())
        return buildJsonObject {
            put("version", 1)
            put("records", buildJsonArray { for (p in now) add(p.record) })
        }
    }

    private fun kept(key: ThreadKey, now: List<ContextPiece>?) {
        keep?.contexts(key, now.orEmpty())
        tell()
    }

    /** The machine is taken off the phone; [keep] forgets by itself. */
    fun forget(environmentId: String) {
        pieces.keys.removeAll { it.environmentId == environmentId }
        tell()
    }

    fun observe(watcher: () -> Unit): AutoCloseable {
        watchers += watcher
        return AutoCloseable { watchers -= watcher }
    }

    private fun tell() = watchers.forEach { it() }

    companion object {
        private const val MOST = 200

        /** Of the new thread's draft, whatever machine it goes to. */
        val NEW = ThreadKey("", "new")
    }
}
