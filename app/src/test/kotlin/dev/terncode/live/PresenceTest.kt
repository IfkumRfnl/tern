package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PresenceTest {
    private val heard = ArrayList<String>()
    private val presence = Presence({ heard += "came" }, { heard += "left" })

    @Test
    fun `whoever comes back is told, also before the app was up`() {
        presence.started()
        assertEquals(emptyList<String>(), heard, "the first time nobody was away")
        presence.stopped()
        presence.started()
        assertEquals(listOf("left", "came"), heard)
    }

    @Test
    fun `an activity that is made anew is no absence, and one that started before anybody followed counts`() {
        presence.started()
        presence.started()
        presence.stopped()
        assertTrue(heard.isEmpty())
        presence.stopped()
        assertEquals(listOf("left"), heard)
        val late = Presence({ heard += "came" }, { heard += "left" })
        late.stopped()
        late.started()
        assertEquals(listOf("left", "left", "came"), heard)
    }

    @Test
    fun `the first network after none is news, and the one there was is not`() {
        val had = NetworkWatch("wifi")
        assertFalse(had.available("wifi"), "Android tells it once more")
        assertTrue(had.available("mobile"))
        assertFalse(had.available("mobile"))
        val none = NetworkWatch<String>(null)
        assertTrue(none.available("wifi"))
        none.lost("mobile")
        assertFalse(none.available("wifi"))
        none.lost("wifi")
        assertTrue(none.available("wifi"), "it was gone meanwhile")
    }

    @Test
    fun `what is to be told stays until it was shown, in order`() {
        val n = Notices()
        n.say("a")
        n.say("b")
        n.say("a")
        assertEquals(listOf("a", "b", "a"), n.all.value)
        n.shown("a")
        assertEquals(listOf("b", "a"), n.all.value, "one at a time")
        repeat(50) { n.say("$it") }
        assertEquals(20, n.all.value.size)
        assertEquals("49", n.all.value.last())
    }
}
