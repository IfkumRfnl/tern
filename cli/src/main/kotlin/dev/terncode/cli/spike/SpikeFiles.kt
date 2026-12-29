package dev.terncode.cli.spike

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView

/** What one spike keeps under `%LOCALAPPDATA%\TernCode\spike`. The other spike's files are never touched. */
object SpikeFiles {
    /** The key goes first: without it the rest cannot be read. */
    private fun names(spike: String) = listOf("$spike.key", "$spike.bin", "$spike.tmp", "$spike.state.json", "$spike.state.tmp", "$spike.crash.log", "$spike.crash-replay.log")

    /** Returns the files that could not be removed. */
    fun destroy(home: Path, spike: String): List<Path> = names(spike).map(home::resolve).filter { runCatching { Files.deleteIfExists(it) }.isFailure }

    /** The old content or the new one, never a part of either, also when the power goes out. */
    fun replace(file: Path, temp: Path, bytes: ByteArray, private: Boolean = false) {
        Files.createDirectories(file.parent)
        if (private) onlyThisUser(file.parent)
        Files.deleteIfExists(temp)
        Files.createFile(temp)
        if (private) onlyThisUser(temp)
        FileChannel.open(temp, WRITE).use { channel ->
            val data = ByteBuffer.wrap(bytes)
            while (data.hasRemaining()) channel.write(data)
            channel.force(true)
        }
        move(temp, file)
    }

    /** A virus scanner may hold a fresh file for a moment. */
    private fun move(temp: Path, file: Path) {
        repeat(MOVE_TRIES - 1) {
            try {
                Files.move(temp, file, REPLACE_EXISTING, ATOMIC_MOVE)
                return
            } catch (_: IOException) {
                Thread.sleep(50)
            }
        }
        Files.move(temp, file, REPLACE_EXISTING, ATOMIC_MOVE)
    }

    /** Replaces the whole access list by one entry: this user, everything. */
    fun onlyThisUser(path: Path) {
        val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java) ?: return
        val me = path.fileSystem.userPrincipalLookupService.lookupPrincipalByName(System.getProperty("user.name"))
        val builder = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(me).setPermissions(AclEntryPermission.entries.toSet())
        view.acl = listOf(builder.build())
    }

    private const val MOVE_TRIES = 4
}

/** One window per spike. Held while it runs, also while it waits; given back by the system if the process dies. */
class SpikeLock private constructor(private val file: Path, private val channel: FileChannel, private val lock: FileLock) : AutoCloseable {
    override fun close() {
        // Deleted while it is still held, so nobody can be between opening and locking it.
        runCatching { Files.deleteIfExists(file) }
        runCatching { lock.release() }
        channel.close()
    }

    companion object {
        /** Null when another window has it. */
        fun take(home: Path, spike: String): SpikeLock? {
            Files.createDirectories(home)
            val file = home.resolve("$spike.lock")
            val channel = FileChannel.open(file, CREATE, WRITE)
            val lock = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
            if (lock == null) channel.close()
            return lock?.let { SpikeLock(file, channel, it) }
        }
    }
}
