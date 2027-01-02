package dev.terncode.live

/** Whether the new thread's draft starts a captain. It is kept with the draft, and comes back with the words of a launch that failed. Any thread. */
internal class CaptainDraft(private val file: WholeFile) {
    private class Kept(val isArmed: Boolean, val launched: List<String>)

    private var kept: Kept? = null

    val isArmed: Boolean @Synchronized get() = read().isArmed

    @Synchronized
    fun arm(on: Boolean) {
        if (read().isArmed != on) write(Kept(on, read().launched))
    }

    /** The draft left as [messageId] and [asCaptain]; the next one is an ordinary one. */
    @Synchronized
    fun left(messageId: String, asCaptain: Boolean) {
        if (asCaptain) write(Kept(false, (read().launched + messageId).takeLast(MOST))) else arm(false)
    }

    /** The words of [messageId] are in the field again. */
    @Synchronized
    fun back(messageId: String) {
        if (messageId in read().launched) write(Kept(true, read().launched - messageId))
    }

    private fun read(): Kept = kept ?: (file.read { data -> Kept(data.readBoolean(), List(data.readInt().also { check(it in 0..MOST) }) { data.text() }) } ?: Kept(false, emptyList())).also { kept = it }

    private fun write(next: Kept) {
        kept = next
        file.write { data ->
            data.writeBoolean(next.isArmed)
            data.writeInt(next.launched.size)
            next.launched.forEach { data.text(it) }
        }
    }

    private companion object {
        const val MOST = 50
    }
}
