package dev.terncode.feature.composer

import dev.terncode.design.text.PlainText
import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.HAS_NOT_LEFT
import dev.terncode.feature.composer.model.MAY_HAVE_ARRIVED
import dev.terncode.feature.composer.model.ApprovalKind
import dev.terncode.feature.composer.model.ApprovalOffer
import dev.terncode.feature.composer.model.ApprovalOption
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ChangedFile
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.FollowUp
import dev.terncode.feature.composer.model.GuardClock
import dev.terncode.feature.composer.model.Mention
import dev.terncode.feature.composer.model.MentionHits
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.RunActivity
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.SendChoice
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.model.Skill
import dev.terncode.feature.composer.model.SlashCommand
import dev.terncode.feature.composer.model.Suggestions
import dev.terncode.feature.composer.model.answerable
import dev.terncode.feature.composer.model.approvalTitle
import dev.terncode.feature.composer.model.kept
import dev.terncode.feature.composer.model.mentionOf
import dev.terncode.feature.composer.model.moreOptions
import dev.terncode.feature.composer.model.offersAllow
import dev.terncode.feature.composer.model.sendChoices
import dev.terncode.feature.composer.model.sendLine
import dev.terncode.feature.composer.model.sendMode
import dev.terncode.feature.composer.model.showsItself
import dev.terncode.feature.composer.model.wireText
import dev.terncode.feature.composer.search.Suggestion
import dev.terncode.feature.composer.search.suggestions
import dev.terncode.feature.composer.search.triggerAt
import dev.terncode.feature.inbox.model.commandFits
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuardClockTest {
    private var now = 1_000L
    private val guard = GuardClock()

    @Test fun `closed before it was ever seen`() {
        assertFalse(guard.accepts(Long.MAX_VALUE - 1))
        assertNull(guard.remaining(now))
    }

    @Test fun `a tap counts 250 ms after the buttons appeared, not a millisecond earlier`() {
        guard.appeared(now)
        assertFalse(guard.accepts(now))
        assertFalse(guard.accepts(now + 249))
        assertTrue(guard.accepts(now + 250))
        assertEquals(100, guard.remaining(now + 150))
        assertEquals(0, guard.remaining(now + 900))
    }

    @Test fun `moving starts it again`() {
        guard.appeared(now)
        guard.appeared(now + 200)
        assertFalse(guard.accepts(now + 250))
        assertTrue(guard.accepts(now + 450))
    }

    @Test fun `the finger's landing counts, not its lifting`() {
        guard.appeared(now)
        val down = now + 100 // held until long after
        assertFalse(guard.accepts(down))
    }

    @Test fun `closing lets nothing through`() {
        guard.appeared(now)
        guard.close()
        assertFalse(guard.accepts(now + 10_000))
    }
}

class SendRulesTest {
    @Test fun `what a tap does`() {
        assertEquals(SendMode.Start, sendMode(RunActivity()))
        assertEquals(SendMode.Queue, sendMode(RunActivity(running = true)))
        assertEquals(SendMode.Steer, sendMode(RunActivity(true, followUp = FollowUp.Steer)))
        assertEquals(SendMode.Queue, sendMode(RunActivity(true, canSteer = false, followUp = FollowUp.Steer)))
        assertEquals(SendMode.Start, sendMode(RunActivity(false, followUp = FollowUp.Steer)))
    }

    @Test fun `what a long press offers`() {
        assertEquals(emptyList<SendChoice>(), sendChoices(RunActivity()))
        assertEquals(listOf(SendChoice.Restart, SendChoice.Steer, SendChoice.Queue), sendChoices(RunActivity(true)))
        assertEquals(listOf(SendChoice.Restart, SendChoice.Queue), sendChoices(RunActivity(true, canSteer = false)))
    }

    @Test fun `a message that may have arrived cannot be edited`() {
        assertTrue(sendLine(SendState.NotDelivered)!!.edit)
        assertTrue(sendLine(SendState.NotSent)!!.edit)
        assertTrue(sendLine(SendState.Refused, "no")!!.edit)
        assertEquals("Refused: no", sendLine(SendState.Refused, "no")!!.text)
        assertFalse(sendLine(SendState.Refused, "no", canEdit = false)!!.edit || sendLine(SendState.NotDelivered, canEdit = false)!!.edit)
        assertEquals("Send again", sendLine(SendState.Unproven)!!.retry)
        // Dropped only where nobody can be asked, and never edited: it may have arrived.
        assertEquals(listOf(SendState.Unfindable, SendState.Unreadable), SendState.entries.filter { sendLine(it)?.discard == MAY_HAVE_ARRIVED })
        assertEquals(listOf(SendState.Waiting), SendState.entries.filter { sendLine(it)?.discard == HAS_NOT_LEFT })
        for (s in SendState.entries - SendState.Waiting - SendState.NotDelivered - SendState.NotSent - SendState.Refused) assertFalse(sendLine(s)?.edit == true, s.name)
        assertEquals("Not confirmed, retrying", sendLine(SendState.Retrying)?.text)
        assertNull(sendLine(SendState.Retrying)?.retry)
        assertEquals("Not delivered", sendLine(SendState.NotDelivered)?.text)
        // "Not delivered" is said of nothing else (decision 008, 1).
        assertEquals(1, SendState.entries.count { sendLine(it)?.text == "Not delivered" })
        assertNull(sendLine(SendState.Done))
    }
}

