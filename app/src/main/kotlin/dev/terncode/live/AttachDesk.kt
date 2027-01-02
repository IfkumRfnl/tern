package dev.terncode.live

import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.net.MachineUploads
import dev.terncode.net.Upload
import dev.terncode.net.Uploaded
import dev.terncode.sync.Cancellable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first

/** Something the user picked. [open] may be slow and may fail. [after]: it has been read, or never will be. [kept] hears its id once it is on the disk, or null when it was not taken. [isCancelled]: whoever picked it does not want it any more; asked on any thread, and quick. */
internal class Picked(val name: String, val mime: String, val after: () -> Unit = {}, val kept: (String?) -> Unit = {}, val isCancelled: () -> Boolean = { false }, val open: () -> InputStream)

/** Ready to go up: an image of a kind that T3 takes, or a file. */
internal class Prepared(val name: String, val mime: String, val isImage: Boolean)

/** More than T3 takes. */
internal class TooLarge : IOException()

/**
 * [work]: a few threads that may wait, of its own: a slow provider must not hold up the network. [prepare] writes what is to be
 * sent into the file; it throws when it cannot, and reads no more than [AttachDesk.MOST_FILE].
 */
internal class AttachPorts(
    val folder: File,
    val work: (() -> Unit) -> Boolean,
    val on: (environmentId: String, missing: () -> Unit, work: (Machine) -> Unit) -> Unit,
    val notice: (String) -> Unit,
    val prepare: (Picked, File) -> Prepared,
    val now: () -> Long = System::currentTimeMillis,
    /** A new thread's message that waits for its machine outside the outbox ([UnsentDesk]): its files are its own. */
    val launch: (messageId: String) -> LaunchState = { LaunchState.Absent },
    /** A machine that was taken off the phone: nothing is kept for its threads. */
    val isGone: (environmentId: String) -> Boolean = { false },
    val later: (millis: Long, work: () -> Unit) -> Unit = { _, _ -> },
    /** A message that waits in the outbox names a file that will never be on the machine. */
    val refused: (environmentId: String, messageId: String, name: String) -> Unit = { _, _, _ -> },
    /** A message takes a picture along, whose file is still there. One of [work]'s threads. */
    val taken: (environmentId: String, messageId: String, picture: Attachment, file: File) -> Unit = { _, _, _, _ -> },
)

/**
 * Files on their way to a message: copied to the phone's own storage when they are picked, put on the machine the message goes
 * to while the user writes, and gone from the phone when the outbox has nothing more to do with the message. What they are is
 * on the disk: a process that dies loses none. A message does not wait for them in its field: it takes them along, and goes out
 * when they are up (T3 apps/mobile/src/state/composer-attachment-uploads.ts at bd8b92385). An upload that fails is tried again
 * until it works; only what the machine refuses is the user's business.
 */
internal class AttachDesk(private val ports: AttachPorts) : MachineWatcher {
    /** One upload: whatever comes of one that is not the item's any more counts for nothing. */
    private class Job(val environmentId: String, val connection: Int) {
        var running: Cancellable? = null
    }

    /** What was picked for a field and is being read. [isOff]: that field was cleared meanwhile. */
    private class Copy(val draftKey: String) {
        var isOff = false
    }

    /** [isFromBefore]: a process before this one had it. */
    private class Item(val draftKey: String, val file: File?, var now: Attachment, val isFromBefore: Boolean = false) {
        /** The machine that has it, or the intended machine of a pending new-thread file. */
        var environmentId: String? = null
        var since = 0L

        /** The message that takes it along; it is in no field any more. */
        var message: String? = null

        /** The outbox has had that message. */
        var isStored = false

        /** Given to its message by a process before this one, and nobody has said yet whether that message is still there. */
        var isLeft = false
        var job: Job? = null

        /** Failed in a row, and whether the pause after the last one is not over yet. */
        var tries = 0
        var isResting = false
    }

    private val lock = Any()

    /** Held while the disk is read or written: before [lock], never after it. */
    private val files = Any()
    private val items = ArrayList<Item>()
    private val targets = HashMap<String, String>()

