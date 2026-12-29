package dev.terncode.feature.camera

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ShootingTest {
    @TempDir lateinit var folder: File
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val shots = ArrayList<Shot>()

    @AfterEach
    fun over() = scope.cancel()

    /** Writes as the camera does: the file is there from the start, and may be written once more when it ends. */
    private class FakeLens : Lens {
        lateinit var to: File
        lateinit var told: (Film) -> Unit
        lateinit var saved: (Boolean) -> Unit
        var sound: Boolean? = null
        var isReleased = false

        override fun photo(to: File, saved: (Boolean) -> Unit) {
            this.to = to
            this.saved = saved
        }

        override fun film(to: File, sound: Boolean, told: (Film) -> Unit) {
            this.to = to.also { it.writeText("half") }
            this.told = told
            this.sound = sound
        }

        override fun stop() = Unit
        override fun rest() = Unit
        override fun release() { isReleased = true }

        fun ends(ok: Boolean) {
            to.writeText("end")
            told(Film.Ended(ok))
        }
    }

    private fun filming(lens: FakeLens) = Shooting(lens, scope, ShotFiles(folder)::next, { it.delete() }, { shots += it }).apply {
        mic = Mic.Allowed
        opened()
        hold()
        lens.told(Film.Runs)
        assertEquals(Phase.Filming, phase)
    }

    private fun left() = folder.listFiles().orEmpty().map { it.name }

    @Test
    fun `a recording that is cancelled or fails leaves neither a file nor an attachment`() {
        val cancelled = FakeLens()
        filming(cancelled).close()
        assertTrue(cancelled.isReleased)
        cancelled.ends(ok = true) // The recorder closes its file after the panel has gone.
        val failed = FakeLens()
        filming(failed)
        failed.ends(ok = false)
        val photo = FakeLens()
        Shooting(photo, scope, ShotFiles(folder)::next, { it.delete() }, { shots += it }).apply {
            opened()
            shoot()
            close()
        }
        photo.to.writeText("late")
        photo.saved(true)
        assertEquals(listOf(Shot.Closed, Shot.Failed, Shot.Closed), shots)
        assertEquals(emptyList<String>(), left())
    }

    @Test
    fun `a video is given once when the finger lifts, and a hold too short for one is only thrown away`() {
        val lens = FakeLens()
        val s = Shooting(lens, scope, ShotFiles(folder)::next, { it.delete() }, { shots += it })
        s.mic = Mic.Refused
        s.opened()
        s.hold()
        s.letGo()
        lens.ends(ok = true)
        assertEquals(Phase.Ready, s.phase)
        assertEquals(emptyList<String>(), left())
        s.hold()
        lens.told(Film.Runs)
        s.letGo()
        lens.ends(ok = true)
        s.close()
        assertEquals(false, lens.sound)
        val taken = shots.single() as Shot.Taken
        assertTrue(taken.isVideo)
        assertEquals(listOf(taken.file.name), left())
    }
}