class MentionsTest {
    private val a = Mention("@a.kt", "[a.kt](src/a.kt)")
    private fun wire(text: String, vararg m: Mention) = wireText(Draft(text, m.toList()))

    @Test fun `whole words only`() {
        assertEquals("see [a.kt](src/a.kt).", wire("see @a.kt.", a))
        assertEquals("see @a.kts", wire("see @a.kts", a))
        assertEquals("([a.kt](src/a.kt))", wire("(@a.kt)", a))
        assertEquals("x@a.kt", wire("x@a.kt", a))
        assertEquals("@a.kt.bak [a.kt](src/a.kt)", wire("@a.kt.bak @a.kt", a))
    }

    @Test fun `in any order, each once`() {
        val b = Mention("@b.kt", "[b.kt](b.kt)")
        assertEquals("[b.kt](b.kt) and [a.kt](src/a.kt)", wire("@b.kt and @a.kt", a, b))
        assertEquals("[a.kt](src/a.kt) @a.kt", wire("@a.kt @a.kt", a))
        assertEquals("[a.kt](src/a.kt) [a.kt](src/a.kt)", wire("@a.kt @a.kt", a, a))
    }

    @Test fun `two files of one name keep apart`() {
        val second = mentionOf("a.kt", "test/a.kt", "[a.kt](test/a.kt)", listOf(a))
        assertEquals("@test/a.kt", second.shown)
        assertEquals("[a.kt](src/a.kt) [a.kt](test/a.kt)", wire("@a.kt @test/a.kt", a, second))
        assertEquals("@a.kt", mentionOf("a.kt", "src/a.kt", a.wire, listOf(a)).shown)
        assertEquals("@a.kt", mentionOf("a.kt", "src/a.kt", a.wire, emptyList()).shown)
    }

    @Test fun `an edited one is only text`() {
        assertEquals("@a.k", wire("@a.k", a))
        assertEquals(emptyList<Mention>(), kept("@a.k", listOf(a)))
        assertEquals(listOf(a), kept("x @a.kt", listOf(a)))
    }
}

class RequestRulesTest {
    private fun command(text: String) = ApprovalRequest("r", ApprovalKind.Command, text)

    @Test fun `titles`() {
        assertEquals("Run this command?", approvalTitle(command("ls")))
        assertEquals("Change 1 file?", approvalTitle(ApprovalRequest("r", ApprovalKind.FileChange, "", files = listOf(ChangedFile("a", 1, 0)))))
    }

    @Test fun `a command must show itself`() {
        for (ok in listOf("pnpm test --filter upload", "a \\\n  b\n\nc", "echo \"ü → 1\"")) assertTrue(showsItself(command(ok)), ok)
        for (bad in listOf(
            "", "  ", " ls", "ls ", "ls \nrm", "ls\n", "\nls", "ls\r\nrm", "a\tb", "ls ‮ fr- mr", "ls​-a", "ls א", "lś",
            "ls -a", "ls ㅤ", "ls⠀", "\u001b[8m", "ls \ud800", "ls  rm", "x".repeat(2_001),
        )) assertFalse(showsItself(command(bad)), bad.take(20).map { it.code.toString(16) }.joinToString(" "))
    }

    @Test fun `files must all stand on the card`() {
        fun files(vararg paths: String) = showsItself(ApprovalRequest("r", ApprovalKind.FileChange, "", files = paths.map { ChangedFile(it, 1, 1) }))
        assertTrue(files("src/a.ts", "b", "c", "d"))
        assertFalse(files("a", "b", "c", "d", "e"))
        assertFalse(files())
        assertFalse(files("src/‮ts.a"))
    }

    @Test fun `the provider's own choices`() {
        val once = ApprovalOption(Decision.Accept, "Allow once")
        val always = ApprovalOption(Decision.AcceptAlways, "Always", "Writes a rule")
        val no = ApprovalOption(Decision.Decline, "No")
        val r = command("ls").copy(offer = ApprovalOffer(listOf(once, always, no)))
        assertEquals(listOf(always), moreOptions(r, true))
        assertTrue(offersAllow(r))
        assertFalse(offersAllow(r.copy(offer = ApprovalOffer(listOf(always, no)))))
        assertEquals(listOf(Decision.AcceptForSession), moreOptions(command("ls"), true).map { it.decision })
        // T3's own label, whatever is asked: nothing is said about how far it reaches.
        for (k in ApprovalKind.entries) assertEquals(ApprovalOption(Decision.AcceptForSession, "Allow session"), moreOptions(ApprovalRequest("r", k, "ls"), true).single())
    }
}