    /** How often each machine has come. */
    private val connections = HashMap<String, Int>()
    private val online = HashSet<String>()
    private val watchers = CopyOnWriteArrayList<() -> Unit>()
    private var isRead = false

    /** Fields that were discarded before the index was read: what it has for them goes when it is. */
    private val unread = HashSet<String>()

    /** The index is there and could not be read: this process neither writes one nor deletes a file. The next one reads it again. */
    private var isUnreadable = false

    /** The disk did not take the last change yet. */
    @Volatile
    private var isBehind = false
    private val copies = ArrayList<Copy>()
    private val index = AttachmentIndex(ports.folder, ports.notice)

    fun observe(changed: () -> Unit): AutoCloseable {
        watchers += changed
        return AutoCloseable { watchers -= changed }
    }

    private fun tell() = watchers.forEach { it() }

    // The disk

    /** Off the main thread, before the first use. Files that nobody knows go. */
    fun load() {
        val over: List<Item>
        synchronized(files) {
            if (isRead) return
            val all = index.load()
            isUnreadable = all == null
            val loaded = all.orEmpty().map { row ->
                Item(row.draftKey, row.now.path?.let(::File), row.now, isFromBefore = true).also {
                    it.environmentId = row.environmentId
                    it.since = row.since
                    it.message = row.message
                    it.isStored = row.isStored
                    it.isLeft = row.message != null
                }
            }
            over = synchronized(lock) {
                val (gone, here) = loaded.partition { it.message == null && it.draftKey in unread }
                // The screen can suggest a project before the disk has been read.
                if (here.any { it.draftKey == Drafts.NEW && it.message == null }) targets.remove(Drafts.NEW)
                items.addAll(0, here)
                isRead = true
                gone
            }
        }
        if (over.isNotEmpty()) left(over)
        tell()
        pumpAll()
    }

    private fun Item.row(): AttachmentRow {
        val destination = environmentId ?: if (draftKey == Drafts.NEW && message == null) targets[draftKey] else null
        return AttachmentRow(draftKey, now, destination, since, message, isStored)
    }

    /** True when it is on the disk, with [more]. Not on the main thread. */
    private fun save(more: Item? = null): Boolean = synchronized(files) {
        load()
        if (isUnreadable) return false
        val rows = synchronized(lock) {
            items.mapTo(ArrayList(items.size + 1)) { it.row() }.also { if (more != null) it += more.row() }
        }
        index.write(rows).also { isBehind = !it }
    }

    private enum class Kept { Yes, Unwanted, Unwritten, Full, ImagesTooLarge }

    /** Under [lock]. Another worker may have finished while this file was being read. */
    private fun room(item: Item): Kept {
        val field = items.filter { it.draftKey == item.draftKey && it.message == null }
        if (field.size >= MOST) return Kept.Full
        if (item.now.kind == AttachmentKind.Image) {
            val pictures = field.sumOf { if (it.now.kind == AttachmentKind.Image) it.now.size else 0L }
            if (pictures + item.now.size > MOST_IMAGES) return Kept.ImagesTooLarge
        }
        return Kept.Yes
    }

    /** [item] is in its field from now on, and nobody has seen it before it was on the disk. Whatever else is written waits meanwhile. */
    private fun keep(own: Copy, item: Item, isCancelled: () -> Boolean): Kept = synchronized(files) {
        synchronized(lock) {
            if (own.isOff || isCancelled()) return Kept.Unwanted
            val allowed = room(item)
            if (allowed != Kept.Yes) return allowed
        }
        if (!sync(checkNotNull(item.file)) || !save(item)) return Kept.Unwritten
        val kept = synchronized(lock) {
            // Taking another message back can put its files in this field during the write.
            if (isGoneField(own.draftKey) || own.isOff || isCancelled()) Kept.Unwanted
            else room(item).also { if (it == Kept.Yes) items += item }
        }
        if (kept != Kept.Yes) saveSoon(listOf(item))
        kept
    }

    /** What the index names is there, also when the phone goes off. */
    private fun sync(file: File): Boolean = try {
        RandomAccessFile(file, "rw").use { it.fd.sync() }
        true
    } catch (_: IOException) {
        false
    }

