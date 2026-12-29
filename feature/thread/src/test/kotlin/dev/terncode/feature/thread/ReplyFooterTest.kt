package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The last reply of a run that has settled has its copy, fork and time, as T3's `showAssistantMeta`, whatever follows it. */
class ReplyFooterTest {
    private val all = listOf(ViewChange.EVERYTHING)
    private val note = Make.row(Make.item("notification", "n1", "summary" to "Build finished"))

    @Test
    fun `only a finished reply of a run can be forked from`() {
        fun forks(vararg more: Pair<String, Any?>) = timeline().apply(TestView(listOf(Make.user("1", "Go"), Make.row(Make.item("assistant_message", "2", "messageId" to "msg-2", "text" to "Done.", *more)))), listOf(ViewChange.EVERYTHING)).list
            .entries.last().let { e -> e.text!!.forks to e.blocks.filterIsInstance<ActsBlock>().single().forks }
        assertEquals(true to true, forks("runId" to "run-1", "status" to "completed"))
        assertEquals(false to false, forks("runId" to "run-1", "status" to "interrupted"))
    }

    private fun footers(list: RenderList) = list.entries.filter { it.kind == EntryKind.Prose }.map { e -> e.blocks.any { it is ActsBlock } }

    private fun rows() = listOf(Make.user("1", "Go"), Make.agent("2", "First."), Make.command("3", "ls"), Make.agent("4", "Done."), note)

    @Test
    fun `a notification after the reply leaves it its footer, and only the last reply has one`() {
        val list = timeline().apply(TestView(rows(), runs = listOf(Make.run("run-1", "completed"))), all).list
        assertEquals(listOf(false, true), footers(list))
    }

    @Test
    fun `while the run goes on there is none, and when it settles the reply gets it in place`() {
        val t = timeline()
        assertEquals(listOf(false, false), footers(t.apply(TestView(rows(), runs = listOf(Make.run("run-1", "running"))), all).list))
        val settled = t.apply(TestView(rows(), runs = listOf(Make.run("run-1", "completed"))), listOf(ViewChange())).list
        assertEquals(listOf(false, true), footers(settled))
    }
}
