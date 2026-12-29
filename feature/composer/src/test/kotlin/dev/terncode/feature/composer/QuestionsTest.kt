// The cases of T3 Code packages/client-runtime/src/state/pendingUserInput.test.ts at 58a4e59.
package dev.terncode.feature.composer

import dev.terncode.feature.composer.model.DraftAnswer
import dev.terncode.feature.composer.model.Question
import dev.terncode.feature.composer.model.QuestionAnswer
import dev.terncode.feature.composer.model.QuestionChoice
import dev.terncode.feature.composer.model.QuestionRules
import dev.terncode.feature.composer.model.QuestionForm
import dev.terncode.feature.composer.model.allAnswers
import dev.terncode.feature.composer.model.isChoiceAnswer
import dev.terncode.feature.composer.model.isSelected
import dev.terncode.feature.composer.model.resolve
import dev.terncode.feature.composer.model.toggled
import dev.terncode.feature.composer.model.withCustom
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun one(text: String) = QuestionAnswer.One(text)
private fun many(vararg texts: String) = QuestionAnswer.Many(texts.toList())

class AnswerRulesTest {
    private val single = Question("scope", "What first?", choices = listOf(QuestionChoice("Orchestration-first"), QuestionChoice("Node.js")))
    private val native = Question(
        "result", "Which result?",
        choices = listOf(QuestionChoice("Result", value = " first\t"), QuestionChoice("Result", value = "second")),
        rules = QuestionRules(allowsOther = false),
    )

    @Test fun `an editor's text stays exact, also when it was cleared`() {
        val q = single.copy(rules = QuestionRules(initial = "  Proposed message\n"))
        for (text in listOf("  Proposed message\n", "  Edited message\n\n", " \n")) assertEquals(one(text), q.resolve(DraftAnswer(custom = text)))
        assertEquals(one(""), q.resolve(DraftAnswer(custom = "")))
        assertEquals(DraftAnswer(custom = ""), q.withCustom(DraftAnswer(listOf("Orchestration-first")), ""))
    }

    /** T3 e7a610766: a choice replaces the question's own answer, so the files attached to it are set aside, not sent with the choice. */
    @Test fun `files go with own words or alone, never with a choice`() {
        val picked = single.toggled(DraftAnswer(custom = "", files = 1), single.choices[1])
        assertTrue(single.isChoiceAnswer(single.resolve(picked.copy(files = 1))))
        assertFalse(single.isChoiceAnswer(single.resolve(DraftAnswer(custom = "see the picture", files = 1))))
        assertFalse(single.isChoiceAnswer(single.resolve(DraftAnswer(files = 1))), "files alone are the answer")
    }

    @Test fun `own words before a choice, unless only choices count`() {
        assertEquals(one("Keep it"), single.resolve(DraftAnswer(listOf("Orchestration-first"), "Keep it")))
        assertEquals(one("second"), native.resolve(DraftAnswer(listOf("second"), "Use another")))
        assertEquals(DraftAnswer(), native.withCustom(DraftAnswer(), "Other"))
        assertNull(allAnswers(listOf(native), mapOf("result" to DraftAnswer(custom = "Other"))))
        assertEquals(mapOf("result" to one("second")), allAnswers(listOf(native), mapOf("result" to DraftAnswer(listOf("second"), "stale"))))
    }

    @Test fun `labels do not stand for values`() {
        assertNull(native.resolve(DraftAnswer(listOf("Result", "unknown"))))
        assertEquals(one("Node.js"), single.resolve(DraftAnswer(listOf(" Node.js "))))
    }

    @Test fun `an optional text may stay empty`() {
        fun text(required: Boolean?) = Question("notes", "Notes?", rules = QuestionRules(required = required))
        assertEquals(one(""), text(false).resolve())
        assertEquals(one(""), text(false).resolve(DraftAnswer(custom = " ")))
        assertNull(text(null).resolve(DraftAnswer(custom = " ")))
        assertNull(text(true).resolve(DraftAnswer(custom = "")))
    }

    @Test fun `choices of one label are told apart`() {
        val q = native.copy(rules = native.rules.copy(multi = true))
        val first = q.toggled(DraftAnswer(), q.choices[0])
        val both = q.toggled(first, q.choices[1])
        assertEquals(mapOf("result" to many(" first\t", "second")), allAnswers(listOf(q), mapOf("result" to both)))
        assertEquals(mapOf("result" to many("second")), allAnswers(listOf(q), mapOf("result" to q.toggled(both, q.choices[0]))))
        assertTrue(q.isSelected(first, q.choices[0]))
        assertFalse(q.isSelected(first, q.choices[1]))
        assertSame(first, q.toggled(first, QuestionChoice("Result")))
    }

    @Test fun `nothing checked means none of these`() {
        val extras = Question("extras", "Which?", choices = listOf(QuestionChoice("Lint")), rules = QuestionRules(multi = true))
        assertEquals(mapOf("extras" to QuestionAnswer.Many(emptyList())), allAnswers(listOf(extras), emptyMap()))
        val needed = extras.copy(rules = QuestionRules(multi = true, required = true))
        assertNull(allAnswers(listOf(needed), emptyMap()))
    }

