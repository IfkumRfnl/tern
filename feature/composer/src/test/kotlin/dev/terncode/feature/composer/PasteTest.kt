package dev.terncode.feature.composer

import dev.terncode.feature.composer.fake.FakeCatalog
import dev.terncode.feature.composer.fake.FakeComposerSource
import dev.terncode.feature.composer.fake.FakeNet
import dev.terncode.feature.composer.field.PastedText
import dev.terncode.feature.composer.model.ComposerState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PasteTest {
    private class Attaching(private val inner: RecordingHost = RecordingHost()) : ComposerHost by inner {
        var takes = true
        val pasted = ArrayList<Pair<String, String>>()
        override fun attachText(name: String, text: String, queued: String?) = takes.also { if (it) pasted += name to text }
    }

    /** T3: a paste of 32 KB or more is a file of the message; one the message cannot hold and nothing can take is refused. */
    @Test fun `a large paste becomes a file and one too long for the message is refused`() {
        val time = VirtualTime()
        val host = Attaching()
        val source = FakeComposerSource(ComposerState("t", run = FakeCatalog.defaults, models = FakeCatalog.models(), suggest = FakeComposerSource.suggest), time.scope, FakeNet.Good)
        val composer = ComposerControl(source, overlays(), host) { "id" }
        val large = "é".repeat(PastedText.THRESHOLD / 2)
        assertFalse(composer.pasted("short", exceeds = false))
        assertTrue(composer.pasted(large, exceeds = false))
        assertEquals(listOf("pasted-text.txt" to large), host.pasted)
        // Nothing takes it: words that fit go in as words, words that do not are refused.
        host.takes = false
        assertFalse(composer.pasted(large, exceeds = false))
        assertTrue(composer.pasted("x", exceeds = true))
        assertEquals("pasted-text-3.txt", PastedText.nextName(listOf("Pasted-Text.txt", "pasted-text-2.txt", "notes.txt")))
    }
}
