package dev.terncode.net.live

import dev.terncode.sync.SessionState
import java.io.File
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import org.junit.jupiter.api.io.TempDir

/** T-0104e 4 against the server: a process that ends while it is being connected leaves a machine that only the user connects. */
@EnabledIfSystemProperty(named = "tern.sandbox", matches = "true")
class LivePausedTest {
    @TempDir
    lateinit var directory: Path

    private fun client() = LiveClient(directory.toFile(), isMarked = true)

    @Test
    @Timeout(120)
    fun `a machine in whose first minute the process died is not connected by itself`() {
        client().apply { pair() }.run {
            begin()
            ready()
            live()
            // The inbox is kept half a second after it came.
            Thread.sleep(2_000)
            die()
        }
        client().run {
            begin()
            until("it is paused") { session.status.state == SessionState.Paused }
            Thread.sleep(3_000)
            on { session.foreground() }
            on { session.networkChanged() }
            Thread.sleep(1_000)
            assertEquals(listOf(SessionState.Paused), told.map { it.state }, "nothing by itself")
            assertTrue(shell.data!!.projects.isNotEmpty(), "what was kept is shown")
            on { session.retryNow() }
            ready()
            assertTrue(user.connectMark(environmentId).isSet)
            on { session.stop() }
            assertFalse(user.connectMark(environmentId).isSet, "it was stopped in an orderly way")
            die()
        }
        client().use {
            it.begin()
            it.ready()
            File("build/live.txt").apply { parentFile.mkdirs() }.appendText("paused after a death in the first minute; connected by the user; after an orderly stop by itself\n")
        }
    }
}
