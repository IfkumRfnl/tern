package dev.terncode.live

import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Launches that are not to come back although their file is still there: it could not be read when their machine was taken off
 * the phone, or it could not be deleted. One empty file each, named after the launch's file and its machine, so that there is
 * nothing in it that could be damaged. It says nothing of a launch of another machine, nor of a newer one: that has another name.
 */
internal class BuriedLaunches(private val folder: File) {
    private fun of(name: String, environmentId: String) = File(folder, "$name-${hashOf(environmentId)}")

    /** Null: the disk does not say. */
    fun has(name: String, environmentId: String): Boolean? = of(name, environmentId).toPath().let { if (Files.exists(it)) true else if (Files.notExists(it)) false else null }

    /** All of them or none. */
    fun add(names: List<String>, environmentId: String): Boolean {
        val made = ArrayList<File>()
        try {
            for (name in names) {
                val file = of(name, environmentId)
                folder.mkdirs()
                if (file.createNewFile()) made += file
                file.outputStream().use { it.fd.sync() }
            }
            return true
        } catch (_: IOException) {
            made.forEach(File::delete)
            return false
        }
    }

    /** False: it still counts. */
    fun lift(name: String, environmentId: String): Boolean {
        val file = of(name, environmentId)
        file.delete()
        return Files.notExists(file.toPath())
    }

    /** What is said of launches that are gone goes too. */
    fun keepOnly(names: Set<String>) {
        for (file in folder.listFiles().orEmpty()) if (file.name.substringBefore('-') !in names) file.delete()
    }
}