    /** What stands now is written soon; after that the files of [gone] go. */
    private fun saveSoon(gone: List<Item> = emptyList()) {
        ports.work { if (save()) for (i in gone) i.file?.delete() }
    }

    // The field

    /** What stands in the field of [draftKey]. Any thread. */
    operator fun get(draftKey: String): List<Attachment> {
        var isOld = false
        val all = synchronized(lock) {
            val mine = items.filter { it.draftKey == draftKey && it.message == null }
            for (i in mine) if (isOld(i)) {
                fresh(i)
                isOld = true
            }
            mine.map { it.now }
        }
        if (isOld) ports.work { pumpAll() }
        return all
    }

    /** The fields whose name begins with [prefix] and that hold something. */
    fun fields(prefix: String): List<String> = synchronized(lock) { items.filter { it.message == null && it.draftKey.startsWith(prefix) }.map { it.draftKey }.distinct() }

    /** What stands in the field goes, and nothing takes it along. */
    fun clear(draftKey: String) {
        val all = synchronized(lock) {
            stopCopies { it == draftKey }
            items.filter { it.draftKey == draftKey && it.message == null }
        }
        all.forEach { remove(it.now.id) }
    }

    /**
     * The user has thrown the draft of [draftKey] away: what stands in its field now goes, also what the index has and nobody has read yet.
     * What a message holds stays, and so does what comes into the field from here on. Returns at once.
     */
    fun discard(draftKey: String) {
        val gone = synchronized(lock) {
            stopCopies { it == draftKey }
            if (!isRead) unread += draftKey
            items.filter { it.draftKey == draftKey && it.message == null }.onEach(::stop).also { items -= it.toSet() }
        }
        left(gone)
        tell()
        pumpAll()
    }

    /** They are in no field any more: their files go, here and on the machines. */
    private fun left(gone: List<Item>) {
        saveSoon(gone)
        release(gone.mapNotNull { i -> i.now.remoteId?.let { id -> i.environmentId?.let { it to id } } })
    }

    /** Under the lock. */
    private fun stopCopies(isGone: (draftKey: String) -> Boolean) = copies.forEach { if (isGone(it.draftKey)) it.isOff = true }

    /** What stands in those fields now goes, also what a process before this one left. What is picked from here on stays. Returns at once. */
    fun sweep(prefix: String) {
        val here = synchronized(lock) {
            stopCopies { it.startsWith(prefix) }
            items.filter { it.draftKey.startsWith(prefix) }.toSet()
        }
        ports.work {
            load()
            synchronized(lock) { items.filter { it.message == null && it.draftKey.startsWith(prefix) && (it.isFromBefore || it in here) } }.forEach { remove(it.now.id) }
        }
    }

    /** The machine may have thrown it away by now. */
    private fun isOld(i: Item) = i.now.remoteId != null && i.environmentId != null && ports.now() - i.since !in 0..KEPT_THERE

    /** Where it is to be. */
    private fun place(i: Item): String? = if (i.message != null) i.environmentId else targets[i.draftKey]

    /** Which machines may be chosen automatically. Null allows any, an empty set requires a pick. */
    fun newFileTargets(): Set<String>? = synchronized(lock) {
        val target = targets[Drafts.NEW]
        var owner = target.takeIf { copies.any { !it.isOff && it.draftKey == Drafts.NEW } }
        for (item in items) if (item.draftKey == Drafts.NEW && item.message == null) {
            val there = item.environmentId ?: item.job?.environmentId ?: target
            if (there == null) {
                // Older versions did not record the machine until upload completed.
                if (item.isFromBefore) return emptySet()
            } else {
                if (owner != null && owner != there) return emptySet()
                owner = there
            }
        }
        owner?.let { setOf(it) }
    }

