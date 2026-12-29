package dev.terncode.testing

import dev.terncode.testing.outbox.OutboxStore
import dev.terncode.testing.outbox.RowKey
import dev.terncode.testing.outbox.RowUnreadable
import dev.terncode.testing.outbox.StoredCommand
import dev.terncode.testing.store.KeyTrouble
import dev.terncode.testing.store.OutboxFileFactory
import dev.terncode.testing.store.OutboxFileUnderTest
import dev.terncode.testing.store.OutboxRowsSuite
import dev.terncode.testing.store.SecureDeleteSuite
import dev.terncode.testing.store.UserFileFactory
import dev.terncode.testing.store.UserFileUnderTest
import dev.terncode.testing.store.VaultFactory
import dev.terncode.testing.store.VaultRead
import dev.terncode.testing.store.VaultSuite
import dev.terncode.testing.store.VaultUnderTest
import java.io.File
import org.junit.jupiter.api.Test

private var vaults = VaultFactory { error("no vault") }
private var userFiles = UserFileFactory { error("no file") }
private var outboxFiles = OutboxFileFactory { error("no file") }

/** The suites for data/store against small toys that are right and toys that are wrong. */
class StoreSelfTest {
    internal class Vaults : VaultSuite({ vaults.open() })

    internal class Deletes : SecureDeleteSuite({ userFiles.open(it) })

    internal class Rows : OutboxRowsSuite({ outboxFiles.create() })

    @Test
    fun vaults() = checkToys(Vaults::class, "011.11", ToyVault.Fault.entries) { fault -> vaults = VaultFactory { ToyVault(fault) } }

    @Test
    fun `secure delete`() = checkToys(Deletes::class, "011.10", ToyUserFile.Fault.entries) { fault -> userFiles = UserFileFactory { ToyUserFile(it, fault) } }

    @Test
    fun `rows one by one`() = checkToys(Rows::class, "011.4", ToyOutboxFile.Fault.entries) { fault -> outboxFiles = OutboxFileFactory { ToyOutboxFile(fault) } }
}

internal class ToyVault(private val fault: Fault?) : VaultUnderTest {
    enum class Fault { AnyTroubleIsNothing, InvalidatedIsTrouble, DamagedIsTrouble, DeletesOnTrouble, NeverTriesAgain, LockedIsNothing, PutDeletesFirst, PutSaysYes, GivesUpAfterFive, KeyFirst }

    private class Sealed(val secret: String, val key: Int, var isDamaged: Boolean = false)

    private val stored = HashMap<String, Sealed>()
    private var key = 1
    private var uses = 0
    private var failures = 0
    override var trouble: (use: Int) -> KeyTrouble = { KeyTrouble.None }
        set(value) { field = value; uses = 0 }

    private fun key(): KeyTrouble {
        if (fault == Fault.NeverTriesAgain && failures > 0) return KeyTrouble.Busy
        return trouble(uses++).also { if (it != KeyTrouble.None) failures++ }
    }

    override fun put(name: String, secret: String) {
        if (fault == Fault.PutDeletesFirst) stored.remove(name)
        if (key() != KeyTrouble.None) { if (fault == Fault.PutSaysYes) return else error("no key") }
        stored[name] = Sealed(secret, key)
    }

    override fun read(name: String): VaultRead {
        if (fault == Fault.KeyFirst && key() != KeyTrouble.None) return VaultRead.TryLater
        val sealed = stored[name] ?: return VaultRead.Nothing
        val found = key()
        val isFinal = found.isFinal && fault != Fault.InvalidatedIsTrouble || found == KeyTrouble.Locked && fault == Fault.LockedIsNothing || fault == Fault.GivesUpAfterFive && failures > 5
        return when {
            found == KeyTrouble.None -> if (sealed.isDamaged || sealed.key != key) (if (fault == Fault.DamagedIsTrouble) VaultRead.TryLater else VaultRead.Nothing) else VaultRead.Found(sealed.secret)
            isFinal || fault == Fault.AnyTroubleIsNothing -> VaultRead.Nothing
            else -> VaultRead.TryLater.also { if (fault == Fault.DeletesOnTrouble) stored.remove(name) }
        }
    }

