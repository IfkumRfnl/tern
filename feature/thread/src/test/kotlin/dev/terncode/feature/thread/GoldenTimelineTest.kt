package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.AgentBlock
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.ListDelta
import dev.terncode.feature.thread.model.HandoffBlock
import dev.terncode.feature.thread.model.NoteBlock
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.model.UnsupportedBlock
import dev.terncode.feature.thread.model.WorkBlock
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.UserMessageItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The mapping and its upkeep, over every golden session and recording of fixtures/core. */
class GoldenTimelineTest {
    private fun sameAs(a: RenderList, b: RenderList, where: String) {
        assertEquals(b.entries.map { it.key }, a.entries.map { it.key }, where)
        for (i in a.entries.indices) {
            val x = a.entries[i].blocks
            val y = b.entries[i].blocks
            assertEquals(y.map { it.key }, x.map { it.key }, where)
            for (j in x.indices) assertTrue(x[j].looksLike(y[j]), "$where: ${x[j]}")
        }
    }

    @Test
    fun `an updated timeline is the one that is made anew`() {
        var checks = 0
        for (file in Goldens.files()) {
            val reader = GoldenReader()
            val kept = timeline()
            var before: TestView? = null
            for ((i, golden) in Goldens.views(file).withIndex()) {
                val view = reader.view(golden)
                val change = before?.let { changeBetween(it, view) } ?: ViewChange.EVERYTHING
                val updated = kept.apply(view, listOf(change))
                val anew = timeline().apply(view, listOf(ViewChange.EVERYTHING))
                sameAs(updated.list, anew.list, "${file.name} check $i")
                assertEquals(anew.run, updated.run, "${file.name} check $i")
                assertEquals(anew.queue, updated.queue)
                before = view
                checks++
            }
        }
        assertTrue(checks > 300, "only $checks checks")
        println("golden checks: $checks")
    }

    @Test
    fun `changes that were missed can be handed over together`() {
        for (file in Goldens.files()) {
            val reader = GoldenReader()
            val views = Goldens.views(file).map { reader.view(it) }
            val kept = timeline()
            kept.apply(views.first(), listOf(ViewChange.EVERYTHING))
            val changes = views.zipWithNext { a, b -> changeBetween(a, b) }
            for (group in changes.indices.chunked(5)) {
                val view = views[group.last() + 1]
                val updated = kept.apply(view, group.map { changes[it] })
                sameAs(updated.list, timeline().apply(view, listOf(ViewChange.EVERYTHING)).list, "${file.name} after ${group.last()}")
            }
        }
    }

    @Test
    fun `nothing is made again without a reason`() {
        for (file in Goldens.files()) {
            val reader = GoldenReader()
            val kept = timeline()
            var before: TestView? = null
            var was: RenderList? = null
            for (golden in Goldens.views(file)) {
                val view = reader.view(golden)
                val made = kept.made
                val change = before?.let { changeBetween(it, view) } ?: ViewChange.EVERYTHING
                val list = kept.apply(view, listOf(change)).list
                val last = before
                if (last != null) {
                    val fresh = change.replaced.size + change.moved.sumOf { it.inserted }
                    val requests = if (last.requests == view.requests) 0 else view.rows.size
                    assertTrue(kept.made - made <= fresh + requests, "${file.name}: ${kept.made - made} pieces for $fresh rows")
                    if (fresh == 0 && view.rows.size == last.rows.size && last.runs === view.runs) assertTrue(ListDelta.between(was!!, list).sameItems)
                }
                val old = was?.entries.orEmpty().associateBy { it.key }
                for (e in list.entries) old[e.key]?.let { assertShares(it, e) }
                before = view
                was = list
            }
        }
    }

    /** An entry that looks the same is the same; blocks that look the same are the same. */
    private fun assertShares(a: Entry, b: Entry) {
        for (i in 0 until minOf(a.blocks.size, b.blocks.size)) {
            if (a.blocks[i].looksLike(b.blocks[i])) assertSame(a.blocks[i], b.blocks[i], b.key)
        }
    }

