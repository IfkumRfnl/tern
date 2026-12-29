package dev.terncode.live

import dev.terncode.feature.inbox.model.RowGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GroupOrdersTest {
    /** The machine compares `expectedGroup`: left out, a change made elsewhere would be overwritten. */
    @Test
    fun `a group is set and left with what the thread was in`() {
        val group = RowGroup("g", "Pier work")
        assertEquals("""{"type":"thread.group.set","commandId":"c","threadId":"t","group":{"id":"g","name":"Pier work"},"expectedGroup":null}""", GroupOrders.json("c", "t", group, null))
        assertEquals("""{"type":"thread.group.set","commandId":"c","threadId":"t","group":null,"expectedGroup":{"id":"g","name":"Pier work"}}""", GroupOrders.json("c", "t", null, group))
    }
}