    override fun damage(name: String) { stored.getValue(name).isDamaged = true }

    override fun changeKey() { key++ }

    override fun isStored(name: String) = name in stored
}

/** Slots in a file: a name, a value, and what is left of older values behind it. */
internal class ToyUserFile(directory: File, private val fault: Fault?) : UserFileUnderTest {
    enum class Fault { Off, Fast, FirstOpeningOnly, LargeStays, StateStays, TokenStays, DeletesAll, SaysOn }

    private val file = File(directory, "user.db")
    private val isFirst = !file.exists()
    private val slots: LinkedHashMap<String, String> = LinkedHashMap<String, String>().also { all ->
        if (file.exists()) file.readText(Charsets.ISO_8859_1).split('\n').filter { '=' in it }.forEach { all[it.substringBefore('=')] = it.substringAfter('=') }
    }
    private var rest = if (file.exists()) file.readText(Charsets.ISO_8859_1).substringAfter("\n#", "") else ""

    private fun wipes() = fault != Fault.Off && fault != Fault.Fast && fault != Fault.SaysOn && (fault != Fault.FirstOpeningOnly || isFirst)

    override fun secureDelete() = when (fault) {
        Fault.Off -> 0
        Fault.Fast -> 2
        else -> if (wipes() || fault == Fault.SaysOn) 1 else 0
    }

    private fun set(name: String, value: String?, stays: Boolean = false) {
        val old = if (value == null) slots.remove(name) else slots.put(name, value)
        if (old != null && (!wipes() || stays || fault == Fault.LargeStays && old.length > 4_096)) rest += old
    }

    override fun putCommand(id: String, payload: String, state: String) {
        set("payload $id", payload)
        set("state $id", state)
    }

    override fun setState(id: String, state: String) = set("state $id", state, stays = fault == Fault.StateStays)

    override fun deleteCommand(id: String) {
        if (fault == Fault.DeletesAll) slots.keys.toList().forEach { set(it, null) }
        set("payload $id", null)
        set("state $id", null)
    }

    override fun putToken(name: String, sealed: ByteArray) = set("token $name", String(sealed, Charsets.ISO_8859_1), stays = fault == Fault.TokenStays)

    override fun deleteToken(name: String) = set("token $name", null, stays = fault == Fault.TokenStays)

    override fun close() = file.writeText(slots.entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n#" + rest, Charsets.ISO_8859_1)
}

internal class ToyOutboxFile(private val fault: Fault?) : OutboxFileUnderTest {
    enum class Fault { OneQuery, KeysLeaveOut, ReadsNothing, ThrowsAnother, CannotDelete, OtherOrder }

    private val rows = LinkedHashMap<String, StoredCommand>()
    private val bad = HashSet<String>()

    override fun spoil(commandId: String) { bad += commandId }

    override fun open() = object : OutboxStore {
        override fun write(row: StoredCommand) = writeAll(listOf(row))

        override fun writeAll(rows: List<StoredCommand>) = rows.forEach { this@ToyOutboxFile.rows[it.command.commandId] = it }

        override fun delete(commandId: String) {
            if (commandId in bad && fault == Fault.CannotDelete) return
            bad -= commandId
            rows.remove(commandId)
        }

        override fun readAll(): List<StoredCommand> = bad.firstOrNull()?.let { throw RowUnreadable(it) } ?: rows.values.toList()

        override fun keys(): List<RowKey> {
            if (fault == Fault.OneQuery) return super.keys()
            val all = rows.values.map { RowKey(it.command.commandId, it.command.threadId) }
            return when (fault) {
                Fault.KeysLeaveOut -> all.filter { it.commandId !in bad }
                Fault.OtherOrder -> all.sortedByDescending { it.commandId }
                else -> all
            }
        }

        override fun read(commandId: String): StoredCommand? {
            if (fault == Fault.OneQuery) return super.read(commandId)
            if (commandId !in bad) return if (fault == Fault.ReadsNothing && bad.isNotEmpty()) null else rows[commandId]
            if (fault == Fault.ThrowsAnother) error("the cursor window is full")
            throw RowUnreadable(commandId)
        }
    }

    override fun close() = Unit
}