    @Test
    fun `every row has its place, once and in order`() {
        for (file in Goldens.files()) {
            val reader = GoldenReader()
            for (golden in Goldens.views(file)) {
                val view = reader.view(golden)
                val list = timeline().apply(view, listOf(ViewChange.EVERYTHING)).list
                val keys = list.entries.map { it.key }
                assertEquals(keys.size, keys.toSet().size, file.name)
                val blocks = (0 until list.size).map { list[it].key }
                assertEquals(blocks.size, blocks.toSet().size, file.name)
                val messages = view.rows.mapNotNull { r ->
                    when (val item = r.item) {
                        is UserMessageItem -> item.messageId.takeIf { item.text.isNotBlank() && !(item.inputIntent == "queued_turn" && item.status.wire == "pending") }
                        is AssistantMessageItem -> item.messageId.takeIf { item.text.isNotBlank() }
                        else -> null
                    }
                }
                val shown = list.entries.filter { it.kind == EntryKind.User || it.kind == EntryKind.Prose }.mapNotNull { it.text?.messageId }
                assertEquals(messages, shown.filter { it in messages }, file.name)
                // A helper the agent started has a card of its own.
                val work = setOf("reasoning", "command_execution", "file_change", "file_search", "web_search", "dynamic_tool", "todo_list")
                val rows = (golden["rows"] as? kotlinx.serialization.json.JsonArray).orEmpty().map { it as kotlinx.serialization.json.JsonObject }
                val steps = rows.map { it.getValue("item") as kotlinx.serialization.json.JsonObject }
                    .filter { (it["type"] as kotlinx.serialization.json.JsonPrimitive).content in work }
                    .map { (it["id"] as kotlinx.serialization.json.JsonPrimitive).content }
                assertEquals(steps, list.entries.flatMap { e -> e.steps.map { it.id } }, file.name)
            }
        }
    }

    @Test
    fun `every item type of the protocol has its form`() {
        val view = GoldenReader().view(Goldens.views(Goldens.file("every-item-snapshot")).last())
        val list = timeline().apply(view, listOf(ViewChange.EVERYTHING)).list
        val lines = list.entries.map { e ->
            when (val b = e.blocks.first()) {
                is WorkBlock -> "Work " + e.steps.joinToString(", ") { "${it.kind} ${it.label}" }
                is NoteBlock -> "${e.kind} ${b.mark} ${b.words}"
                is HandoffBlock -> "${e.kind} Handoff ${b.ends.from.joinToString { it.model }} → ${b.ends.to.model}"
                is UnsupportedBlock -> "Unsupported"
                is AgentBlock -> "Agent ${b.agent.title} ${b.agent.status}"
                else -> "${e.kind} ${e.blocks.size}"
            }
        }
        assertEquals(EXPECTED.trim().lines(), lines)
    }

    @Test
    fun `an unknown type is a neutral row and nothing else suffers`() {
        val rows = listOf(Make.user("1", "Look"), Make.row(Make.item("telepathy", "2", "title" to "A thought")), Make.agent("3", "Done"))
        val list = timeline().apply(TestView(rows), listOf(ViewChange.EVERYTHING)).list
        assertEquals(listOf(EntryKind.User, EntryKind.Unsupported, EntryKind.Prose), list.entries.map { it.kind })
        assertEquals("A thought", (list.entries[1].blocks[0] as UnsupportedBlock).name)
    }

    private companion object {
        val EXPECTED = """
Note Bell Done
User Session New session
Prose 1
Work Think Thinking about tides
Plan Plan Proposed plan
Work Plan Plan updated
Note Question Asked Which scope?
Work Edit b.ts, Run ls -la, Search tide, Web tides
Note Info Asked for approval Run it?
Note Stop Stopped
Note Info Sign in needed
Note Warning Provider recovered (1/3 retry): Limit reached
Note Compact Context compacted 9K → 900 tokens
Note Handoff tern-fast → tern-slow
Note Fork Thread forked
Note Thread Thread created
Note Lock Token pending
Note Link Link VPS linked
Note Mail Feedback for the T3 team pending
Note Handoff Move this thread to VPS
Agent Prompt of sub-1 Completed
Work Tool Lookup
"""
    }
}
