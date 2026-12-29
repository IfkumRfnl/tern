package dev.terncode.feature.voice

import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SoundTakerTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `cancelling during the copy removes the converted audio and leaves the original to its owner`() = runBlocking {
        val pcm = directory.resolve("input.pcm").toFile().apply { writeBytes(ByteArray(4_096)) }
        val copying = CompletableDeferred<File>()
        val taker = SoundTaker(m4a = false) { file, _, _ ->
            copying.complete(file)
            awaitCancellation()
        }
        val job = launch { taker.attach(pcm, directory.toFile()) }
        val wave = withTimeout(10_000) { copying.await() }
        assertTrue(wave.isFile)
        job.cancelAndJoin()
        assertFalse(wave.exists())
        assertTrue(pcm.isFile)
    }
}