    /** The machine that the field's message goes to. Another one needs them anew. */
    fun target(draftKey: String, environmentId: String, picked: Boolean = false) {
        val left = ArrayList<Pair<String, String>>()
        var changed = false
        synchronized(lock) {
            if (targets[draftKey] == environmentId && !picked) return
            if (draftKey == Drafts.NEW && !picked && newFileTargets()?.contains(environmentId) == false) return
            targets[draftKey] = environmentId
            for (i in items) if (i.draftKey == draftKey && i.message == null) {
                val there = i.environmentId ?: i.job?.environmentId
                if (there == environmentId) continue
                if (there != null) {
                    i.now.remoteId?.let { left += there to it }
                    fresh(i)
                }
                if (draftKey == Drafts.NEW) {
                    i.environmentId = environmentId
                    changed = true
                }
            }
        }
        if (changed) saveSoon()
        release(left)
        pumpAll()
        tell()
    }

    /** Under the lock. A connection is not closed on the main thread. */
    private fun stop(i: Item) {
        val job = i.job ?: return
        i.job = null
        ports.work { synchronized(lock) { job.running }?.cancel() }
    }

    /** Not on a machine, and nothing under way. Under the lock. */
    private fun fresh(i: Item) {
        stop(i)
        i.tries = 0
        i.isResting = false
        if (i.draftKey != Drafts.NEW && i.message == null) i.environmentId = null
        i.now = i.now.copy(remoteId = null, uploading = false, progress = 0, problem = if (i.file == null) "Pick it again" else null)
    }

    /** Main thread, returns at once: what was picked is read on another. False: not all of it will be. */
    fun add(draftKey: String, picked: List<() -> Picked>): Boolean {
        val all = picked.map { Copy(draftKey) }
        synchronized(lock) { copies += all }
        for ((i, p) in picked.withIndex()) {
            val isBegun = ports.work {
                try {
                    copy(all[i], p)
                } finally {
                    synchronized(lock) { copies -= all[i] }
                }
            }
            if (isBegun) continue
            synchronized(lock) { copies -= all.drop(i).toSet() }
            return false
        }
        return true
    }

    private fun copy(own: Copy, read: () -> Picked) {
        val draftKey = own.draftKey
        load()
        val p = try {
            read()
        } catch (_: Exception) {
            return ports.notice("That could not be read")
        }
        if (p.isCancelled()) {
            p.after()
            return p.kept(null)
        }
        if (get(draftKey).size >= MOST) {
            p.after()
            p.kept(null)
            return ports.notice("$MOST files at most")
        }
        val id = UUID.randomUUID().toString()
        ports.folder.mkdirs()
        val file = File(ports.folder, id)
        var kept = Kept.Unwanted
        val trouble = try {
            val ready = ports.prepare(p, file)
            val size = file.length()
            val kind = if (ready.isImage) AttachmentKind.Image else AttachmentKind.File
            val most = if (ready.isImage) MOST_IMAGE else MOST_FILE
            when {
                size == 0L -> "${p.name} is empty"
                size > most -> "${p.name} is larger than ${most shr 20} MB"
                else -> {
                    val name = AttachNames.clean(ready.name, ready.mime)
                    val mime = ready.mime.takeIf { it.length in 1..MOST_MIME } ?: AttachNames.BYTES
                    kept = keep(own, Item(draftKey, file, Attachment(id, kind, name, mime = mime, size = size, path = file.path)), p.isCancelled)
                    when (kept) {
                        Kept.Unwritten -> "${p.name} could not be saved"
                        Kept.Full -> "$MOST files at most"
                        Kept.ImagesTooLarge -> "The pictures are larger than ${MOST_IMAGES shr 20} MB together"
                        Kept.Yes, Kept.Unwanted -> null
                    }
                }
            }
        } catch (_: TooLarge) {
            "${p.name} is larger than ${MOST_FILE shr 20} MB"
        } catch (_: Exception) {
            "${p.name} could not be read"
        } catch (_: OutOfMemoryError) {
            "${p.name} could not be read"
        } finally {
            p.after()
        }
        if (kept != Kept.Yes) {
            file.delete()
            val cancelled = p.isCancelled()
            p.kept(null)
            if (!cancelled) trouble?.let(ports.notice)
            return
        }
        // Its machine may have been forgotten while this was written: the file went with it.
        p.kept(id.takeUnless { isGoneField(draftKey) })
        tell()
        pumpAll()
    }

