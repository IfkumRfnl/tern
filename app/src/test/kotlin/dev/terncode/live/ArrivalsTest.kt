package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ArrivalsTest {
    @Test
    fun `a prompt of a link shows all that a model would read`() {
        assertEquals("Fix it" to 3, Arrivals.visible("Fi​x‮ it﻿"))
        assertEquals("a\nb" to 0, Arrivals.visible("a\r\nb"))
        // Tags: a whole sentence nobody sees.
        assertEquals("ok" to 2, Arrivals.visible("ok󠁡󠁢"))
        assertEquals("👍🏽 naïve" to 0, Arrivals.visible("👍🏽 naïve"))
    }
}
