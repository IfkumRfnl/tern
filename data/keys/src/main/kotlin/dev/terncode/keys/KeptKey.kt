package dev.terncode.keys

/** Where keys are kept. Every call may fail; a failure is not "there is none". */
interface KeyShelf<K : Any> {
    /** Null only when there is none. */
    fun find(): K?

    /** Replaces the one there is. */
    fun make(): K

    fun delete()
}

/** How often a key that was made was not there: in how many starts of the process, and since when. */
data class Missed(val starts: Int, val since: Long)

/** Whether a key was made once. Kept apart from the keys, so that a Keystore that answers wrongly is not believed at once. */
interface MadeMark {
    val isThere: Boolean

    /** Null: it was there when it was last asked for. Kept over starts. */
    var missed: Missed?

    fun put()

    fun remove()
}

/** A key that was made is not there, says the Keystore. It can come back (one that restarts), so nothing is replaced yet. */
class KeyMissing : RuntimeException("a key is missing", null, false, false)

/**
 * A key that is made once. The Keystore has been seen to answer "there is none" when it was only busy, and making a new
 * one ends every pairing of the phone. How often it is asked says nothing: one busy second is many uses. So a key that was
 * made before is given up when it was missing in three starts of the process, or for ten minutes, and never there in
 * between. A failure never replaces anything; for a key that fails for good there is [reset], which the user asks for.
 * Blocking; any thread but the main one. [now] is the time of day.
 */
class KeptKey<K : Any>(private val shelf: KeyShelf<K>, private val mark: MadeMark, private val now: () -> Long = System::currentTimeMillis) {
    private var known: K? = null
    private var isCounted = false

    @Synchronized
    fun get(): K {
        known?.let { return it }
        val found = shelf.find()
        if (found == null && mark.isThere && !isGivenUp()) throw KeyMissing()
        val key = found ?: shelf.make()
        if (!mark.isThere) mark.put()
        if (mark.missed != null) mark.missed = null
        known = key
        return key
    }

    private fun isGivenUp(): Boolean {
        val at = now()
        val before = mark.missed
        // A clock that was set back starts the ten minutes again.
        val since = before?.since?.takeIf { it <= at } ?: at
        val next = Missed((before?.starts ?: 0) + if (isCounted) 0 else 1, since)
        isCounted = true
        if (next != before) mark.missed = next
        return next.starts >= STARTS || at - since >= MILLIS
    }

    /** The user wants a new one: whatever is wrong with this one is over. */
    @Synchronized
    fun reset() {
        shelf.delete()
        mark.remove()
        mark.missed = null
        known = null
        isCounted = false
    }

    private companion object {
        const val STARTS = 3
        const val MILLIS = 600_000L
    }
}
