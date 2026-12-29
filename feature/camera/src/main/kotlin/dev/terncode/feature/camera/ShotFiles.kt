package dev.terncode.feature.camera

import java.io.File
import java.util.UUID

/** Where the panel writes: beside what a camera app gives (CameraFile), whose daily cleaning takes these along. */
internal class ShotFiles(private val folder: File) {
    fun next(isVideo: Boolean) = File(folder, "$MINE${UUID.randomUUID()}${if (isVideo) ".mp4" else ".jpg"}")

    /** Makes room, and removes what a process that died had begun. Not on the main thread. */
    fun ready() {
        folder.mkdirs()
        for (old in folder.listFiles().orEmpty()) if (old.name.startsWith(ANY) && !old.name.startsWith(MINE)) old.delete()
    }

    private companion object {
        const val ANY = "shot-"

        /** Of this process. */
        val MINE = "$ANY${UUID.randomUUID()}-"
    }
}
