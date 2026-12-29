package dev.terncode.live

import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where [ProjectIconDesk] keeps its pictures: a folder for each machine, so that they can go with it. Everything here can be
 * had again. Any thread; only [place] and [isCurrent] on the main one.
 */
internal class IconFiles(private val folder: File) {
    /** Of one project's icon, as long as its machine is not forgotten: whatever comes for it after that is not kept. */
    class Place(val environmentId: String, val key: String, val name: String, val age: Int, val home: File) {
        val plain get() = File(home, name)

        /** Drawn in the colour of the text, as the PNG cannot say so. */
        val marked get() = File(home, name + MARK)

        fun scratch() = File(home, "$name.${UUID.randomUUID()}.part")
    }

    private val ages = ConcurrentHashMap<String, Int>()
    private val cleared = AtomicInteger()

    fun place(environmentId: String, root: String, favicon: String?): Place {
        val name = hashOf("$environmentId\u0000$root\u0000${favicon.orEmpty()}")
        return Place(environmentId, prefix(environmentId) + name, name, age(environmentId), home(environmentId))
    }

    /** What the keys of a machine begin with. */
    fun prefix(environmentId: String) = hashOf(environmentId) + "/"

    private fun home(environmentId: String) = File(folder, hashOf(environmentId))

    private fun age(environmentId: String) = cleared.get() + (ages[environmentId] ?: 0)

    fun isCurrent(place: Place) = place.age == age(place.environmentId)

    /** Makes room, and takes over what a version before this one kept beside the folders. False: its machine was forgotten. */
    @Synchronized
    fun open(place: Place): Boolean {
        if (!isCurrent(place)) return false
        place.home.mkdirs()
        for (file in listOf(place.plain, place.marked)) {
            val old = File(folder, file.name)
            if (old.isFile && (file.exists() || !old.renameTo(file))) old.delete()
        }
        return true
    }

    /** [picture] is the icon from now on. False: its machine was forgotten meanwhile. */
    @Synchronized
    fun keep(place: Place, picture: File, isMark: Boolean): Boolean {
        if (!isCurrent(place)) {
            picture.delete()
            return false
        }
        (if (isMark) place.plain else place.marked).delete()
        if (!picture.renameTo(if (isMark) place.marked else place.plain)) picture.delete()
        return true
    }

    /** The machine is taken off the phone. Files from before the folders do not say whose they are: they all go. */
    @Synchronized
    fun forget(environmentId: String) {
        ages.merge(environmentId, 1, Int::plus)
        home(environmentId).deleteRecursively()
        for (file in folder.listFiles().orEmpty()) if (file.isFile && OLD.matches(file.name)) file.delete()
    }

    @Synchronized
    fun clear() {
        cleared.incrementAndGet()
        folder.deleteRecursively()
    }

    private companion object {
        const val MARK = ".mark"
        val OLD = Regex("[0-9a-f]{16}(\\..+)?")
    }
}
