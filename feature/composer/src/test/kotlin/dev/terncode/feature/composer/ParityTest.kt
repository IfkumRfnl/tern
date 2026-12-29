package dev.terncode.feature.composer

import dev.terncode.feature.composer.fake.FakeRequests
import dev.terncode.feature.composer.field.PastedKeys
import dev.terncode.feature.composer.field.SpokenWords
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ForkCommand
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.ThreadSide
import dev.terncode.feature.composer.search.TriggerKind
import dev.terncode.feature.composer.search.triggerAt
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.composer.fake.FakeCatalog
import dev.terncode.feature.composer.fake.FakeComposerSource
import dev.terncode.feature.composer.fake.FakeNet
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.GivenBack
import dev.terncode.feature.composer.request.RequestControl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What T3's composer learned between 21d4f770e and bd8b92385, where a mistake sends, shows or loses the wrong thing. */
class ParityTest {
    // Made up here, in the shape of a key and never one.
    private val key = "gh" + "p_" + "ABc1".repeat(9)

    @Test fun `a pasted key is found whole, and nothing else is taken for one`() {
        val paste = checkNotNull(PastedKeys.inEdit("use  please", "use $key please"))
        assertEquals(key, paste.keys.single().value)
        assertEquals("GITHUB_TOKEN", paste.keys.single().name)
        assertEquals("use  please", "use $key please".replaceRange(paste.start, paste.end, paste.rest))
        assertEquals("MY_TOKEN", PastedKeys.of("export MY_TOKEN=\"$key\"")?.name)
        assertNull(PastedKeys.of("VITE_TOKEN=$key"), "published by its owner already")
        assertNull(PastedKeys.of("sk-learn-is-a-library-with-a-long-name"))
        assertNull(PastedKeys.inEdit("", "https://example.com/a/rather/long/path?with=words"))
    }

    @Test fun `a message names the file of a secret, and only such a file`() {
        val file = "/home/u/.t3/secrets/files/" + "0a".repeat(16)
        assertEquals(listOf("API_KEY"), PastedKeys.names("Use ${PastedKeys.reference("API_KEY", file)} now"))
        assertEquals(emptyList<String>(), PastedKeys.names("Use ${PastedKeys.reference("API_KEY", "/etc/passwd")} now"))
        assertNotNull(PastedKeys.problem("API_KEY", listOf("API_KEY")))
        assertNotNull(PastedKeys.problem(key, emptyList()), "the key itself typed as its name")
        assertEquals("API_KEY_2", PastedKeys.unique("API_KEY", setOf("API_KEY")))
    }

    @Test fun `money, times and lines of a file ask for nothing, a colon names a skill`() {
        fun at(text: String) = triggerAt(text, text.length)
        for (text in listOf("costs $5", "about $1,000+", "$20/month", "$3/$15", "at 10:30", "see https://x.y", "@table.tsx:266-271")) assertNull(at(text), text)
        val skill = checkNotNull(at("then :rev"))
        assertTrue(skill.expands)
        assertEquals(Triple(TriggerKind.Skill, "rev", 5), Triple(skill.kind, skill.query, skill.start))
        assertFalse(checkNotNull(at("then \$rev")).expands)
        assertEquals("src/a", at("(@src/a")?.query)
    }

    @Test fun `dictated words part from the words beside them, where the script parts words`() {
        assertEquals(" and more", SpokenWords.fitted("and more", "First.", ""))
        assertEquals("and more ", SpokenWords.fitted("and more", "", "words"))
        assertEquals("and", SpokenWords.fitted("and", "one ", " two"))
        assertEquals("世界", SpokenWords.fitted("世界", "你好", ""))
    }

    @Test fun `fork is done and not sent, and keeps the words where there is nothing to fork from`() {
        val rig = Rig { it.copy(suggest = it.suggest.copy(commands = it.suggest.commands + ForkCommand)) }
        rig.type("/fork")
        rig.composer.send()
        assertEquals(1, rig.heard<ComposerAction.ForkLatest>().size)
        assertTrue(rig.host.sent.isEmpty())
        assertEquals("", rig.composer.text.text.toString())
        val none = Rig { it.copy(suggest = it.suggest.copy(commands = it.suggest.commands.filter { c -> c.name != "fork" })) }
        none.type("/fork")
        none.composer.send()
        assertTrue(none.host.sent.isEmpty())
        assertEquals("/fork", none.composer.text.text.toString())
    }

