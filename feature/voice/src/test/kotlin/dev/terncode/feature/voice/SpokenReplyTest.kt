package dev.terncode.feature.voice

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SpokenReplyTest {
    private val reply = """
        # What changed

        Fixed **the race** in `src/live/Machine.kt:12-14`, see [Backend.kt](src/live/Backend.kt#L7) and [the docs](https://example.com/a/b?c=d).

        - First, press ⌘K
        - Merged in https://github.com/acme/tern/pull/42.
        - More at https://www.example.com/a/very/long/path?x=1 !

        | File | State |
        | --- | --- |
        | a.kt | **done** |

        ![shot](x.png)

        ```kotlin
        val secret = 1
        ```

        Done
    """.trimIndent()

    @Test
    fun `a reply is read as a person would read it out, without code and pictures`() {
        assertEquals(
            listOf(
                "What changed.",
                "Fixed the race in Machine.kt lines 12 to 14, see Backend.kt line 7 and the docs.",
                "First, press Command K.",
                "Merged in tern pull request 42.",
                "More at example.com!",
                "File, State.",
                "a.kt, done.",
                "Done.",
            ),
            SpokenReply.of(reply, skipsCode = true).lines(),
        )
        assertEquals(true, "val secret = 1" in SpokenReply.of(reply, skipsCode = false))
        val text = SpokenReply.of(reply, skipsCode = true)
        for (most in listOf(9, 40, 600)) {
            val parts = SpokenReply.parts(text, most)
            assertEquals(true, parts.all { it.last - it.first < most })
            assertEquals(text, parts.joinToString("") { text.substring(it.first, it.last + 1) })
        }
    }

    @Test
    fun `a partial read does not cut the recording or split a sample`() {
        val pcm = object : ByteArrayInputStream(ByteArray(11) { it.toByte() }) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(3, len))
        }
        val buffer = ByteArray(6)
        assertEquals(6, SpeechFiles.readSamples(pcm, buffer))
        assertArrayEquals(byteArrayOf(0, 1, 2, 3, 4, 5), buffer)
        assertEquals(4, SpeechFiles.readSamples(pcm, buffer))
        assertArrayEquals(byteArrayOf(6, 7, 8, 9), buffer.copyOf(4))
        assertEquals(0, SpeechFiles.readSamples(pcm, buffer))
    }

    @Test
    fun `an interrupted recording ends on a whole sample in both wav and raw speech`(@TempDir folder: File) {
        val pcm = File(folder, "a.pcm").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        val wav = SpeechFiles.wav(pcm, File(folder, "a.wav")).readBytes()
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(wav.size - 8, header.getInt(4))
        assertEquals(wav.size - 44, header.getInt(40))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), wav.copyOfRange(44, wav.size))
        val raw = SpeechFiles.body(pcm, SoundKind.Pcm16, "en", File(folder, "body")).readBytes()
        val options = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).int and 0x3FFF_FFFF
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), raw.copyOfRange(4 + options, raw.size))
        val encoded = SpeechFiles.body(pcm, SoundKind.M4a, "en", File(folder, "encoded")).readBytes()
        assertArrayEquals(pcm.readBytes(), encoded.copyOfRange(4 + options, encoded.size))
    }

    /** Samples without the right mark are noise to the machine, and nothing says so. */
    @Test
    fun `a machine that does not know 16 bits gets floats`(@TempDir folder: File) {
        val pcm = File(folder, "a.pcm").apply { writeBytes(ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(16384).putShort(-32768).array()) }
        fun sent(kind: SoundKind): Pair<Int, ByteArray> {
            val all = SpeechFiles.body(pcm, kind, "en", File(folder, "body")).readBytes()
            val head = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN).int
            return head and 0xC000_0000.toInt() to all.copyOfRange(4 + (head and 0x3FFF_FFFF), all.size)
        }
        val (plain, floats) = sent(SoundKind.Float32)
        assertEquals(0, plain)
        val read = ByteBuffer.wrap(floats).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        assertArrayEquals(floatArrayOf(0f, 0.5f, -1f), FloatArray(read.remaining()) { read.get(it) })
        val (flag, samples) = sent(SoundKind.Pcm16)
        assertEquals(0x8000_0000.toInt(), flag)
        assertArrayEquals(pcm.readBytes(), samples)
    }

    @Test
    fun `a new microphone stands before the others of its kind, and the first one that is there is taken`() {
        val phone = Microphone(MicrophoneKind.BuiltIn)
        val buds = Microphone(MicrophoneKind.Bluetooth, "Buds")
        val order = Microphones.remembered(Microphones.decode(""), listOf(phone, buds))
        assertEquals(listOf("Other wired", "Buds", "Other Bluetooth", "Built-in microphone"), order.map { it.title })
        assertEquals(order, Microphones.decode(Microphones.encode(order)))
        assertEquals(1, Microphones.preferred(order, listOf(phone, buds)))
        assertEquals(0, Microphones.preferred(listOf(phone) + (order - phone), listOf(phone, buds)))
        assertEquals(0, Microphones.preferred(listOf(Microphone(MicrophoneKind.Bluetooth), phone, buds), listOf(phone, buds)))
    }
}
