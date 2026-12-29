package dev.terncode.live

import dev.terncode.feature.inbox.model.UndoStep
import dev.terncode.feature.composer.sync.ServerCatalog
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

/** Undo of a settle sends what T3 sends: the old Active anchor, the pin with its order, and no snooze that has run out. */
class InboxRestoreTest {
    @Test
    fun `the undo of a settle puts back the anchor and the pin, and leaves out an expired snooze`() {
        val now = Instant.parse("2026-12-06T12:00:00Z").toEpochMilli()
        val plan = listOf(UndoStep.Unsettle(null, known = true), UndoStep.Pin("a0", known = true), UndoStep.Snooze("2026-12-06T11:00:00Z"))
        val steps = InboxRestore.steps("t1", plan, now)
        assertEquals(listOf("thread.unsettle", "thread.pin"), steps.map { it.type })
        val unsettle = ServerCatalog.parse(steps[0].body("c1"))
        assertEquals(JsonNull, unsettle["restoreUnsettledAt"], "a known empty anchor is sent as null, not left out")
        assertEquals(JsonPrimitive("a0"), ServerCatalog.parse(steps[1].body("c2"))["orderKey"])
    }
}
