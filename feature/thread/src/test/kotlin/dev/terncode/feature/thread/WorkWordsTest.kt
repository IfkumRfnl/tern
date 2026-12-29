package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.EntryMaker
import dev.terncode.feature.thread.model.StepLine
import dev.terncode.feature.thread.model.WorkWords
import dev.terncode.feature.thread.model.stepOf
import dev.terncode.feature.thread.model.workedWords
import dev.terncode.protocol.model.TimelineRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A work group's line says what it did as T3's `summarizeToolGroup`; while it goes on, not what the run strip says. */
class WorkWordsTest {
    private fun steps(vararg rows: TimelineRow) = rows.map { stepOf(it.item)!! }

    @Test
    fun `commands and edits are named first, files counted once`() {
        val s = steps(Make.command("1", "ls"), Make.edit("2", "a.kt"), Make.edit("3", "a.kt"), Make.command("4", "git status"))
        assertEquals("Ran 2 commands and changed 1 file", WorkWords.of(s))
    }

    @Test
    fun `what did not happen was only tried`() {
        val denied = Make.edit("1", "a.kt", null, "status" to "failed")
        assertEquals("Tried to change 1 file", WorkWords.of(steps(denied)))
        assertEquals("Ran 1 command and tried to change 1 file", WorkWords.of(steps(Make.command("2", "ls"), denied)))
        assertEquals("Changed 1 file", WorkWords.of(steps(Make.edit("3", "b.kt"), denied)))
        val declined = Make.command("4", "rm x", "status" to "failed", "toolNonExecutionKind" to "declined")
        assertEquals("Tried to run 2 commands", WorkWords.of(steps(declined, Make.command("5", "rm y", "status" to "cancelled", "toolNonExecutionKind" to "declined"))))
    }

    @Test
    fun `a file or a tool that was alone is named, a command and a thought are not`() {
        val read = Make.row(Make.item("dynamic_tool", "1", "toolName" to "Read", "input" to mapOf("file_path" to "/work/src/tide.ts")))
        assertEquals("Read tide.ts", WorkWords.of(steps(read)))
        assertEquals("Ran 1 command", WorkWords.of(steps(Make.command("1", "git status"))))
        assertEquals("Run the tests", WorkWords.of(steps(Make.command("1", "pnpm test", "description" to "Run the tests"))))
        assertEquals("Searched the web", WorkWords.of(steps(Make.row(Make.item("web_search", "1", "patterns" to listOf("kotlin"))))))
        val plan = Make.row(Make.item("todo_list", "2", "planId" to "p", "steps" to emptyList<Any>()))
        assertEquals("Ran 1 command", WorkWords.of(steps(Make.command("1", "git status"), plan)))
        assertEquals("Plan updated", WorkWords.of(steps(plan)))
    }

    @Test
    fun `thoughts are left out, unless there is nothing else`() {
        assertEquals("Ran 1 command", WorkWords.of(steps(Make.think("1", "Hm"), Make.command("2", "ls"))))
        assertEquals("Thought", WorkWords.of(steps(Make.think("1", "Hm"))))
        assertEquals("Thought (×2)", WorkWords.of(steps(Make.think("1", "Hm"), Make.think("2", "Ah"))))
    }

    @Test
    fun `more than two kinds name two and count the rest`() {
        val search = Make.row(Make.item("web_search", "3", "patterns" to listOf("kotlin")))
        val tool = Make.row(Make.item("dynamic_tool", "4", "toolName" to "something"))
        val s = steps(Make.command("1", "ls"), Make.edit("2", "a.kt"), search, tool)
        assertEquals("Ran 1 command, changed 1 file, and performed 2 other actions", WorkWords.of(s))
    }

    @Test
    fun `a running group says what is over, not the command the strip shows`() {
        val s = steps(Make.command("1", "ls"), Make.command("2", "pnpm test", "status" to "running", "completedAt" to null))
        val live = EntryMaker.summary(s, StepLine("Running pnpm"))
        assertEquals("Running pnpm" to "", workedWords(live))
        val first = EntryMaker.summary(s.drop(1), StepLine("Running pnpm"))
        assertEquals("Running pnpm" to "", workedWords(first))
    }
}
