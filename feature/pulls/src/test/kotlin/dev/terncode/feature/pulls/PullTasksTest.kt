package dev.terncode.feature.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PullTasksTest {
    private val body = "Plan\n\n- [ ] one\n```\n- [ ] not a box\n```\n  1. [x] two\n> - [ ] three\n"

    @Test
    fun `a tap ticks that box only, and boxes that are not the drawn ones change nothing`() {
        assertEquals(body.replace("- [ ] one", "- [x] one"), PullTasks.tick(body, 0, true, 3))
        assertEquals(body.replace("1. [x] two", "1. [ ] two"), PullTasks.tick(body, 1, false, 3))
        assertEquals(body.replace("> - [ ] three", "> - [x] three"), PullTasks.tick(body, 2, true, 3))
        assertNull(PullTasks.tick(body, 0, true, 4), "the drawn text has another box")
    }

    @Test
    fun `attachments leave out bots' badges and code`() {
        val raw = "![shot](https://github.com/user-attachments/assets/a.png)\n![](https://img.shields.io/badge/x.svg)\n```\n![c](https://example.com/c.png)\n```\n<img alt=\"Demo\" src=\"https://example.com/d.mp4\">"
        assertEquals(listOf("https://github.com/user-attachments/assets/a.png" to false, "https://example.com/d.mp4" to true), PullTasks.attachments(raw).map { it.url to it.video })
    }
}
