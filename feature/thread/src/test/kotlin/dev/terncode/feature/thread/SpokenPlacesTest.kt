package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.Prose
import dev.terncode.feature.thread.model.SpokenFollow
import dev.terncode.feature.thread.model.SpokenPlaces
import dev.terncode.feature.thread.model.TextBlock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The word that is heard is the word that is marked, and a tapped word is the one that is read. */
class SpokenPlacesTest {
    private val blocks = Prose.agent(
        "m",
        """
        # What changed

        Fixed **the race** in `src/live/Machine.kt:12-14`, see the docs.

        - First, press ⌘K for the race
        - Merged in https://github.com/acme/tern/pull/42 now

        ```kotlin
        val the = "docs you never hear, none of these many words"
        ```

        | File | State |
        | --- | --- |
        | a.kt | done |

        你好。世界很大
        """.trimIndent(),
        streaming = false,
    ).shown

    /** As SpokenReply says it. */
    private val spoken = """
        What changed.
        Fixed the race in Machine.kt lines 12 to 14, see the docs.
        First, press Command K for the race.
        Merged in tern pull request 42 now.
        File, State.
        a.kt, done.
        你好。世界很大.
    """.trimIndent()
    private val places = SpokenPlaces(spoken, blocks)

    private fun textOf(i: Int) = (blocks[i] as TextBlock).text.text

    private fun marked(word: String, after: String = ""): Pair<Int, String> {
        val at = spoken.indexOf(word, spoken.indexOf(after))
        val mark = places.markOf(at, at + word.length)!!
        val i = blocks.indexOfFirst { it.key == mark.key }
        return i to if (mark.to > mark.from) textOf(i).substring(mark.from, mark.to) else ""
    }

    @Test
    fun `each word is marked where it is written, also one that is written in another way`() {
        assertEquals(0 to "changed", marked("changed"))
        assertEquals(1 to "race", marked("race"))
        assertEquals(1 to "src/live/Machine.kt:12-14,", marked("lines"))
        assertEquals(1 to "docs.", marked("docs."))
        assertEquals(2 to "race", marked("race", after = "Command"))
        assertEquals(3 to "https://github.com/acme/tern/pull/42", marked("request"))
        assertEquals(5 to "", marked("done"))
        assertEquals(6 to "世界", marked("世界"))
        assertEquals(blocks[2].key, places.markOf(spoken.indexOf("First"), spoken.indexOf("First"))!!.key)
    }

    @Test
    fun `a tap or a choice reads from that word, or from the next that is read`() {
        assertEquals(spoken.indexOf("race."), places.tapped(blocks[2].key, textOf(2).indexOf("race")))
        assertEquals(spoken.indexOf("see the"), places.tapped(blocks[1].key, textOf(1).indexOf("Machine")))
        assertEquals(spoken.indexOf("File,"), places.tapped(blocks[5].key, 0))
        assertNull(places.tapped(blocks[4].key, 3))
        assertEquals(spoken.indexOf("Merged"), places.from(blocks[3].key, 2))
    }

    /** It never pulls the list back from under a user who reads elsewhere. */
    @Test
    fun `the list goes with the word until the user moves it`() {
        val f = SpokenFollow()
        assertEquals(0f, f.delta(500f, 20f, 1000f, 0))
        assertEquals(500f, f.delta(900f, 20f, 1000f, 0))
        f.userMoved(1000)
        assertEquals(0f, f.delta(900f, 20f, 1000f, 2000))
        assertEquals(0f, f.delta(1100f, 20f, 1000f, 9000))
        assertTrue(!f.mayJump())
        assertEquals(500f, f.delta(900f, 20f, 1000f, 9100))
    }
}
