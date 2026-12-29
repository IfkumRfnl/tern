package dev.terncode.shell

import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.MAY_HAVE_ARRIVED
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.model.ThreadSide
import dev.terncode.feature.thread.view.SendMark
import dev.terncode.feature.thread.view.SendTone
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What a thread says under a message, of what its composer knows about it. */
class SendLinesTest {
    private fun line(state: SendState, note: String = "") = ThreadComposer(
        "t",
        object : ComposerSource {
            override val state = MutableStateFlow(
                ComposerState("x", run = RunSettings(ModelSelection("a", "b"), Access.Ask), thread = ThreadSide(outgoing = listOf(OutgoingMessage("m", Draft("words"), state = state, note = note)))),
            )

            override fun dispatch(action: ComposerAction) = Unit
        },
    ).outgoing.value.single().line

    @Test
    fun `dropping is offered only where nobody can be asked, and never without the warning`() {
        for (s in SendState.entries) assertEquals(s == SendState.Unfindable || s == SendState.Unreadable, line(s)?.discard == MAY_HAVE_ARRIVED, s.name)
        assertEquals(MAY_HAVE_ARRIVED, line(SendState.Unfindable)!!.discard)
        assertTrue("may have been delivered" in MAY_HAVE_ARRIVED)
        for (s in listOf(SendState.Unfindable, SendState.Unreadable, SendState.Unknown, SendState.Retrying, SendState.Unproven)) assertTrue(line(s)!!.edit.not(), s.name)
    }

    @Test
    fun `tone, mark and words`() {
        assertEquals(SendTone.Warning to SendMark.Retrying, line(SendState.Unknown)!!.let { it.tone to it.mark })
        assertEquals(SendTone.Bad to SendMark.Failed, line(SendState.Refused, "no")!!.let { it.tone to it.mark })
        assertEquals("Refused: no", line(SendState.Refused, "no")!!.text)
        assertEquals("Not delivered", line(SendState.NotDelivered)!!.text)
        assertNull(line(SendState.Done))
    }
}
