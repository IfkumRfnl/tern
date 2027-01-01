package dev.terncode.feature.pulls

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The last detail read of each pull request, kept on the device so that the page has something to show at once and while the
 * machine is away, as T3's page keeps its last answer ("repo · Offline"). The newest [keep] are kept; an answer longer than
 * [most] characters is not. [activity], [changes] and [lists] keep T3's other saved answers (`persistQuery`) the same way.
 * Not on the main thread.
 */
class PullCopies(private val dir: File, private val keep: Int = KEEP, private val most: Int = Int.MAX_VALUE) {
    /** What is said about each pull request. */
    val activity: PullCopies by lazy { PullCopies(File(dir, "activity")) }

    /** The pages of each pull request's changes that were read, as one answer. */
    val changes: PullCopies by lazy { PullCopies(File(dir, "changes"), CHANGES, CHANGE_CHARS) }

    /** The first page of each machine's list, by what it was narrowed to. */
    val lists: PullCopies by lazy { PullCopies(File(dir, "lists"), LISTS, LIST_CHARS) }

    /** The same of issues. */
    val issues: PullCopies by lazy { PullCopies(File(dir, "issues"), LISTS, LIST_CHARS) }

    fun read(key: PullKey): JsonObject? = read(nameOf(key))

    fun write(key: PullKey, detail: JsonObject) = write(nameOf(key), detail)

    @Synchronized
    fun read(name: String): JsonObject? = try {
        fileOf(name).takeIf { it.isFile }?.readText()?.let { Json.parseToJsonElement(it).jsonObject }
    } catch (_: Exception) {
        // A copy that cannot be read is no copy; the host is asked as without one.
        null
    }

    @Synchronized
    fun write(name: String, json: JsonObject) {
        try {
            val text = json.toString()
            if (text.length > most) return
            dir.mkdirs()
            val file = fileOf(name)
            val next = File(file.path + ".new")
            next.writeText(text)
            if (!next.renameTo(file)) {
                file.delete()
                if (!next.renameTo(file)) throw IOException("rename")
            }
            // Each date is read once: another object for the same folder may write meanwhile, and a sort throws when dates change under it.
            val dated = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().map { it to it.lastModified() }
            dated.sortedByDescending { it.second }.drop(keep).forEach { it.first.delete() }
        } catch (_: IOException) {
            // Only a copy: the page works without it.
        }
    }

    /** Bytes on the device, these and the other answers'. */
    fun bytes(): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** All copies go; drafts are not copies and stay. */
    @Synchronized
    fun clear() {
        dir.deleteRecursively()
    }

    private fun fileOf(name: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(name.toByteArray())
        return File(dir, digest.joinToString("") { "%02x".format(it) }.take(32) + ".json")
    }

    companion object {
        const val KEEP = 40
        const val CHANGES = 12
        const val LISTS = 24

        /** About a megabyte each on disk; a longer answer keeps the pages that fit. */
        const val CHANGE_CHARS = 1_000_000
        const val LIST_CHARS = 1_000_000

        fun nameOf(key: PullKey) = "${key.environmentId}\n${key.everywhere}"
    }
}
