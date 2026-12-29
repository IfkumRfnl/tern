package dev.terncode.live

import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.GivenBack
import dev.terncode.feature.composer.model.Mention
import dev.terncode.feature.inbox.model.ThreadKey
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Where words were before they come back into the field. */
internal enum class WordsFrom {
    /** The outbox: a message that has certainly not arrived. */
    Outbox,

    /** The machine's queue: they come back when the machine has let go of the message, and not before. */
    Queue,

    /** Nowhere: the outbox could not take them. */
    Unsent,
}

/** The words of one message. [draftKey]: the field they go to. [isDoubtful]: they may have been delivered all the same; that is said when the field takes them. */
internal data class KeptWord(
    val messageId: String,
    val thread: ThreadKey,
    val draftKey: String,
    val draft: Draft,
    val from: WordsFrom,
    val isReady: Boolean = false,
    val isDoubtful: Boolean = false,
)

/**
 * Words on their way back into a field, one file each: they are on the disk before they are given up anywhere else, and
 * stay there until the field has them and its draft is written. Only [ready] ones are given out. Not on the main thread,
 * except [next]; the files are read at the first use. [isGone]: a machine that was taken off the phone; nothing is kept for it.
 */
internal class KeptWords(private val folder: File, private val isGone: (environmentId: String) -> Boolean = { false }) {
    private val words = LinkedHashMap<String, KeptWord>()

    /** Held while a file is changed with what is said about it; never while somebody is told. */
    private val files = Any()
    private val watchers = CopyOnWriteArrayList<() -> Unit>()
    private var isRead = false

    /** Those that a process before this one left, and those whose order ended without a word of the machine. */
    private val left = HashSet<String>()

    fun observe(changed: () -> Unit): AutoCloseable {
        watchers += changed
        return AutoCloseable { watchers -= changed }
    }

    /** Off the main thread. */
    fun load() {
        val changed = synchronized(words) {
            if (isRead) return
            isRead = true
            for (file in folder.listFiles().orEmpty().sortedBy { it.lastModified() }) {
                if (file.name.endsWith(".new")) continue
                val word = WholeFile(file).read(::read) ?: continue
                if (words.putIfAbsent(word.messageId, word) == null) left += word.messageId
            }
            words.isNotEmpty()
        }
        if (changed) tell()
    }

    private fun tell() = watchers.forEach { it() }

    /** True when it is on the disk, or need not be. Not in the place of words that are there already, when they are only [ifAbsent]. */
    fun put(word: KeptWord, ifAbsent: Boolean = false): Boolean {
        load()
        synchronized(files) {
            if (isGone(word.thread.environmentId)) return true
            if (ifAbsent && get(word.messageId) != null) return true
            if (!write(word)) return false
            synchronized(words) {
                words[word.messageId] = word
                left -= word.messageId
            }
        }
        return true
    }

    /** They may come back now. */
    fun ready(messageId: String, draftKey: String? = null, isDoubtful: Boolean = false) {
        load()
        synchronized(files) {
            val word = get(messageId) ?: return
            val next = word.copy(isReady = true, draftKey = draftKey ?: word.draftKey, isDoubtful = isDoubtful)
            synchronized(words) { words[messageId] = next }
            write(next)
        }
        tell()
    }

    /** [onlyFrom]: of words that came from somewhere else since, nothing is dropped. */
    fun drop(messageId: String, onlyFrom: WordsFrom? = null) {
        load()
        val gone = synchronized(files) {
            if (onlyFrom != null && get(messageId)?.from != onlyFrom) return
            val word = synchronized(words) { words.remove(messageId) } ?: return
            file(messageId).delete()
            word
        }
        if (gone.isReady) tell()
    }

    /** The machine is taken off the phone. What the new thread's field was given already is that field's, whatever machine it goes to. */
    fun forget(environmentId: String) {
        load()
        synchronized(files) {
            val gone = synchronized(words) {
                words.values.filter { it.thread.environmentId == environmentId && !(it.isReady && it.draftKey == Drafts.NEW) }.map { it.messageId }.onEach {
                    words -= it
                    left -= it
                }
            }
            for (id in gone) file(id).delete()
        }
        tell()
    }

    /** The order that was to bring them back has ended, and nobody knows with what effect. */
    fun leave(messageId: String) = synchronized(words) { if (messageId in words) left += messageId }

    operator fun get(messageId: String): KeptWord? = synchronized(words) { words[messageId] }

    /** What is undecided of a thread, or of the whole machine: see [left]. */
    fun leftOf(environmentId: String, threadId: String? = null): List<KeptWord> {
        load()
        return synchronized(words) { words.values.filter { it.messageId in left && !it.isReady && it.thread.environmentId == environmentId && (threadId == null || it.thread.threadId == threadId) } }
    }

    /** For the field of [draftKey]. Any thread; reads no file. */
    fun next(draftKey: String): GivenBack? = synchronized(words) { words.values.firstOrNull { it.isReady && it.draftKey == draftKey } }?.let { GivenBack(it.messageId, it.draft) }

    private fun file(messageId: String) = WholeFile(File(folder, hashOf(messageId)))

    private fun write(w: KeptWord): Boolean = file(w.messageId).write { data ->
        data.writeInt(VERSION)
        for (text in listOf(w.messageId, w.thread.environmentId, w.thread.threadId, w.draftKey, w.draft.text)) data.text(text)
        data.writeInt(w.draft.mentions.size)
        for (m in w.draft.mentions) {
            data.text(m.shown)
            data.text(m.wire)
        }
        data.writeInt(w.from.ordinal)
        data.writeBoolean(w.isReady)
        data.writeBoolean(w.isDoubtful)
    }

    private fun read(data: java.io.DataInputStream): KeptWord {
        val version = data.readInt()
        check(version in 1..VERSION)
        val id = data.text()
        val thread = ThreadKey(data.text(), data.text())
        val draftKey = data.text()
        val text = data.text()
        val mentions = List(data.readInt().also { check(it in 0..MOST) }) { Mention(data.text(), data.text()) }
        return KeptWord(id, thread, draftKey, Draft(text, mentions), WordsFrom.entries[data.readInt()], data.readBoolean(), version > 1 && data.readBoolean())
    }

    private companion object {
        const val VERSION = 2
        const val MOST = 10_000
    }
}
