package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.AskingChild
import dev.terncode.feature.thread.model.BackgroundList
import dev.terncode.feature.thread.model.BackgroundWork
import dev.terncode.feature.thread.model.Lifecycle
import dev.terncode.feature.thread.model.LifecycleFacts
import dev.terncode.feature.thread.model.LineOrder
import dev.terncode.feature.thread.model.WatchedPull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

/** The lines that close a thread offer the action its state needs, and only while that state holds. */
class LifecycleTest {
    private val now = Instant.parse("2026-04-10T12:00:00.000Z").toEpochMilli()
    private fun orders(f: LifecycleFacts) = Lifecycle.lines(f, now).map { it.order }

    @Test
    fun `each state has its action, and a wake the user has seen is gone`() {
        val past = now - 2 * 3_600_000L
        assertEquals(listOf(LineOrder.Wake), orders(LifecycleFacts(snoozed = true, snoozedUntil = now + 60_000)))
        assertEquals(listOf(LineOrder.Unsettle), orders(LifecycleFacts(settled = true)))
        assertEquals(listOf(LineOrder.Dismiss), orders(LifecycleFacts(snoozedUntil = past)))
        assertEquals(emptyList<LineOrder>(), orders(LifecycleFacts(snoozedUntil = past, lastVisitedAt = past + 1)))
        assertEquals(emptyList<LineOrder>(), orders(LifecycleFacts(snoozed = true, snoozedUntil = now + 60_000, limitOwnsSnooze = true)), "the usage-limit card has its Wake now")
    }

    @Test
    fun `background work comes first with its Stop`() {
        val work = listOf(BackgroundWork("a", "command", "ls"), BackgroundWork("b", "subagent", "Review"))
        val lines = Lifecycle.lines(LifecycleFacts(settled = true, background = work), now)
        assertEquals(listOf(LineOrder.StopBackground, LineOrder.Unsettle), lines.map { it.order })
        assertEquals("Waiting on 1 subagent and 1 command", lines[0].label)
    }

    @Test
    fun `work that waits on the user has a line of its own, and one line has Stop`() {
        val unlock = BackgroundWork("u", "command", "Unlock the phone", awaited = true, needsUser = true)
        val alone = Lifecycle.lines(LifecycleFacts(background = listOf(unlock)), now).single()
        assertEquals("Waiting on you · Unlock the phone" to "Stop", alone.label to alone.action)
        val both = Lifecycle.lines(LifecycleFacts(background = listOf(BackgroundWork("a", "command", "ls"), unlock)), now)
        assertEquals(listOf("Waiting on you · Unlock the phone" to "", "Running · ls" to "Stop"), both.map { it.label to it.action })
    }

    @Test
    fun `the sheet puts what asks and what is stuck first`() {
        val tasks = listOf(
            BackgroundWork("a", "subagent", "Read the docs", childThreadId = "one"), BackgroundWork("b", "subagent", "Fix the build", childThreadId = "two"),
            BackgroundWork("c", "command", null, command = "npm run dev"),
            BackgroundWork("pull-request-watch:example.com/pier/tide#4", "monitor", "Watching pull request #4"),
            BackgroundWork("pull-request-watch:example.com/pier/tide#5", "monitor", "Watching pull request #5"),
        )
        val pulls = listOf(4 to "passing", 5 to "failing").map { (n, checks) ->
            WatchedPull(WatchedPull.taskId("Example.com", "Pier/Tide", n), "Pull $n", checks = checks, priority = WatchedPull.priorityOf(true, false, null, checks, false))
        }
        val list = BackgroundList.of(tasks, emptyList(), emptyList(), listOf(AskingChild("two", "Fix the build", approval = true, sideChat = false)), pulls)
        assertEquals(listOf("Fix the build" to "Open approval", "Read the docs" to null), list.agents.map { it.title to it.status })
        assertEquals(null to "npm run dev", list.work.single().let { it.title to it.command })
        assertEquals(listOf("Pull 5", "Pull 4"), list.pulls.map { it.title })
    }
}
