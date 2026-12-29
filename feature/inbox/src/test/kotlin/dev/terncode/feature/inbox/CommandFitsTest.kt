package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.commandFits
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CommandFitsTest {
    /** Six units a character, as a code font would. */
    private fun fits(command: String, width: Float = 200f) = commandFits(command, width) { it.length * 6f }

    @Test
    fun `fits up to the last pixel, with the mark before it`() {
        val command = "x".repeat(20) // 22 characters with "$ ", 132 units
        assertTrue(fits(command, 132f))
        assertFalse(fits(command, 131.9f))
    }

    @Test
    fun `the width is measured, not counted`() {
        // Four narrow characters, one wide one: a guess by length would let it through.
        assertFalse(commandFits("echo 漢", 80f) { s -> s.sumOf { c -> if (c.code > 255) 60 else 6 }.toFloat() })
    }

    @Test
    fun `nothing that a single line does not show`() {
        for (bad in listOf(
            "ls\nrm -rf x", "ls\rrm -rf x", "ls\trm", "ls  rm", "ls rm", "ls\u0085rm", "ls\u0000", "ls\u001b[8m rm",
        )) assertFalse(fits(bad), bad.map { it.code.toString(16) }.joinToString(" "))
    }

    @Test
    fun `nothing invisible and nothing that changes the order`() {
        for (bad in listOf(
            "ls ‮ fr- mr", "ls ⁦x⁩", "ls​-a", "ls‍", "ls­-a", "ls﻿", "ls⁠", "ls -a", "ls　-a",
            "ls -a", "ls é", "ls͏", "ls אב", "ls ا", "ls ١", "ls ㅤ", "ls⠀", "ls ", "ls \ud800",
            "ls󠁁",
        )) assertFalse(fits(bad), bad.map { it.code.toString(16) }.joinToString(" "))
    }

    @Test
    fun `spaces at the ends do not show`() {
        assertFalse(fits(" ls"))
        assertFalse(fits("ls "))
        assertFalse(fits(""))
        assertFalse(fits("   "))
    }

    @Test
    fun `ordinary commands pass`() {
        for (ok in listOf("pnpm test --filter upload", "git commit -m \"ü\"", "echo '→ 1'", "a && b | c > d")) assertTrue(fits(ok, 1000f), ok)
    }

    @Test
    fun `a command of many kilobytes is not even measured`() {
        var measured = 0
        assertFalse(commandFits("x".repeat(10_000), Float.MAX_VALUE) { measured++; 1f })
        assertTrue(measured == 0)
    }
}
