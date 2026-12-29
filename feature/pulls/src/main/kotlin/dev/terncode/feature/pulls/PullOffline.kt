package dev.terncode.feature.pulls

import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.words
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What a pull request's page shows while its machine is away, besides the detail ([PullFirst]): the last activity and the
 * pages of its changes that were read, as T3 keeps them (`persistQuery`). Main thread; the disk is read and written elsewhere.
 */
internal class PullOffline(private val copies: PullCopies?, private val key: PullKey, private val scope: CoroutineScope) {
    /** The pages read in a row from the first, of one head. */
    private val pages = ArrayList<String>()
    private val withheld = ArrayList<String>()
    private var head: String? = null

    /** One write after another, so that the last answer is the copy. */
    private val disk = Dispatchers.IO.limitedParallelism(1)

    suspend fun activity(): JsonObject? = copies?.let { c -> withContext(Dispatchers.IO) { c.activity.read(key) } }

    fun activityRead(json: JsonElement) {
        val c = copies ?: return
        val o = json as? JsonObject ?: return
        scope.launch(disk) { c.activity.write(key, o) }
    }

    /** A page came: [from] null is the first. Only pages of the same head that follow each other are kept together. */
    fun pageRead(from: String?, at: String?, json: JsonElement) {
        val c = copies ?: return
        if (from == null || at != head) {
            pages.clear()
            withheld.clear()
        }
        if (from != null && pages.isEmpty()) return
        head = at
        pages += json.words("patch")
        withheld += json.list("omittedFileStats").map { it.words("path") }
        val kept = Kept(at.orEmpty(), pages.toList(), json.text("nextCursor"), withheld.toList()).json()
        scope.launch(disk) { c.changes.write(key, kept) }
    }

    /** The pages kept, when none could be read. */
    suspend fun changes(): Kept? {
        val c = copies ?: return null
        val k = withContext(Dispatchers.IO) { c.changes.read(key) }?.let(Kept::of) ?: return null
        // Pages read later follow these.
        pages.clear()
        pages += k.pages
        withheld.clear()
        withheld += k.withheld
        head = k.head.ifEmpty { null }
        return k
    }

    class Kept(val head: String, val pages: List<String>, val next: String?, val withheld: List<String>) {
        fun json(): JsonObject = buildJsonObject {
            put("head", head)
            put("pages", JsonArray(pages.map(::JsonPrimitive)))
            next?.let { put("next", it) }
            put("withheld", JsonArray(withheld.map(::JsonPrimitive)))
        }

        companion object {
            fun of(json: JsonObject): Kept? {
                val pages = json.list("pages").mapNotNull { (it as? JsonPrimitive)?.content }
                if (pages.isEmpty()) return null
                return Kept(json.words("head"), pages, json.text("next"), json.list("withheld").mapNotNull { (it as? JsonPrimitive)?.content })
            }
        }
    }
}

/** The first page of a machine's list as it was narrowed ([payload]), kept on the device as T3 keeps it (`persistQuery`). */
internal class ListCopies(private val copies: PullCopies?) {
    private val disk = Dispatchers.IO.limitedParallelism(1)

    suspend fun read(environmentId: String, payload: JsonObject): List<PullRow>? {
        val c = copies ?: return null
        val json = withContext(Dispatchers.IO) { c.lists.read(nameOf(environmentId, payload)) } ?: return null
        return withContext(Dispatchers.Default) { json.list("entries").map { rowOf(environmentId, it) } }
    }

    fun write(scope: CoroutineScope, environmentId: String, payload: JsonObject, json: JsonElement) {
        val c = copies ?: return
        val o = json as? JsonObject ?: return
        // What the rows are made of; the cursors and errors are of that moment.
        scope.launch(disk) { c.lists.write(nameOf(environmentId, payload), JsonObject(o.filterKeys { it == "entries" })) }
    }

    private fun nameOf(environmentId: String, payload: JsonObject) = "$environmentId\n$payload"
}
