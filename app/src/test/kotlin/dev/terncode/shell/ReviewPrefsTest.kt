package dev.terncode.shell

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Word wrap of a diff is a setting, as T3's `codeWordBreak`: off at first, and as it was left after the app starts again. */
class ReviewPrefsTest {
    @Test
    fun `word wrap survives a restart and keeps the other choices`() {
        val store = HashMap<String, Boolean>()
        fun open() = ReviewPrefs.filter({ store[it] ?: false }) { store.putAll(it) }
        val first = open()
        assertFalse(first.wrap, "off at first")
        first.hideTests(true)
        first.wrap(true)
        val again = open()
        assertTrue(again.wrap)
        assertTrue(again.hideTests)
        again.wrap(false)
        assertFalse(open().wrap)
    }
}
