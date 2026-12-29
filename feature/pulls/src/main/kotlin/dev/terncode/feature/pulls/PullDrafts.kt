// Review drafts kept on the device, as T3 Code does at 2fe9f932 (MIT, see NOTICE): packages/client-runtime/src/
// pullRequestReviewDrafts.ts (pullRequestReviewKey, ReviewDraftDocument) and apps/mobile/src/features/pull-requests/
// usePullRequestReviewDraft.ts (one file of all drafts, written whole, empty ones left out).
package dev.terncode.feature.pulls

import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.diff.LineKind
import dev.terncode.diff.Patch
import dev.terncode.diff.PatchFile
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What was written for a review and not sent: its words, a comment, and comments at lines with the change they were at. */
class ReviewDraft(val summary: String = "", val comment: String = "", val comments: List<JsonObject> = emptyList()) {
    val isEmpty: Boolean get() = summary.isEmpty() && comment.isEmpty() && comments.isEmpty()
}

/** All drafts in one file, as T3's `pull-request-drafts/drafts.json`. Any thread. */
class PullDrafts(private val file: File) {
    /** The pull requests last read, beside the drafts. */
    val copies: PullCopies by lazy { PullCopies(File(file.parentFile ?: File("."), "copies")) }

    private var all: MutableMap<String, ReviewDraft>? = null

    /** Why the drafts could not be kept or read; null while they are. */
    @Volatile
    var trouble: String? = null
        private set

    @Synchronized
    fun read(key: PullKey): ReviewDraft = loaded()?.get(keyOf(key)) ?: ReviewDraft()

    /** False when it could not be written; it is kept while the app runs. */
    @Synchronized
    fun write(key: PullKey, draft: ReviewDraft): Boolean {
        val drafts = loaded() ?: return false
        if (draft.isEmpty) drafts.remove(keyOf(key)) else drafts[keyOf(key)] = draft
        return try {
            file.parentFile?.mkdirs()
            val next = File(file.path + ".new")
            next.writeText(document(drafts).toString())
            if (!next.renameTo(file)) {
                file.delete()
                if (!next.renameTo(file)) throw IOException("rename")
            }
            trouble = null
            true
        } catch (_: IOException) {
            trouble = "Drafts are kept in this session, but could not be saved on this device."
            false
        }
    }

    private fun loaded(): MutableMap<String, ReviewDraft>? {
        all?.let { return it }
        return try {
            val json = if (file.exists()) Json.parseToJsonElement(file.readText()) else null
            val drafts = LinkedHashMap<String, ReviewDraft>()
            // What is not understood is not nothing: a file of another shape is left alone, never written over.
            if (json != null && ((json as? JsonObject)?.get("drafts") as? JsonObject == null || json.int("version") != 1)) throw IOException("not the drafts")
            ((json as? JsonObject)?.get("drafts") as? JsonObject)?.forEach { (k, v) ->
                if (v !is JsonObject) throw IOException("not a draft")
                drafts[k] = ReviewDraft(v.words("summary"), v.words("comment"), v.list("comments").filterIsInstance<JsonObject>())
            }
            trouble = null
            drafts.also { all = it }
        } catch (_: Exception) {
            trouble = "Could not restore review drafts. Reopen this screen to retry."
            null
        }
    }

    companion object {
        /** `pullRequestReviewKey`. */
        fun keyOf(k: PullKey): String = buildJsonArray {
            add(JsonPrimitive(k.environmentId))
            add(JsonPrimitive(k.projectId))
            add(JsonPrimitive(k.host))
            add(JsonPrimitive(k.repository))
            add(JsonPrimitive(k.number))
        }.toString()

        private fun document(drafts: Map<String, ReviewDraft>) = buildJsonObject {
            put("version", 1)
            putJsonObject("drafts") {
                for ((k, d) in drafts) putJsonObject(k) {
                    put("summary", d.summary)
                    put("comment", d.comment)
                    put("comments", JsonArray(d.comments))
                }
            }
        }

        /** The host's review comment at a line (`PullRequestReviewCommentDraft`). */
        internal fun comment(f: PatchFile, d: LineDraft): JsonObject = buildJsonObject {
            put("path", f.path)
            f.oldPath?.takeIf { it != f.path }?.let { put("oldPath", it) }
            putJsonObject("position") { position(f, d.line) }
            d.from?.takeIf { it != d.line }?.let { putJsonObject("startPosition") { position(f, it) } }
            put("body", d.body)
        }

        /** As kept: with an id, the change it was written at, and the line's code. */
        internal fun kept(f: PatchFile, d: LineDraft, headSha: String): JsonObject = JsonObject(
            comment(f, d) + mapOf("id" to JsonPrimitive(UUID.randomUUID().toString()), "headSha" to JsonPrimitive(headSha), "code" to JsonPrimitive(f.text(d.line).removeSuffix("\r"))),
        )

        /** A kept comment at its line of [patch]; null where it has none there. */
        internal fun place(kept: JsonObject, patch: Patch): LineDraft? {
            val path = kept.text("path") ?: return null
            val file = patch.files.indexOfFirst { it.path == path }.takeIf { it >= 0 } ?: return null
            val f = patch.files[file]
            val line = lineOf(f, kept["position"] as? JsonObject) ?: return null
            val from = (kept["startPosition"] as? JsonObject)?.let { lineOf(f, it) ?: return null }
            return LineDraft(file, line, from, kept.words("body"), path)
        }

        private fun lineOf(f: PatchFile, p: JsonObject?): Int? {
            val kind = when (p?.text("kind")) {
                "added" -> LineKind.Added
                "deleted" -> LineKind.Removed
                "context" -> LineKind.Same
                else -> return null
            }
            val old = p.int("oldLine")
            val new = p.int("newLine")
            return (0 until f.size).firstOrNull { i ->
                f.kind(i) == kind && (kind == LineKind.Added || f.oldNumber(i) == old) && (kind == LineKind.Removed || f.newNumber(i) == new)
            }
        }

        private fun JsonObjectBuilder.position(f: PatchFile, line: Int) {
            when (f.kind(line)) {
                LineKind.Added -> {
                    put("kind", "added")
                    put("newLine", f.newNumber(line))
                }
                LineKind.Removed -> {
                    put("kind", "deleted")
                    put("oldLine", f.oldNumber(line))
                }
                LineKind.Same -> {
                    put("kind", "context")
                    put("oldLine", f.oldNumber(line))
                    put("newLine", f.newNumber(line))
                    put("side", "right")
                }
            }
        }
    }
}
