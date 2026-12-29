package dev.terncode.live

import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.Mention
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** A file that is replaced whole, or not at all. What cannot be read is as if it were not there. */
internal class WholeFile(private val file: File) {
    fun <T> read(read: (DataInputStream) -> T): T? = try {
        DataInputStream(file.inputStream().buffered()).use(read)
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    /** True when it is there. */
    fun write(write: (DataOutputStream) -> Unit): Boolean {
        file.parentFile?.mkdirs()
        val next = File(file.path + ".new")
        return try {
            next.outputStream().use { out ->
                val data = DataOutputStream(out.buffered())
                write(data)
                data.flush()
                out.fd.sync()
            }
            // Both paths are in the same directory. A failed replacement must never unlink the last good copy.
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: IOException) {
            next.delete()
            false
        }
    }

    fun delete() {
        file.delete()
    }
}

/** A long text, which [DataOutputStream.writeUTF] does not take. */
internal fun DataOutputStream.text(text: String) {
    val bytes = text.toByteArray()
    writeInt(bytes.size)
    write(bytes)
}

internal fun DataInputStream.text(): String {
    val size = readInt()
    require(size in 0..MOST_TEXT) { "not a text" }
    return String(ByteArray(size).also(::readFully))
}

private const val MOST_TEXT = 16 * 1024 * 1024

internal fun hashOf(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

/**
 * Drafts, one file per thread. All are read once, while the app starts; from then on memory answers. A draft that was
 * sent is dropped from the disk only after the outbox has the message: until then a process that dies gives it back.
 * [isGone]: a machine that was taken off the phone, for whose threads nothing is written any more.
 */
class Drafts(private val folder: File, private val isGone: (environmentId: String) -> Boolean = { false }) {
    private val memory = ConcurrentHashMap<String, Draft>()
    private val writer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "tern-drafts").apply { isDaemon = true } }
    private val clearing = ConcurrentHashMap<String, ScheduledFuture<*>>()

    /** Who has handed a draft over and does not know yet whether the outbox has it: while there is one, the file stays. Of the writer. */
    private val holds = HashMap<String, HashSet<Long>>()

    /** What is on the disk. Of the writer. */
    private val written = HashMap<String, Draft>()
    private val tokens = AtomicLong()

    /** Off the main thread. */
    fun load() {
        for (file in folder.listFiles().orEmpty()) {
            if (file.name.endsWith(".new")) continue
            WholeFile(file).read { data ->
                check(data.readInt() == VERSION)
                val key = data.text()
                val text = data.text()
                key to Draft(text, List(data.readInt().also { check(it in 0..MOST) }) { Mention(data.text(), data.text()) })
            }?.let { memory.putIfAbsent(it.first, it.second) }
        }
    }

    operator fun get(key: String): Draft = memory[key] ?: Draft()

    /** What was begun and is not to be there any more. */
    fun forget(prefix: String) {
        for (key in memory.keys.filter { it.startsWith(prefix) }) {
            memory.remove(key)
            clearing.remove(key)?.cancel(false)
            writer.execute { file(key).delete() }
        }
        // Also what was handed over and never a draft in memory.
        writer.execute {
            holds.keys.removeAll { it.startsWith(prefix) }
            for (key in written.keys.filter { it.startsWith(prefix) }) {
                file(key).delete()
                written -= key
            }
        }
    }

    private fun isGoneKey(key: String) = '/' in key && isGone(key.substringBefore('/'))

    /** Told after a draft was saved (UnsentDesk). Any thread. */
    @Volatile
    var changed: () -> Unit = {}

    /** Any thread; returns at once. An emptied draft goes from the disk a little later: it may just be on its way. */
    fun save(key: String, draft: Draft) {
        if (isGoneKey(key)) return
        val before = memory.put(key, draft)
        if (before == draft) return
        if (key == NEW) changed()
        clearing.remove(key)?.cancel(false)
        if (draft.text.isBlank()) clearing[key] = writer.schedule({ drop(key) }, CLEAR_MILLIS, TimeUnit.MILLISECONDS) else writer.execute { write(key, draft) }
    }

    private val discards = CopyOnWriteArrayList<(key: String) -> Unit>()

    /** Told when the user throws a draft away, on that thread: whoever shows it has a copy of the words. */
    fun onDiscard(told: (key: String) -> Unit): AutoCloseable {
        discards += told
        return AutoCloseable { discards -= told }
    }