    /** T3 pendingUserInput.test.ts at 3c7d5356: "waits for the provider's minimum number of checked options" (attachments: Tern sends none with an answer). */
    @Test fun `waits for the provider's minimum number of checked options`() {
        val targets = Question("targets", "Where should the tests run?", "Targets", listOf(QuestionChoice("Web"), QuestionChoice("Desktop"), QuestionChoice("Mobile")), QuestionRules(multi = true, minSelections = 2))
        fun answers(q: Question, vararg picked: String, custom: String? = null) = allAnswers(listOf(q), mapOf("targets" to DraftAnswer(picked.toList(), custom)))
        assertEquals(mapOf("targets" to many()), answers(targets))
        assertNull(answers(targets, "Web"))
        assertEquals(mapOf("targets" to many("Web", "Mobile")), answers(targets, "Web", "Mobile"))
        val required = targets.copy(rules = targets.rules.copy(required = true))
        assertNull(answers(required, custom = "CI"))
        assertNull(answers(required, "Web"))
        assertNull(answers(required))
        assertEquals(mapOf("targets" to many("Web", "Desktop")), answers(required, "Web", "Desktop"))
    }

    @Test fun `an optional single choice left open is skipped`() {
        val optional = single.copy(rules = QuestionRules(required = false))
        assertEquals(emptyMap<String, QuestionAnswer>(), allAnswers(listOf(optional), emptyMap()))
        assertNull(allAnswers(listOf(optional, native), emptyMap()))
    }

    @Test fun `own words take the mark off a choice`() {
        val d = single.withCustom(single.toggled(DraftAnswer(), single.choices[0]), "mine")
        assertFalse(single.isSelected(d, single.choices[0]))
        assertEquals(DraftAnswer(listOf("Node.js"), ""), single.toggled(d, single.choices[1]))
        assertTrue(single.isSelected(single.withCustom(DraftAnswer(listOf("Node.js")), "  "), single.choices[1]))
    }
}

class QuestionFormTest {
    private val yesNo = listOf(QuestionChoice("Yes"), QuestionChoice("No"))
    private fun q(id: String, rules: QuestionRules = QuestionRules()) = Question(id, "$id?", choices = yesNo, rules = rules)
    private val multi = QuestionRules(multi = true)

    @Test fun `all questions at once, sent when each has its answer`() {
        val a = q("a")
        val b = q("b")
        val c = q("c", multi)
        var f = QuestionForm(listOf(a, b, c))
        assertNull(f.answers)
        f = f.toggle(b, yesNo[1]).toggle(a, yesNo[0])
        assertEquals(mapOf("a" to one("Yes"), "b" to one("No"), "c" to many()), f.answers) // T3: none of these
        f = f.toggle(c, yesNo[0]).toggle(c, yesNo[1]).toggle(a, yesNo[1])
        assertEquals(mapOf("a" to one("No"), "b" to one("No"), "c" to many("Yes", "No")), f.answers)
    }

    @Test fun `any number may be none, unless the provider wants one`() {
        val a = q("a", multi)
        val f = QuestionForm(listOf(a))
        assertEquals(mapOf("a" to many()), f.answers)
        // Chosen and taken back is nothing chosen.
        assertEquals(mapOf("a" to many()), f.toggle(a, yesNo[0]).toggle(a, yesNo[0]).answers)
        val needed = q("a", QuestionRules(multi = true, required = true))
        assertNull(QuestionForm(listOf(needed)).answers)
        assertEquals(mapOf("a" to many("Yes")), QuestionForm(listOf(needed)).toggle(needed, yesNo[0]).answers)
        assertNull(QuestionForm(listOf(q("a"))).answers)
    }

    @Test fun `an optional question may stay open`() {
        val open = q("a", QuestionRules(required = false))
        val b = q("b")
        assertEquals(mapOf("b" to one("Yes")), QuestionForm(listOf(open, b)).toggle(b, yesNo[0]).answers)
    }

    @Test fun `own words and choices take each other's place`() {
        val a = q("a")
        val f = QuestionForm(listOf(a)).toggle(a, yesNo[0]).write(a, " mine ")
        assertEquals(mapOf("a" to one("mine")), f.answers)
        assertFalse(a.isSelected(f.draft(a), yesNo[0]))
        val back = f.toggle(a, yesNo[1])
        assertEquals("", back.draft(a).custom)
        assertEquals(mapOf("a" to one("No")), back.answers)
    }

    @Test fun `a question with words of its own starts with them`() {
        val named = Question("name", "Branch?", rules = QuestionRules(initial = "lane-queue"))
        assertEquals(mapOf("name" to one("lane-queue")), QuestionForm(listOf(named)).answers)
        val closed = Question("x", "?", choices = yesNo, rules = QuestionRules(allowsOther = false, initial = "y"))
        assertNull(QuestionForm(listOf(closed)).draft(closed).custom)
    }
}

/** Question attachments: T3 apps/web/src/pendingUserInput.test.ts at 2fe9f932 ("advances past an unselected optional single choice"). */
class AnswerFilesTest {
    private val yesNo = listOf(QuestionChoice("true"), QuestionChoice("false"))

    @Test fun `an optional choice goes on unanswered, but not while its file uploads`() {
        val extras = Question("extras", "Include extras?", choices = yesNo, rules = QuestionRules(allowsOther = false, required = false))
        assertEquals(emptyMap<String, QuestionAnswer>(), allAnswers(listOf(extras), emptyMap()))
        assertNull(allAnswers(listOf(extras), mapOf("extras" to DraftAnswer(files = 1, blocked = true))))
    }

    @Test fun `files alone answer a question that takes own words`() {
        val notes = Question("notes", "Anything else?", choices = yesNo)
        assertNull(notes.resolve(DraftAnswer()))
        assertEquals(one(""), notes.resolve(DraftAnswer(files = 2)))
        assertNull(notes.resolve(DraftAnswer(files = 2, blocked = true)))
        assertNull(notes.copy(rules = QuestionRules(allowsOther = false, required = true)).resolve(DraftAnswer(files = 1)))
    }
}