    fun remove(id: String) {
        val gone = synchronized(lock) {
            val i = items.firstOrNull { it.now.id == id && it.message == null } ?: return
            items -= i
            stop(i)
            i
        }
        saveSoon(listOf(gone))
        release(listOfNotNull(gone.now.remoteId?.let { id -> gone.environmentId?.let { it to id } }))
        tell()
        pumpAll()
    }

    fun retry(id: String) {
        synchronized(lock) {
            val i = items.firstOrNull { it.now.id == id } ?: return
            if (i.file != null) i.now = i.now.copy(problem = null)
            i.tries = 0
            i.isResting = false
        }
        pumpAll()
        tell()
    }

    /** The machines need not keep them. */
    private fun release(left: List<Pair<String, String>>) {
        for ((environment, list) in left.filterNot { it.second.startsWith(Payloads.ON_ITS_WAY) }.groupBy({ it.first }, { it.second })) ports.on(environment, {}) { machine -> list.forEach { machine.wires.uploads?.release(it) } }
    }

    // With a message

    /** Whether everything in the field is or can be on that machine. Any thread. */
    fun canGo(draftKey: String, environmentId: String): Boolean = get(draftKey).let { _ ->
        synchronized(lock) { items.filter { it.draftKey == draftKey && it.message == null }.all { i -> i.now.problem == null && (i.environmentId ?: i.job?.environmentId ?: environmentId) == environmentId } }
    }

    /** Whether the machine has everything that goes with the message. Any thread. */
    fun areUp(message: String): Boolean = synchronized(lock) { items.filter { it.message == message }.all { it.now.remoteId != null && !isOld(it) } }

    /** Until [areUp]. False: one of them will never be, or the message has gone. */
    suspend fun until(message: String): Boolean = callbackFlow {
        fun look() = synchronized(lock) { items.filter { it.message == message }.onEach { if (isOld(it)) fresh(it) } }.let { mine ->
            if (mine.isEmpty() || mine.any { it.now.problem != null }) trySend(false) else if (mine.all { it.now.remoteId != null }) trySend(true)
        }
        val watch = observe { look() }
        look()
        pumpAll()
        awaitClose { watch.close() }
    }.first()

    /**
     * The body of a message as it goes out: the machine's own names in the places of what was on its way when it was written.
     * Null: not all of them are there yet. Any thread.
     */
    fun ready(environmentId: String, message: String?, payload: String): String? {
        val names = LATE.findAll(payload).map { it.groupValues[1] }.toSet()
        if (names.isEmpty()) return payload
        var lost: String? = null
        var isOld = false
        val there = synchronized(lock) {
            if (!isRead) return null
            names.associateWith { id ->
                val i = items.firstOrNull { it.message == message && it.now.id == id }
                if (i == null) lost = "A file"
                else if (i.now.problem != null) lost = i.now.name
                else if (isOld(i)) {
                    fresh(i)
                    isOld = true
                }
                i?.now?.remoteId
            }
        }
        lost?.let { name -> if (message != null) ports.work { ports.refused(environmentId, message, name) } }
        if (isOld) ports.work { pumpAll() }
        if (there.values.any { it == null }) return null
        return LATE.replace(payload) { "\"id\":\"${there.getValue(it.groupValues[1])}\"" }
    }

    /**
     * The message has them now: those of [all] that are on the machine it goes to, and with [waits] also those that are still
     * on their way there. The others stay in the field.
     */
    fun take(draftKey: String, message: String, all: List<Attachment>, environmentId: String, waits: Boolean = false): List<Attachment> {
        if (all.isEmpty()) return all
        val taken = synchronized(lock) {
            fun isThere(i: Item) = i.environmentId == environmentId && i.now.remoteId != null && !isOld(i)
            val mine = items.filter { i -> i.draftKey == draftKey && i.message == null && all.any { it.id == i.now.id } && (isThere(i) || waits && i.file != null && i.now.problem == null) }
            if (waits) for (i in mine) {
                val picture = i.now.takeIf { it.kind == AttachmentKind.Image } ?: continue
                val file = i.file ?: continue
                ports.work { ports.taken(environmentId, message, picture, file) }
            }
            for (i in mine) {
                if (!isThere(i) && (i.now.remoteId != null || i.job?.environmentId.let { it != null && it != environmentId })) fresh(i)
                i.environmentId = environmentId
                i.message = message
                i.isStored = false
            }
            mine.map { it.now }
        }
        if (taken.size < all.size) ports.notice(if (all.size == 1) "The file did not go along" else "Not all files went along")
        tell()
        saveSoon()
        pumpAll()
        return taken
    }

