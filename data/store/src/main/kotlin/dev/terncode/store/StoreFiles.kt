package dev.terncode.store

import app.cash.sqldelight.db.SqlDriver

/**
 * Opens the two files of the store, both in WAL mode.
 *
 * The **user file** holds what cannot be had again: messages on their way, tokens, the list of machines. Every commit is
 * on the disk when it returns (`synchronous=FULL`), and it is never deleted by the store. The **cache file** holds what
 * the machines can send again: `synchronous=NORMAL` may lose its last commits to a power cut but never mixes them up.
 * A cache of another [CacheSchema.VERSION], or one that cannot be opened, is deleted and made anew.
 *
 * They are two files because SQLite has one writer per file: a message must not wait until a snapshot of a thousand
 * threads is written, and a damaged cache must not take a message with it.
 */
interface StoreFiles {
    fun openUser(): SqlDriver

    /** For the one thread that writes. */
    fun openCacheWriter(): SqlDriver

    /** For the one thread that reads. May be the writer's driver if that one reads while it writes. */
    fun openCacheReader(writer: SqlDriver): SqlDriver

    /** How much room the cache takes. */
    fun cacheBytes(): Long = 0
}

/** What the store could not do. The app goes on without the cache; nobody may be told a path or a value. */
fun interface StoreProblems {
    fun happened(what: String, error: Exception)
}