    /** The user has thrown it away: it leaves the disk now, not a little later. What was handed over stays until the outbox has it. */
    fun discard(key: String) {
        clearing.remove(key)?.cancel(false)
        memory[key] = Draft()
        if (key == NEW) changed()
        writer.execute { drop(key) }
        discards.forEach { it(key) }
    }

    /** [words] have been handed over, and are not to go before the outbox has them: also if they were typed and sent so fast that they were no draft yet. */
    fun hold(key: String, words: Draft): Long {
        clearing.remove(key)?.cancel(false)
        val token = tokens.incrementAndGet()
        writer.execute {
            holds.getOrPut(key) { HashSet() } += token
            if (memory[key]?.text.isNullOrBlank() && written[key] != words) put(key, words)
        }
        return token
    }

    /** The outbox has what was handed over with [token]. What was written since stays, and so does what somebody else holds. */
    fun sent(key: String, token: Long) = writer.execute {
        holds[key]?.let {
            it -= token
            if (it.isEmpty()) holds -= key
        }
        drop(key)
    }

    private fun drop(key: String) {
        clearing.remove(key)
        if (!memory[key]?.text.isNullOrBlank() || key in holds) return
        file(key).delete()
        written -= key
    }

    /** [then] once everything that was asked for before is on the disk. Any thread; returns at once. */
    fun afterwards(then: () -> Unit) = writer.execute(then)

    private fun file(key: String) = WholeFile(File(folder, hashOf(key)))

    private fun write(key: String, draft: Draft) {
        if (memory[key] == draft) put(key, draft)
    }

    private fun put(key: String, draft: Draft) {
        if (isGoneKey(key)) return
        val isThere = file(key).write { data ->
            data.writeInt(VERSION)
            data.text(key)
            data.text(draft.text)
            data.writeInt(draft.mentions.size)
            for (m in draft.mentions) {
                data.text(m.shown)
                data.text(m.wire)
            }
        }
        if (isThere) written[key] = draft
    }

    /** [then] when what [key] holds is on the disk; not at all if it cannot be written. Any thread; returns at once. */
    fun whenWritten(key: String, tries: Int = 5, then: () -> Unit) {
        writer.execute {
            val now = memory[key]
            if (now == null || now.text.isBlank() || written[key] == now) then()
            else if (tries > 0) writer.schedule({ whenWritten(key, tries - 1, then) }, CLEAR_MILLIS, TimeUnit.MILLISECONDS)
        }
    }

    /** Returns when everything asked for before is on the disk. */
    fun flush() {
        writer.submit { }.get()
    }

    companion object {
        private const val VERSION = 1
        private const val MOST = 10_000
        private const val CLEAR_MILLIS = 1_000L

        fun key(environmentId: String, threadId: String) = "$environmentId/$threadId"

        /** The draft of the new thread. */
        const val NEW = "new"
    }
}

/** Until when services asked not to be contacted: also after a restart. [map] is read and changed by its owner only. */
internal class Holds(private val file: WholeFile) {
    val map: MutableMap<String, Long> = HashMap<String, Long>().also { m ->
        file.read { data -> repeat(data.readInt().coerceIn(0, MOST)) { m[data.text()] = data.readLong() } }
    }

    fun write() {
        file.write { data ->
            data.writeInt(map.size)
            for ((name, until) in map) {
                data.text(name)
                data.writeLong(until)
            }
        }
    }

    private companion object {
        const val MOST = 100
    }
}

/** A machine as the first frame shows it, before the user file is opened. */
data class KnownMachine(val id: String, val name: String, val tint: Int, val shown: Boolean = true)

/** `start`: what the first frame needs besides the rows of the cache. */
internal class StartFile(folder: File) {
    private val file = WholeFile(File(folder, "start"))

    fun read(): List<KnownMachine> = file.read { data ->
        check(data.readInt() == VERSION)
        List(data.readInt().also { check(it in 0..MOST) }) { KnownMachine(data.text(), data.text(), data.readInt(), data.readBoolean()) }
    }.orEmpty()

    fun write(machines: List<KnownMachine>) = file.write { data ->
        data.writeInt(VERSION)
        data.writeInt(machines.size)
        for (m in machines) {
            data.text(m.id)
            data.text(m.name)
            data.writeInt(m.tint)
            data.writeBoolean(m.shown)
        }
    }

    private companion object {
        const val VERSION = 1
        const val MOST = 1_000
    }
}