    /** Until nothing goes up to the machine: what can wait does not take the line from a message. */
    suspend fun quiet(environmentId: String) = callbackFlow {
        fun look() = synchronized(lock) { items.none { it.job?.environmentId == environmentId } }
        val watching = observe { trySend(look()) }
        trySend(look())
        awaitClose { watching.close() }
    }.first { it }

    /** The phone's file of what it calls [id]. Any thread. */
    fun fileOf(id: String): File? = synchronized(lock) { items.firstOrNull { it.now.id == id }?.file }

    /** What goes with the message. Any thread. */
    fun of(message: String): List<Attachment> = synchronized(lock) { items.filter { it.message == message }.map { it.now } }

    /** The message is about to be stored: whose files these are is on the disk before that. False: it could not be written, and the message is not to go. Not on the main thread. */
    fun hold(message: String): Boolean = synchronized(lock) { items.none { it.message == message } } || save()

    /** The outbox has the message, and the files stay until it is done with it. Not on the main thread. */
    fun stored(message: String) {
        val mine = synchronized(lock) { items.filter { it.message == message }.onEach { it.isStored = true } }
        if (mine.isNotEmpty()) save()
    }

    /** The message is being taken back: its files do not go when the outbox lets go of it. */
    fun keep(message: String) = synchronized(lock) { items.filter { it.message == message }.forEach { it.isStored = false } }

    /** The message is done, or dropped. [left]: the machine need not keep them. */
    fun dropped(message: String, environmentId: String, left: List<Attachment> = emptyList()) {
        val gone = synchronized(lock) {
            items.filter { it.message == message }.onEach(::stop).also { items -= it.toSet() }
        }
        if (gone.isNotEmpty()) saveSoon(gone)
        release(left.mapNotNull { a -> a.remoteId?.let { environmentId to it } })
    }

    /** A message comes back into the field of [draftKey], with what it would have taken along. [isRefused]: what the machine has may be the reason. */
    fun give(message: String, draftKey: String, environmentId: String, all: List<Attachment>, isRefused: Boolean = false) {
        if (isGoneField(draftKey)) return dropped(message, environmentId)
        synchronized(lock) {
            val here = items.filter { it.message == message }.onEach(::stop)
            items -= here.toSet()
            val target = targets[draftKey]
            for (a in all) {
                val old = here.firstOrNull { it.now.id == a.id || a.remoteId != null && it.now.remoteId == a.remoteId }
                val item = Item(draftKey, old?.file, (old?.now ?: a).copy(uploading = false)).also {
                    it.environmentId = environmentId
                    it.since = old?.since ?: 0
                }
                items += item
                if (isRefused || isOld(item) || draftKey != Drafts.NEW && target != null && target != environmentId) fresh(item)
            }
        }
        saveSoon()
        tell()
        pumpAll()
    }

    /** What a process before this one had given to messages: the outbox, as it was read, and the queued launches say whether they have them. Sync thread, before anything is sent. */
    fun resolve(machine: Machine) {
        load()
        val there = machine.commandsByThread().values.flatten().mapNotNullTo(HashSet()) { it.command.messageId }
        val gone = synchronized(lock) {
            val held = items.filter { it.isLeft && it.message != null && it.environmentId == machine.id }
            val over = ArrayList<Item>()
            for (i in held) {
                val id = checkNotNull(i.message)
                if (id in there) i.isStored = true
                else when (ports.launch(id)) {
                    // A launch that waits goes again under the same ids, also one that may have arrived.
                    LaunchState.Queued -> i.isStored = false
                    LaunchState.Unreadable -> continue
                    LaunchState.Absent -> if (i.isStored) over += i else i.message = null
                }
                i.isLeft = false
            }
            items -= over.toSet()
            over
        }
        saveSoon(gone)
        tell()
        pumpAll()
    }

