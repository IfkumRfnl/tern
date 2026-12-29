package dev.terncode.feature.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The wrong word marked, or a tap that reads on from elsewhere. */
class SpeechWordsTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun `words come bit by bit, and only what the machine measured is moved to`() {
        val w = SpeechWords("One two three")
        assertEquals(false, w.add(json("""{"words":[{"start":0,"end":3,"startSeconds":0.1,"endSeconds":0.4}],"done":false}""")))
        assertEquals(-1, w.indexAt(0.0))
        assertEquals(0, w.indexAt(5.0))
        assertNull(w.secondsAt(4))
        assertEquals(true, w.add(json("""{"words":[{"start":4,"end":7,"startSeconds":0.5,"endSeconds":0.8},{"start":8,"end":13,"startSeconds":1,"endSeconds":1.4}],"done":true}""")))
        assertEquals(3, w.size)
        assertEquals(1.0, w.secondsAt(8))
        assertEquals(listOf(8, 13), w.indexAt(0.95).let { listOf(w.startOf(it), w.endOf(it)) })

        val guess = SpeechWords("One two. Three")
        guess.add(json("""{"words":[],"done":true,"durationSeconds":10}"""))
        assertEquals(1, guess.indexAt(3.0))
        assertNull(guess.secondsAt(4))
    }

    @Test
    fun `speech from a word begins with its sentence`() {
        val text = "First one. Then the second,\nand a third 你好。再见"
        assertEquals("Then the second,", text.substring(SpokenReply.sentenceStart(text, text.indexOf("second")), text.indexOf('\n')))
        assertEquals(0, SpokenReply.sentenceStart(text, 6))
        assertEquals(text.indexOf("再见"), SpokenReply.sentenceStart(text, text.length - 1))
        assertEquals(6 to 10, SpokenReply.wordAt(text, 7))
        assertEquals("再见", SpokenReply.wordAt(text, text.length - 1).let { text.substring(it.first, it.second) })
        val long = "word ".repeat(300)
        assertEquals(1000, SpokenReply.sentenceStart(long, 1000))
    }
}
