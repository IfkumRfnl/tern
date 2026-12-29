package dev.terncode.feature.thread.view

/** What becomes of a reply that is read aloud. */
enum class SpokenStep { Quiet, Preparing, Reading, Paused }

/** The reply that is read: its message and the words that are read of it. */
data class SpokenText(val messageId: String, val text: String)

/** Reads the replies of this thread. What it says is read in a composition or a snapshot. */
interface ReadsAloud {
    /** The user chose who reads; else the replies have no button for it. */
    val isOffered: Boolean
    fun stepOf(messageId: String): SpokenStep

    /** Null while nothing of this thread is read, or its words are not known yet. */
    val reading: SpokenText? get() = null

    /** The place in [SpokenText.text] that is heard now; an empty one where the word is not known. */
    val word: IntRange? get() = null

    /** Reads it, or ends that, or goes on with what was paused. */
    fun press(messageId: String, markdown: String)

    /** Reads it from the place in its spoken text that [from] finds; not called on the main thread. */
    fun readFrom(messageId: String, markdown: String, from: (String) -> Int?) = Unit

    /** What is read goes on from the word at [at] of its text. */
    fun seek(messageId: String, at: Int) = Unit
}