    /** A command is done and forgotten: so are the files of its message. Sync thread. */
    override fun command(machine: Machine, threadId: String, commandId: String) {
        if (machine.commandStatus(commandId) != null) return
        val held = synchronized(lock) { items.filter { it.isStored && !it.isLeft && it.environmentId == machine.id }.mapNotNullTo(HashSet()) { it.message } }
        if (held.isEmpty()) return
        val there = machine.commandsByThread().values.flatten().mapNotNullTo(HashSet()) { it.command.messageId }
        for (message in held - there) dropped(message, machine.id)
    }

    private fun isGoneField(draftKey: String) = '/' in draftKey && ports.isGone(draftKey.substringBefore('/'))

    /** The machine is taken off the phone. Off the main thread. */
    fun forget(environmentId: String) = synchronized(files) {
        load()
        val gone = synchronized(lock) {
            targets.keys.removeAll { it.startsWith("$environmentId/") }
            stopCopies { it.startsWith("$environmentId/") }
            items.filter { it.draftKey.startsWith("$environmentId/") || it.message != null && it.environmentId == environmentId }.onEach(::stop).also { items -= it.toSet() }
        }
        if (isUnreadable || gone.isNotEmpty() && !save()) {
            isUnreadable = true
            index.deferRemoval(environmentId)
        } else {
            gone.forEach { it.file?.delete() }
        }
    }

    // Uploads

    fun needsConnection(environment: String): Boolean = synchronized(lock) {
        items.any { it.job?.environmentId == environment || (isWaiting(it) && place(it) == environment) }
    }

    override fun status(machine: Machine) {
        synchronized(lock) {
            if (!machine.isOnline) {
                online -= machine.id
                return
            }
            if (!online.add(machine.id)) return
            if (isBehind) saveSoon()
            connections.merge(machine.id, 1, Int::plus)
            // What failed for the line's sake is tried again at once when the line is back.
            for (i in items) if (place(i) == machine.id) {
                i.tries = 0
                i.isResting = false
            }
        }
        pumpAll()
        tell()
    }

    /** Starts what can go up now, a few at a time. Any thread. */
    private fun pumpAll() {
        val wanted = synchronized(lock) { items.filter(::isWaiting).mapNotNullTo(LinkedHashSet(), ::place) }
        for (environment in wanted) ports.on(environment, {}) { machine ->
            val uploads = machine.wires.uploads
            if (uploads == null || !machine.isOnline) return@on
            var isStarted = false
            while (start(uploads, environment)) isStarted = true
            if (isStarted) tell()
        }
    }

    private fun isWaiting(i: Item) = !i.isLeft && !i.isResting && i.now.remoteId == null && i.now.problem == null && i.job == null && i.file != null &&
        (i.message != null || i.draftKey != Drafts.NEW || i.environmentId == null || i.environmentId == targets[i.draftKey])

    /** Sync thread. False: nothing to start. */
    private fun start(uploads: MachineUploads, environment: String): Boolean {
        val job: Job
        val item = synchronized(lock) {
            // One after the other on a line that lost one: several share it, and none gets there in time.
            val most = if (items.any { it.tries > 0 && place(it) == environment }) 1 else AT_ONCE
            if (items.count { it.job?.environmentId == environment } >= most) return false
            // What a message waits for goes first.
            val due = items.filter { place(it) == environment && isWaiting(it) }
            val next = due.firstOrNull { it.message != null } ?: due.firstOrNull() ?: return false
            if (next.file?.exists() != true) {
                next.now = next.now.copy(problem = "Pick it again")
                next.message?.let { m -> ports.work { ports.refused(environment, m, next.now.name) } }
                return true
            }
            job = Job(environment, connections[environment] ?: 0)
            next.job = job
            next.now = next.now.copy(uploading = true, progress = 0)
            next
        }
        val mine = item.now
        val running = uploads.upload(Upload(checkNotNull(item.file), mine.name, mine.mime, mine.kind == AttachmentKind.Image), { progress(item, job, it) }) { done(item, job, it) }
        val isOver = synchronized(lock) {
            job.running = running
            item.job !== job
        }
        // Taken back while it was being started, or answered at once: then this does nothing.
        if (isOver) running.cancel()
        return true
    }