class MoreOptionsTest {
    private val cancel = ApprovalOption(Decision.Cancel, "Stop")
    private val session = ApprovalOption(Decision.AcceptForSession, "This session")
    private val r = ApprovalRequest("r", ApprovalKind.Command, "ls", offer = ApprovalOffer(listOf(session, cancel)))

    @Test fun `what is not whole in sight cannot be allowed from the overflow either`() {
        assertEquals(listOf(session, cancel), moreOptions(r, true))
        assertEquals(listOf(cancel), moreOptions(r, false))
        assertEquals(emptyList<ApprovalOption>(), moreOptions(r.copy(offer = ApprovalOffer()), false))
    }

    @Test fun `nothing where an answer may be on its way or nobody listens`() {
        assertEquals(emptyList<ApprovalOption>(), moreOptions(r.copy(answered = AnswerState.Unknown), true))
        assertEquals(emptyList<ApprovalOption>(), moreOptions(r.copy(offer = ApprovalOffer(live = false)), true))
        assertTrue(answerable(r.copy(answered = AnswerState.NotSent)))
    }
}

class PlainTextTest {
    /** The inbox has a check of its own until it uses this one: both must say the same about every character. */
    @Test fun `the same as the inbox for every character`() {
        for (c in 0..0x10FFFF) {
            val s = "a" + String(Character.toChars(c)) + "b"
            assertEquals(commandFits(s, Float.MAX_VALUE) { 1f }, PlainText.lineShowsItself(s), "U+%04X".format(c))
        }
        for (s in listOf("", " ", " a", "a ", "a b")) assertEquals(commandFits(s, Float.MAX_VALUE) { 1f }, PlainText.lineShowsItself(s), "'$s'")
    }

    private fun named(s: String) = PlainText.parts(s).joinToString("") { if (it.named) "<${it.text}>" else it.text }

    @Test fun `what is not seen has a name`() {
        assertEquals("a<\\b\\e>[2K<U+0000>", named("a\b\u001b[2K\u0000"))
        assertEquals("a<U+202E>b<U+200B>", named("a‮b​"))
        assertEquals("ls<␣␣>", named("ls  "))
        assertEquals("a b", named("a b"))
        assertEquals("<U+E0041>", named("󠁁"))
        assertEquals("x<U+D800>", named("x\ud800"))
        assertEquals("", named(""))
        // Nothing is lost: what is not named is the text itself.
        assertEquals("git commit -m 'café 漢字'", named("git commit -m 'café 漢字'"))
    }
}

class SuggestTest {
    private val skills = listOf(Skill("review-pr", "Review PR", "Reads a pull request"), Skill("deploy", enabled = false), Skill("own", userInvocable = false))
    private val commands = listOf(
        SlashCommand("model", "Switch model", anywhere = true), SlashCommand("compact", "Shorten"), SlashCommand("review", "Review"), SlashCommand("review-pr", "Shadowed"),
    )
    private val state = ComposerState(
        "t", run = RunSettings(ModelSelection("c", "m")),
        suggest = Suggestions(commands, skills, MentionHits("ab", listOf(Suggestion.Thread("t", "About", "ref", "Thread")), listOf(Suggestion.Path("src/ab.kt", false)))),
    )

    private fun at(text: String) = suggestions(triggerAt(text, text.length), state).map { it.label }

    @Test fun `commands at the start of a message, the app's own anywhere`() {
        assertEquals(listOf("model", "compact", "review", "skill:review-pr"), at("/"))
        assertEquals(listOf("model", "skill:review-pr"), at("please /"))
        assertEquals(listOf("review", "skill:review-pr"), at("/rev"))
        assertEquals(listOf("skill:review-pr"), at("/skill:rev"))
        assertEquals(emptyList<String>(), at("/zzz"))
    }

    @Test fun `skills that a user may call`() {
        assertEquals(listOf("Review PR"), at("$"))
        assertEquals(listOf("Review PR"), at("\$pull"))
        assertEquals(emptyList<String>(), at("\$dep"))
    }

    @Test fun `threads before files, only for the word that is there`() {
        assertEquals(listOf("About", "ab.kt"), at("@ab"))
        assertEquals(emptyList<String>(), at("@abc"))
        assertEquals("src", suggestions(triggerAt("@ab", 3), state).last().about)
    }

    @Test fun `nothing without a word`() = assertEquals(emptyList<String>(), at("hello "))
}
