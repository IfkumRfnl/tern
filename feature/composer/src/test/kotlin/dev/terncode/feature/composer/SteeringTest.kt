// Ported from T3 Code packages/client-runtime/src/state/composerDispatch.test.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer

import dev.terncode.feature.composer.model.FollowUp
import dev.terncode.feature.composer.model.RunActivity
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.model.SteerMessage
import dev.terncode.feature.composer.model.compactionBlocksSteering
import dev.terncode.feature.composer.model.isCompactionCommand
import dev.terncode.feature.composer.model.sendMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SteeringTest {
    private fun during(text: String?, attachments: Int = 0, steersDuringCompaction: Boolean = true) = compactionBlocksSteering(
        compactCommandIsActive = false,
        compactionRunning = true,
        steersDuringCompaction = steersDuringCompaction,
        runMessageId = "user",
        hasRun = true,
        messages = (if (text == null) emptyList() else listOf(SteerMessage("user", text, attachments))) + SteerMessage("later", "/compact"),
    )

    @Test
    fun `blocks steering for explicit compaction, and for automatic compaction unless the provider takes steers then`() {
        for (text in listOf("/compact", "  /COMPACT  ", "/compact keep the debugging notes")) assertTrue(during(text), text)
        for (text in listOf("Read the code", "/compactify", "please /compact", null)) assertFalse(during(text), text.toString())
        assertFalse(during("/compact", attachments = 1))
        assertTrue(during("Read the code", steersDuringCompaction = false))
        assertTrue(compactionBlocksSteering(true, false, true, null, hasRun = false, messages = emptyList()))
        assertFalse(compactionBlocksSteering(false, false, false, "user", hasRun = true, messages = listOf(SteerMessage("user", "/compact"))))
    }

    @Test
    fun `a compaction command is only the bare command without files`() {
        assertTrue(isCompactionCommand(" /Compact ", 0))
        assertFalse(isCompactionCommand("/compact now", 0))
        assertFalse(isCompactionCommand("/compact", 1))
    }

    @Test
    fun `send queues while the run cannot take a steer, whatever the setting`() {
        assertEquals(SendMode.Queue, sendMode(RunActivity(true, canSteer = false, followUp = FollowUp.Steer)))
        assertEquals(SendMode.Steer, sendMode(RunActivity(true, canSteer = true, followUp = FollowUp.Steer)))
        assertEquals(SendMode.Start, sendMode(RunActivity(false, canSteer = false, followUp = FollowUp.Steer)))
    }
}