    @Test fun `what was typed for a question that closed unanswered comes back to the draft, once`() {
        val rig = Rig { it.copy(thread = ThreadSide(request = FakeRequests.named("questions"))) }
        val r = rig.requests.shown as QuestionsRequest
        rig.type("my draft")
        rig.requests.changed()
        rig.requests.write(r, r.questions.first(), "typed for it")
        rig.source.change { it.copy(thread = it.thread.copy(request = null, unanswered = setOf(r.id))) }
        rig.requests.closed(setOf(r.id))
        rig.requests.closed(setOf(r.id))
        val text = rig.composer.text.text.toString()
        assertTrue(text.startsWith("my draft"), text)
        assertEquals(1, text.split("typed for it").size - 1, text)
        assertEquals(1, rig.heard<ComposerAction.ReturnFiles>().size)
    }

    @Test fun `answers are there again when the thread is, and reach the draft when it closed meanwhile`() {
        val rig = Rig { it.copy(thread = ThreadSide(request = FakeRequests.named("questions"))) }
        val r = rig.requests.shown as QuestionsRequest
        val q = r.questions.first()
        rig.requests.write(r, q, "typed for it")
        rig.requests.keep()
        val back = RequestControl(rig.composer)
        assertEquals("typed for it", back.form(r).draft(q).custom)
        // Left again; it closes while nobody looks, so the next screen never sees the request.
        rig.source.change { it.copy(thread = it.thread.copy(request = null, unanswered = setOf(r.id))) }
        rig.composer.store.refresh()
        val late = RequestControl(rig.composer)
        late.changed()
        late.closed(setOf(r.id))
        assertEquals("typed for it", rig.composer.text.text.toString())
        assertTrue(rig.composer.state.thread.answers.isEmpty())
        val key = back.form(r).write(q, "use $key now").keep().getValue(q.id)
        assertTrue(key.isPrivate)
    }

    @Test fun `a key pasted for a waiting card leaves the words, and never reaches the saved draft`() {
        val time = VirtualTime()
        var given: String? = null
        val host = object : ComposerHost by RecordingHost() {
            override fun fillSecret(value: String, taken: () -> Unit): Boolean {
                given = value
                after = taken
                return true
            }
            var after: () -> Unit = {}
        }
        val source = FakeComposerSource(ComposerState("t", run = FakeCatalog.defaults, models = FakeCatalog.models(), suggest = FakeComposerSource.suggest), time.scope, FakeNet.Good)
        val composer = ComposerControl(source, overlays(), host) { "id" }
        composer.text.set("before $key")
        composer.keysPasted(checkNotNull(PastedKeys.inEdit("before ", "before $key")), "before $key")
        composer.saveDraft()
        // Words that come back meanwhile are saved with the draft: they wait.
        source.change { it.copy(thread = it.thread.copy(given = GivenBack("m", Draft("returned")))) }
        composer.store.refresh()
        composer.takeGiven()
        assertTrue(source.heard.none { it is ComposerAction.SaveDraft })
        host.after()
        assertEquals(key, given)
        assertEquals("returned\n\nbefore ", composer.text.text.toString())
        assertTrue(source.heard.filterIsInstance<ComposerAction.SaveDraft>().none { key in it.draft.text })
    }

    @Test fun `a new thread starts with a model that is shown, of a provider that can run`() {
        fun provider(id: String, auth: String) = """{"instanceId":"$id","driver":"codex","enabled":true,"installed":true,"status":"ready","auth":{"status":"$auth"},"models":[{"slug":"old","name":"Old","isLegacy":true},{"slug":"a","name":"A"},{"slug":"b","name":"B"}],"slashCommands":[],"skills":[]}"""
        fun catalog(set: String) = ServerCatalog.EMPTY.after(
            ServerCatalog.parse("""{"type":"snapshot","config":{"providers":[${provider("out", "unauthenticated")},${provider("in", "authenticated")}],"settings":{"providerModelPreferences":{"in":{"hiddenModels":["a"]}},"defaultModelSelection":$set}}}"""),
        )
        for (set in listOf("""{"instanceId":"out","model":"b"}""", """{"instanceId":"in","model":"a"}""", """{"instanceId":"in","model":"old"}""")) {
            assertEquals(ModelKey("in", "b"), catalog(set).defaults.model.key, set)
        }
        assertFalse(catalog("null").startsWith(ModelKey("out", "a")))
    }
}
