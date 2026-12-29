// The files of a comparison that is too large for one answer, read as they are looked at, ported from T3 Code
// packages/client-runtime/src/state/review.ts (reviewFileGroupSize, the patch resolver) and
// apps/mobile/src/features/review/useReviewDiffData.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.diff.FileChange
import dev.terncode.diff.Missing
import dev.terncode.diff.Patch
import dev.terncode.diff.PatchFile
import dev.terncode.diff.PatchReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the machine says of one file of the comparison. */
internal class FileStat(val path: String, val previousPath: String?, val changeType: String?, val added: Int, val removed: Int, val fingerprint: String?) {
    val key: String get() = if (previousPath == null) path else "$path\u0000$previousPath"

    fun listed(): PatchFile {
        val change = when (changeType) {
            "new" -> FileChange.Added
            "deleted" -> FileChange.Deleted
            "rename-pure", "rename-changed" -> FileChange.Renamed
            else -> if (previousPath != null) FileChange.Renamed else FileChange.Modified
        }
        return PatchFile.listed(if (change == FileChange.Added) null else previousPath ?: path, if (change == FileChange.Deleted) null else path, change, added, removed)
    }

    fun json(kind: String): JsonObject = buildJsonObject {
        put("path", path)
        put("previousPath", previousPath)
        put("sourceKind", kind)
        changeType?.let { put("changeType", it) }
    }

    companion object {
        fun of(e: JsonElement) = FileStat(e.words("path"), e.text("previousPath"), e.text("changeType"), e.int("additions"), e.int("deletions"), e.text("fingerprint"))
    }
}

/**
 * [source]: the machine's answer for [kind], cut at its limit but with all files listed. Files that came whole are there at
 * once. [changed] gets the patch whenever more was read. Any thread; [scope] ends with the screen.
 */
internal class FilePatches(
    private val calls: MachineCalls, private val folder: String, private val kind: String, private val source: JsonElement?, before: FilePatches?, scope: CoroutineScope,
    private val changed: (Patch) -> Unit,
) {
    val stats: List<FileStat> = source.list("files").map(FileStat::of)
    private val files: Array<PatchFile>
    private val turns = Semaphore(READS)
    private val reads = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
    private val readsGroups = calls.config.value.at("environment", "capabilities").flag("reviewFileGroups")

    init {
        // The last file of a cut answer may miss lines; those before it are whole.
        val whole = PatchReader.read(source.words("diff")).files.dropLast(1).associateBy { it.path }
        // What was read of a comparison before this one is still right where the machine says the content is the same.
        val same = before?.kept().orEmpty()
        files = Array(stats.size) { i -> val s = stats[i]; whole[s.path]?.counted(s.added, s.removed, false) ?: s.fingerprint?.let { same[s.key to it] } ?: s.listed() }
    }

    @Synchronized
    fun patch(): Patch = Patch.listed(files.toList(), this)

    @Synchronized
    private fun kept(): Map<Pair<String, String>, PatchFile> = stats.indices.filter { files[it].missing == null }.mapNotNull { i -> stats[i].fingerprint?.let { (stats[i].key to it) to files[i] } }.toMap()

    /** [wanted] from the top on, of which the first [now] are looked at: the rest come along only when one question takes many. */
    fun near(wanted: List<Int>, now: Int) {
        val asked = synchronized(this) {
            val open = wanted.filter { it in files.indices && files[it].missing == Missing.NotRead }
            val first = wanted.take(now).filter { it in open }
            if (first.isEmpty()) return
            val more = if (readsGroups) open.dropWhile { it != first.first() }.let { it.take(groupSize(it.map(stats::get))) } else emptyList()
            (first + more).distinct().onEach { files[it] = files[it].missing(Missing.Reading) }
        }
        read(asked)
    }

    fun again(file: Int) {
        synchronized(this) {
            if (file !in files.indices || files[file].missing != Missing.Failed) return
            files[file] = files[file].missing(Missing.Reading)
        }
        changed(patch())
        read(listOf(file))
    }

    fun close() = reads.coroutineContext.job.cancel()

    private fun read(asked: List<Int>) {
        for (group in groups(asked.map { it to stats[it] }, readsGroups)) reads.launch { readGroup(group) }
    }

    private suspend fun readGroup(group: List<Int>) {
        var rest = group
        // What an answer leaves out goes into the next question, or alone once one gives none of them.
        while (rest.size > 1) {
            val answered = ask { put("files", JsonArray(rest.map { stats[it].json(kind) })) }
            val got = HashMap<Int, PatchFile>()
            for (i in rest) answered.firstOrNull { s -> s.list("files").any { FileStat.of(it).key == stats[i].key } }?.let { got[i] = read(i, it) }
            if (got.isEmpty()) break
            put(got)
            rest = rest.filter { it !in got }
        }
        for (i in rest) reads.launch {
            val one = ask { put("file", stats[i].json(kind)) }.firstOrNull { it.text("kind") == kind }
            put(mapOf(i to (one?.let { read(i, it) } ?: stats[i].listed().missing(Missing.Failed))))
        }
    }

    private suspend fun ask(what: JsonObjectBuilder.() -> Unit): List<JsonElement> = turns.withPermit {
        calls.ask("review.getDiffPreview", buildJsonObject {
            put("cwd", folder)
            put("sourceKind", kind)
            if (kind == "branch-range") {
                source.text("baseRef")?.let { put("baseRef", it) }
                source.text("mergeBase")?.let { put("mergeBase", it) }
            }
            what()
        }, MILLIS).value.list("sources")
    }

    private fun read(i: Int, answer: JsonElement): PatchFile {
        val s = stats[i]
        val all = PatchReader.read(answer.words("diff")).files
        val file = all.firstOrNull { it.path == s.path } ?: all.singleOrNull()
        val isCut = answer.flag("truncated")
        // Nothing to show line by line, such as a mode alone: an empty file that is read.
        if (file == null) return if (isCut) stats[i].listed().missing(Missing.Failed) else s.listed().missing(null)
        return file.counted(s.added, s.removed, isCut)
    }

    private fun put(got: Map<Int, PatchFile>) {
        synchronized(this) { for ((i, f) in got) files[i] = f }
        changed(patch())
    }

    companion object {
        private const val READS = 4
        private const val MILLIS = 60_000L
        private const val GROUP = 32

        /** An answer comes in one piece, so its first file waits for all of it: this many changed lines keep that short. */
        private const val GROUP_LINES = 3_000

        /** How many of these, from the first on, one question takes. A long file gets its own. */
        fun groupSize(files: List<FileStat>): Int {
            var lines = 0
            files.forEachIndexed { i, f ->
                lines += f.added + f.removed
                if (i == GROUP || i > 0 && lines > GROUP_LINES) return i
            }
            return files.size
        }

        /** Questions for [files]; one that moved can take git much longer, so the others do not wait for it. */
        fun groups(files: List<Pair<Int, FileStat>>, together: Boolean): List<List<Int>> = files.groupBy { it.second.previousPath != null }.values.flatMap { same ->
            val out = ArrayList<List<Int>>()
            var rest = same
            while (rest.isNotEmpty()) {
                val n = if (together) groupSize(rest.map { it.second }) else 1
                out += rest.take(n).map { it.first }
                rest = rest.drop(n)
            }
            out
        }

        /** The listing of an answer that was cut, or null when the diff came whole or the machine lists nothing. */
        fun needed(source: JsonElement?): Boolean = source.flag("truncated") && source.list("files").isNotEmpty()
    }
}
