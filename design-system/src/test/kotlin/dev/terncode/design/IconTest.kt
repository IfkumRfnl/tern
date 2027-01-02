package dev.terncode.design

import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.TernBeat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IconTest {
    /** `name:'path'` pairs of icons.js, each path as letters and numbers so that 4.500 and 4.5 are the same. */
    private val wanted: Set<List<String>> = Regex("""^(\w+):'([^']+)',?$""", RegexOption.MULTILINE)
        .findAll(Css.source("icons.js")).map { tokens(it.groupValues[2]) }.toSet()

    private fun tokens(d: String): List<String> = Regex("""[A-Za-z]|-?(?:\d+\.\d+|\d+|\.\d+)""").findAll(d)
        .map { m -> m.value.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: m.value }.toList()

    private val shapes: List<IconShape> = Icons::class.java.methods.filter { it.returnType == IconShape::class.java }
        .map { it.invoke(Icons) as IconShape }

    @Test fun `every icon of the prototype is there and has the same path`() {
        assertEquals(78, wanted.size)
        // Made after it: the microphone, compaction, T3's bubble of threads without a project, the goal's target, T3's Share on Android, T3's home filter, the marks of code and of alerts in a message, the keyboard, two kinds of scripts, and a captain with its two states.
        val after = setOf(Icons.Mic, Icons.Compress, Icons.NoProject, Icons.Target, Icons.ShareNodes, Icons.Funnel, Icons.Speaker, Icons.Pause, Icons.Play, Icons.Code, Icons.Bulb, Icons.Notice, Icons.Caution, Icons.Keys, Icons.Flask, Icons.Bug, Icons.Captain, Icons.Circling, Icons.Alert)
        assertEquals(78 + after.size, shapes.size)
        assertEquals(wanted, (shapes - after).map { tokens(it.data) }.toSet())
    }

    @Test fun `strokes get thicker when drawn small`() {
        assertEquals(listOf(2.1f, 1.9f, 1.7f, 1.7f), listOf(14.dp, 16.dp, 18.dp, 22.dp).map { Icons.Gear.width(it) })
        assertEquals(2.6f, Icons.More.width(22.dp))
    }

    @Test fun `the wings rest, close to 30 percent and come back in 1_8 seconds`() {
        fun at(ms: Long) = TernBeat.wings(ms * 1_000_000)
        assertEquals(1f, at(0))
        assertEquals(1f, at(162))
        assertEquals(0.3f, at(900), 0.001f)
        assertEquals(1f, at(1800), 0.001f)
        assertEquals(0.65f, at(162 + 369), 0.005f)
        for (ms in 0L..900L step 10) assertEquals(at(ms), at(1800 - ms), 0.001f)
        assertTrue((0L..1800L).all { at(it) in 0.299f..1f })
    }
}
