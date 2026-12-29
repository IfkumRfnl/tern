package dev.terncode.feature.thread.lab

import android.content.Context
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.TailStore
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/** Stands where the store's `thread_tail` will be, so that a cold start can open a cached thread. */
internal class FileTails(context: Context, id: String) : TailStore {
    private val file = File(context.cacheDir, "tail-$id")

    override fun read(): StoredTail? = try {
        DataInputStream(file.inputStream().buffered()).use { StoredTail(it.readLong(), it.readInt(), it.readBytes(), null) }
    } catch (_: IOException) {
        null
    }

    override fun write(tail: StoredTail) {
        DataOutputStream(file.outputStream().buffered()).use {
            it.writeLong(tail.sequence)
            it.writeInt(tail.codecVersion)
            it.write(tail.payload)
        }
    }

    fun delete() {
        file.delete()
    }
}
