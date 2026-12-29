package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.LastMessage
import dev.terncode.feature.thread.model.LastMessage.Step
import dev.terncode.feature.thread.view.Earlier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LastMessageTest {
    private val more = Earlier(more = true)
    private val loading = Earlier(more = true, loading = true)

    @Test
    fun `it fetches once and lands once, and a touch, a failure or no message leaves the thread at its end`() {
        fun opened() = LastMessage(true).also {
            assertEquals(Step.Stay, it.seen(null, "w9", false, more))
            assertEquals(Step.Load, it.seen(null, "w9", true, more))
            // An answer that streams meanwhile asks for nothing.
            assertEquals(Step.Stay, it.seen(null, "w9", true, more))
            assertEquals(Step.Stay, it.seen(null, "w9", true, loading))
        }
        opened().let {
            assertEquals(Step.Land, it.seen("mine", "w1", true, more))
            assertEquals(Step.Stay, it.seen("next", "w1", true, more))
        }
        opened().let {
            it.touched()
            assertEquals(Step.Stay, it.seen("mine", "w1", true, more))
        }
        opened().let {
            assertEquals(Step.Stay, it.seen(null, "w9", true, Earlier(more = true, error = "No")))
            assertEquals(Step.Stay, it.seen(null, "w9", true, more))
            assertEquals(Step.Stay, it.seen("mine", "w1", true, more))
        }
        assertEquals(Step.Stay, LastMessage(false).seen(null, "w9", true, more))
    }
}
