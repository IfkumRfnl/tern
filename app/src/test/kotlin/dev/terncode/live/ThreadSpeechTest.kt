package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ThreadSpeechTest {
    @Test
    fun `the speaker is silent on its first look and says each change once`() {
        val speaker = ThreadSpeaker()
        assertNull(speaker.heard(ActivityInput(null, null, null, false, false, "run-1" to "completed")))
        assertEquals("Working", speaker.heard(ActivityInput(null, null, null, false, true, "run-2" to "running")))
        assertNull(speaker.heard(ActivityInput(null, null, null, false, true, "run-2" to "running")))
        assertEquals("Needs approval", speaker.heard(ActivityInput("req-1", null, "req-1", false, true, "run-2" to "running")))
        assertNull(speaker.heard(ActivityInput(null, null, null, false, true, "run-2" to "running")))
        assertEquals("Done", speaker.heard(ActivityInput(null, null, null, false, false, "run-2" to "completed")))
        speaker.forget()
        assertNull(speaker.heard(ActivityInput(null, null, null, false, false, "run-2" to "failed")))
    }
}
