package dev.terncode.feature.pulls

import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.diff.Patch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** Words written and not sent, by what they are for. [changed] hears of each change. */
class Unsent(private val changed: (String) -> Unit = {}) {
    private val all = HashMap<String, String>()

    operator fun get(what: String): String? = all[what]

    operator fun set(what: String, words: String) {
        all[what] = words
        changed(what)
    }

    fun remove(what: String) {
        if (all.remove(what) != null) changed(what)
    }

    /** The [words] of [what] were taken; what was written since stays. */
    fun taken(what: String, words: String) {
        if (all[what]?.trim() == words) remove(what)
    }
}

/** A pull request's review draft on the device: read once, written a moment after the last change, as T3 does. */
internal class DraftKeeper(private val store: PullDrafts?, private val key: PullKey, private val scope: CoroutineScope, private val tell: (String) -> Unit) {
    /** Kept comments at lines that have no place until their lines are read. */
    private var stored: List<JsonObject> = emptyList()
    private var keeping: Job? = null

    fun restore(then: (ReviewDraft) -> Unit) {
        val store = store ?: return
        scope.launch {
            val d = withContext(Dispatchers.IO) { store.read(key) }
            store.trouble?.let(tell)
            stored = d.comments
            then(d)
        }
    }

    /**
     * Kept comments of the change [at] into [drafts] at their lines of [p]; gives the words of those that have no line,
     * which were of another change. While [more] pages are to come, one whose file is not here yet waits.
     */
    fun place(p: Patch, at: String, more: Boolean, drafts: MutableList<LineDraft>): List<String> {
        if (stored.isEmpty()) return emptyList()
        val (here, old) = stored.partition { it.text("headSha") == at }
        val placed = here.associateWith { PullDrafts.place(it, p) }
        drafts += placed.values.filterNotNull().filter { d -> drafts.none { it.file == d.file && it.line == d.line } }
        val waiting = here.filter { placed[it] == null }
        stored = if (more) waiting else emptyList()
        return (old + if (more) emptyList() else waiting).map { it.words("body") }
    }

    fun draft(p: Patch?, headSha: String, unsent: Unsent, drafts: List<LineDraft>): ReviewDraft {
        val lines = if (p == null) emptyList() else drafts.filter { it.file < p.files.size }.map { PullDrafts.kept(p.files[it.file], it, headSha) }
        return ReviewDraft(unsent["review"].orEmpty(), unsent["comment"].orEmpty(), lines + stored)
    }

    fun keep(current: () -> ReviewDraft) {
        val store = store ?: return
        keeping?.cancel()
        keeping = scope.launch {
            delay(SETTLE)
            val draft = current()
            if (!withContext(Dispatchers.IO) { store.write(key, draft) }) store.trouble?.let(tell)
        }
    }

    /** What waits to be written is written, also when the page has closed. */
    fun flush(current: () -> ReviewDraft) {
        val store = store ?: return
        if (keeping?.isActive != true) return
        keeping?.cancel()
        val draft = current()
        CoroutineScope(Dispatchers.IO).launch { store.write(key, draft) }
    }

    private companion object {
        const val SETTLE = 200L
    }
}
