// The cases of T3 Code packages/shared/src/model.test.ts and packages/client-runtime/src/modelTraits.test.ts at 58a4e59.
package dev.terncode.feature.composer

import dev.terncode.feature.composer.model.DEFAULT_VARIANT_CHOICE
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OptionChoice
import dev.terncode.feature.composer.model.OptionRole
import dev.terncode.feature.composer.model.OptionSelection
import dev.terncode.feature.composer.model.OptionValue
import dev.terncode.feature.composer.model.SelectOption
import dev.terncode.feature.composer.model.ToggleOption
import dev.terncode.feature.composer.model.UnknownOption
import dev.terncode.feature.composer.model.currentLabel
import dev.terncode.feature.composer.model.currentValue
import dev.terncode.feature.composer.model.describe
import dev.terncode.feature.composer.model.effortOf
import dev.terncode.feature.composer.model.explicitSelections
import dev.terncode.feature.composer.model.pickable
import dev.terncode.feature.composer.model.sameSelection
import dev.terncode.feature.composer.model.withOption
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OptionsTest {
    private val codex = listOf(
        SelectOption(
            "reasoningEffort", "Reasoning",
            listOf(OptionChoice("xhigh", "Extra High"), OptionChoice("high", "High", isDefault = true)), "high",
        ),
        ToggleOption("fastMode", "Fast Mode"),
    )
    private val claude = listOf(
        SelectOption(
            "effort", "Reasoning", listOf(OptionChoice("high", "High", isDefault = true), OptionChoice("xhigh", "Extra High")),
        ),
        ToggleOption("ultracode", "Ultracode"),
    )

    @Test fun `what is sent is only what was chosen`() {
        val fast = listOf(OptionSelection("fastMode", true))
        assertEquals(emptyList<OptionSelection>(), explicitSelections(describe(codex, fast), emptyList()))
        assertEquals(fast, explicitSelections(describe(codex, fast), fast))
    }

    @Test fun `an old Ultracode effort is Extra High with the toggle`() {
        val legacy = listOf(OptionSelection("effort", "ultracode"))
        assertEquals(
            listOf(OptionSelection("effort", "xhigh"), OptionSelection("ultracode", true)),
            explicitSelections(describe(claude, legacy), legacy),
        )
    }

    @Test fun `selections compare without regard to order`() {
        val a = ModelSelection("codex", "gpt-5.4", listOf(OptionSelection("reasoningEffort", "high"), OptionSelection("fastMode", true)))
        assertTrue(sameSelection(a, a.copy(options = a.options.reversed())))
        assertFalse(sameSelection(a, a.copy(options = listOf(OptionSelection("fastMode", true), OptionSelection("reasoningEffort", "medium")))))
        assertFalse(sameSelection(a, a.copy(instanceId = "codex-work")))
        assertFalse(sameSelection(a, a.copy(options = a.options.take(1))))
    }

    private val ling = ModelSelection("opencode", "ling")
    private fun told(value: String, id: String = "variant") = ling.copy(options = listOf(OptionSelection(id, value)))
    private val variant = SelectOption(
        "variant", "Reasoning", listOf(OptionChoice("none", "None"), OptionChoice("thinking", "Thinking")),
    )

    @Test fun `reports show without becoming a choice`() {
        assertEquals("Default", currentLabel(variant, ling, told("default")))
        assertEquals("Thinking", currentLabel(variant, ling, told("thinking")))
        assertEquals("None", currentLabel(variant.copy(current = "none"), told("none"), told("default")))
        assertEquals(emptyList<OptionSelection>(), explicitSelections(listOf(variant), emptyList()))
        assertEquals("Unknown", currentLabel(variant, ling))
        val effort = variant.copy(id = "effort", current = "default")
        assertNull(currentLabel(effort, ling))
        assertNull(currentLabel(effort, ling, told("default", "effort").copy(model = "other")))
        assertEquals("Default", currentLabel(effort, ling, told("default", "effort")))
        assertEquals("Unknown", currentLabel(variant.copy(current = "thinking"), ling))
    }

    @Test fun `the catalog's own Default shows while no variant is chosen`() {
        val d = variant.copy(choices = listOf(OptionChoice(DEFAULT_VARIANT_CHOICE, "Default")) + variant.choices, current = DEFAULT_VARIANT_CHOICE)
        assertEquals(OptionValue.Text(DEFAULT_VARIANT_CHOICE), currentValue(d, ling))
        assertEquals("Default", currentLabel(d, ling))
        assertEquals("Thinking", currentLabel(d, ling, told("thinking")))
    }

    @Test fun `a report about another model, instance or a chosen option is nothing`() {
        for (s in listOf(ling.copy(model = "other"), ling.copy(instanceId = "other"), told("none"))) {
            assertEquals("Unknown", currentLabel(variant, s, told("default")))
        }
    }

    @Test fun `no level is made up`() {
        fun thinking(current: String?, default: String?) = describe(
            listOf(SelectOption("thinking", "Thinking", listOf("low", "high", "max").map { OptionChoice(it, it, isDefault = it == default) }, current)),
            emptyList(),
        ).single()
        assertNull(currentValue(thinking(null, null)))
        assertEquals(OptionValue.Text("high"), currentValue(thinking(null, "high")))
        assertEquals(OptionValue.Text("low"), currentValue(thinking("low", null)))
        assertEquals(OptionValue.Text("max"), currentValue(thinking("max", "high")))
    }

    @Test fun `a value that is not offered falls back, a prompt level becomes the default`() {
        val d = SelectOption(
            "effort", "Reasoning",
            listOf(OptionChoice("low", "Low"), OptionChoice("high", "High", isDefault = true), OptionChoice("ultrathink", "Ultrathink")),
            current = "low", promptInjected = listOf("ultrathink"),
        )
        fun now(value: String) = currentValue(describe(listOf(d), listOf(OptionSelection("effort", value))).single())
        assertEquals(OptionValue.Text("low"), now("extreme"))
        assertEquals(OptionValue.Text("low"), now("  "))
        assertEquals(OptionValue.Text("high"), now("ultrathink"))
        assertEquals(OptionValue.Text("high"), now(" high "))
        assertEquals(listOf("low", "high"), pickable(d).map { it.id })
    }

    @Test fun `a value of the wrong type changes nothing`() {
        val described = describe(codex, listOf(OptionSelection("reasoningEffort", true), OptionSelection("fastMode", "yes")))
        assertEquals(OptionValue.Text("high"), currentValue(described[0]))
        assertNull(currentValue(described[1]))
    }

    @Test fun `the effort is what the agent marks, else a known name in T3's order`() {
        val own = SelectOption("thought_level", "Thought", listOf(OptionChoice("a", "A")), role = OptionRole.Reasoning)
        assertEquals("thought_level", effortOf(claude + own)?.id)
        assertEquals("effort", effortOf(listOf(variant) + claude)?.id)
        assertNull(effortOf(listOf(SelectOption("verbosity", "Verbosity", listOf(OptionChoice("a", "A"))), ToggleOption("effort", "Effort"))))
    }

    @Test fun `changing one option keeps the others, also unknown ones`() {
        val s = ModelSelection("c", "m", listOf(OptionSelection("effort", "ultracode"), OptionSelection("future", "x")))
        val next = withOption(s, claude + UnknownOption("future", "Future"), "effort", OptionValue.Text("high"))
        assertEquals(
            listOf(OptionSelection("effort", "high"), OptionSelection("future", "x"), OptionSelection("ultracode", true)), next.options,
        )
        assertEquals(OptionSelection("new", true), withOption(s, claude, "new", OptionValue.Flag(true)).options.last())
    }
}
