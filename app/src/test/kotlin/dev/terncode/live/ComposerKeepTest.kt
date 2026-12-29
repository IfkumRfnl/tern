package dev.terncode.live

import dev.terncode.feature.composer.model.KeptAnswer
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OptionSelection
import dev.terncode.feature.inbox.model.ThreadKey
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** T3's composer drafts keep the chips and the model picked for a thread across a process that dies. */
class ComposerKeepTest {
    @TempDir
    lateinit var folder: File

    private val key = ThreadKey("env", "t1")
    private val other = ThreadKey("elsewhere", "t2")
    private val record = buildJsonObject {
        put("kind", "review-comment")
        put("contextId", "c1")
    }

    @Test
    fun `chips and the picked model come back in a new process`() {
        val first = ComposerKeep(folder)
        val model = ModelSelection("claude", "sonnet", listOf(OptionSelection("effort", "high"), OptionSelection("fast", true)))
        first.contexts(key, listOf(ContextPiece("c1", "PR #4", record)))
        first.model(key, model)
        first.model(other, ModelSelection("codex", "gpt"))
        first.flush()
        val second = ComposerKeep(folder)
        assertEquals(listOf("c1" to "PR #4"), second[key].contexts.map { it.id to it.label })
        assertEquals(record, second[key].contexts.single().record)
        assertEquals(model, second[key].model)
        second.forget("env")
        second.flush()
        val third = ComposerKeep(folder)
        assertEquals(ComposerKeep.Kept(), third[key])
        assertEquals("gpt", third[other].model?.model)
    }

    @Test
    fun `answers put in and not sent come back in a new process, one with a key in it does not`() {
        val first = ComposerKeep(folder)
        val typed = KeptAnswer("Which one?", listOf("a"), "my words", own = true)
        first.answers(key, "r1", mapOf("q1" to typed, "q2" to KeptAnswer("Token?", custom = "never on the disk", own = true, isPrivate = true)))
        assertEquals(2, first[key].answers.getValue("r1").size)
        first.flush()
        assertTrue(folder.listFiles().orEmpty().none { "never on the disk" in it.readText() })
        val second = ComposerKeep(folder)
        assertEquals(mapOf("r1" to mapOf("q1" to typed)), second[key].answers)
        second.answers(key, "r1", emptyMap())
        second.flush()
        assertEquals(ComposerKeep.Kept(), ComposerKeep(folder)[key])
    }

    @Test
    fun `a desk that keeps them reads them lazily and forgets what was sent`() {
        val keep = ComposerKeep(folder)
        val desk = ContextDesk(keep)
        desk.add(key, ContextPiece("c1", "PR #4", record))
        keep.flush()
        assertEquals(1, ContextDesk(ComposerKeep(folder))[key].size)
        desk.take(key)
        keep.flush()
        assertEquals(0, ContextDesk(ComposerKeep(folder))[key].size)
        assertNull(ComposerKeep(folder)[key].model)
    }
}