    private fun progress(item: Item, job: Job, percent: Int) {
        synchronized(lock) {
            if (item.job !== job || percent - item.now.progress < STEP && percent < 100) return
            item.now = item.now.copy(progress = percent)
        }
        tell()
    }

    private fun done(item: Item, job: Job, answer: Uploaded) {
        var pause = 0L
        val isMine = synchronized(lock) {
            if (item.job !== job) return@synchronized false
            item.job = null
            if (answer == Uploaded.Failed) {
                // The line came back before this was known: it is tried over the new one at once, and says nothing about that.
                item.isResting = connections[job.environmentId] == job.connection || job.environmentId !in online
                item.tries = if (item.isResting) item.tries + 1 else 0
                pause = pauseAfter(item.tries)
            }
            item.now = when (answer) {
                is Uploaded.Done -> item.now.copy(uploading = false, remoteId = answer.attachmentId, progress = 100)
                is Uploaded.Refused -> item.now.copy(uploading = false, problem = answer.why)
                Uploaded.Failed -> item.now.copy(uploading = false)
            }
            if (answer is Uploaded.Done) {
                item.environmentId = job.environmentId
                item.since = ports.now()
                item.tries = 0
            }
            true
        }
        if (answer == Uploaded.Failed) rest(item, pause)
        if (!isMine) {
            if (answer is Uploaded.Done) release(listOf(job.environmentId to answer.attachmentId))
            return
        }
        saveSoon()
        tell()
        pumpAll()
        val message = synchronized(lock) { item.message } ?: return
        if (answer is Uploaded.Done) ports.on(job.environmentId, {}) { it.lookAgain() }
        else if (answer is Uploaded.Refused) ports.refused(job.environmentId, message, item.now.name)
    }

    private fun rest(item: Item, pause: Long) {
        val mine = synchronized(lock) { item.tries.takeIf { item.isResting } } ?: return
        ports.later(pause) {
            synchronized(lock) {
                if (item.tries != mine || !item.isResting) return@later
                item.isResting = false
            }
            pumpAll()
        }
    }

    companion object {
        /** T3's (`threadOutboxRetryDelayMs`, client-runtime state/threadOutbox.ts at bd8b92385), and longer after that: each try may cost the whole file. */
        private fun pauseAfter(tries: Int) = minOf(1_000L shl (tries - 1).coerceIn(0, 10), 60_000L)

        private val LATE = Regex("\"id\":\"${Payloads.ON_ITS_WAY}([0-9A-Za-z-]+)\"")

        /** T3's own limits (packages/contracts/src/chatAttachment.ts at 58a4e59). */
        const val MOST = 100
        private const val MOST_IMAGE = 10L shl 20
        private const val MOST_IMAGES = 80L shl 20
        const val MOST_FILE = 50L shl 20
        private const val MOST_MIME = 100
        private const val AT_ONCE = 3
        private const val STEP = 4

        /** T3 throws away what no message took for 24 hours (apps/server/src/attachmentStore.ts at 58a4e59). */
        private const val KEPT_THERE = 20L * 3_600_000
    }
}

/** No more than T3 takes: a provider can be endless. */
internal fun copyOf(picked: Picked, file: File, most: Long = AttachDesk.MOST_FILE) {
    picked.open().use { from ->
        file.outputStream().use { to ->
            val part = ByteArray(64 * 1024)
            var bytes = 0L
            while (true) {
                val n = from.read(part)
                if (n < 0) break
                bytes += n
                if (bytes > most) throw TooLarge()
                to.write(part, 0, n)
            }
        }
    }
}

/** No picture is made anything else. */
internal fun asIs(picked: Picked, file: File): Prepared {
    copyOf(picked, file)
    return Prepared(picked.name, picked.mime, picked.mime in IMAGES)
}

/** Of T3's kinds of image. */
internal val IMAGES = setOf("image/gif", "image/jpeg", "image/png", "image/webp")
