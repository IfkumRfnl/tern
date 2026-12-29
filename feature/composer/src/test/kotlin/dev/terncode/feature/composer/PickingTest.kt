package dev.terncode.feature.composer

import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.CatalogModel
import dev.terncode.feature.composer.model.ModelCatalog
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.Models
import dev.terncode.feature.composer.model.OptionChoice
import dev.terncode.feature.composer.model.OptionSelection
import dev.terncode.feature.composer.model.OptionValue
import dev.terncode.feature.composer.model.ProviderInstance
import dev.terncode.feature.composer.model.ProviderSwitch
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.SelectOption
import dev.terncode.feature.composer.model.ToggleOption
import dev.terncode.feature.composer.model.UnknownOption
import dev.terncode.feature.composer.model.accessChoices
import dev.terncode.feature.composer.model.canPick
import dev.terncode.feature.composer.model.pick
import dev.terncode.feature.composer.model.runControls
import dev.terncode.feature.composer.model.tiles
import dev.terncode.feature.composer.settings.ModelFilter
import dev.terncode.feature.composer.settings.ModelIndex
import dev.terncode.feature.composer.settings.ModelItem
import dev.terncode.feature.composer.settings.firstRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun levels(vararg ids: String, default: String = "high") =
    ids.map { OptionChoice(it, it.replaceFirstChar { c -> c.uppercase() }, isDefault = it == default) }

private fun effort(id: String = "effort", vararg ids: String) = SelectOption(id, "Reasoning", levels(*ids))
private val E4 = effort("effort", "low", "medium", "high", "max")
private val E3 = effort("effort", "low", "medium", "high")
private val Codex4 = effort("reasoningEffort", "low", "medium", "high", "max")
private val Fast = ToggleOption("fastMode", "Fast Mode")
private val Ultra = ToggleOption("ultracode", "Ultracode")
private fun model(instance: String, id: String, vararg options: dev.terncode.feature.composer.model.OptionDescriptor) =
    CatalogModel(ModelKey(instance, id), id.replaceFirstChar { it.uppercase() }, options = options.toList())

private val catalog = ModelCatalog(
    listOf(
        ProviderInstance("claude", "claudeAgent", "Claude"),
        ProviderInstance("work", "claudeAgent", "Claude", "Work account"),
        ProviderInstance("codex", "codex", "Codex"),
        ProviderInstance("local", "opencode", "OpenCode"),
    ),
    listOf(
        model("claude", "opus", E4, Fast, Ultra).copy(isDefault = true), model("claude", "sonnet", E4, Fast),
        model("claude", "haiku", E3), model("work", "opus", E4, Fast, Ultra), model("claude", "old", E3, Fast),
        model("codex", "sol", Codex4, Fast, SelectOption("verbosity", "Verbosity", levels("low", "medium", "high"))),
        model("codex", "nano").copy(access = setOf(Access.Ask, Access.Edits)),
        model("local", "qwen"),
    ),
)
private val opus = ModelSelection("claude", "opus", listOf(OptionSelection("effort", "max"), OptionSelection("fastMode", true), OptionSelection("ultracode", true)))
private fun key(instance: String, id: String) = ModelKey(instance, id)
private val models = Models(catalog, favorites = listOf(key("claude", "opus"), key("claude", "sonnet"), key("codex", "sol")))

class TilesTest {
    private fun names(m: Models, current: ModelSelection) = tiles(m, current).map { "${it.key.instanceId}/${it.key.model}" }

    @Test fun `favourites, then recents, five at most`() {
        val m = models.copy(recents = listOf(ModelSelection("local", "qwen"), opus, ModelSelection("claude", "haiku"), ModelSelection("codex", "nano")))
        assertEquals(listOf("claude/opus", "claude/sonnet", "codex/sol", "local/qwen", "claude/haiku"), names(m, opus))
    }

    @Test fun `many favourites have a third row`() {
        val many = (1..9).map { key("claude", "m$it") }
        val c = ModelCatalog(catalog.instances, many.map { model("claude", it.model) } + catalog.models)
        fun shown(n: Int) = tiles(Models(c, favorites = many.take(n), recents = listOf(opus)), ModelSelection("claude", "m1"))
        assertEquals(5, shown(5).size)
        assertEquals(listOf(7, 8, 8, 8), (6..9).map { shown(it).size })
        assertEquals("opus", tiles(Models(c, favorites = many), opus).last().key.model)
    }

    @Test fun `the current model always has a tile`() {
        val full = models.copy(recents = listOf(ModelSelection("local", "qwen"), ModelSelection("claude", "haiku")))
        assertEquals("codex/nano", names(full, ModelSelection("codex", "nano")).last())
        assertEquals(5, names(full, ModelSelection("codex", "nano")).size)
        assertEquals(listOf("claude/opus", "claude/sonnet", "codex/sol", "codex/nano"), names(models, ModelSelection("codex", "nano")))
        assertEquals("gone/x", names(models, ModelSelection("gone", "x")).last())
    }

    @Test fun `hidden models and models that are gone are no tiles`() {
        val m = models.copy(hidden = setOf(key("claude", "sonnet")), recents = listOf(ModelSelection("gone", "x")))
        assertEquals(listOf("claude/opus", "codex/sol"), names(m, opus))
    }

    @Test fun `the same model under two instances is two tiles`() {
        val m = models.copy(favorites = listOf(key("claude", "opus"), key("work", "opus")))
        assertEquals(listOf("claude/opus", "work/opus"), names(m, opus))
    }

    @Test fun `a recent one shows the effort it remembers`() {
        val m = models.copy(favorites = emptyList(), recents = listOf(ModelSelection("claude", "sonnet", listOf(OptionSelection("effort", "low")))))
        assertEquals("Low", tiles(m, opus).first().effort)
    }
}

class PickTest {
    private val run = RunSettings(opus, Access.Full)

    private fun options(key: ModelKey, m: Models = models) = pick(m, run, key).run.model.options

    @Test fun `what was chosen stays, as far as it is offered`() {
        assertEquals(listOf(OptionSelection("effort", "max"), OptionSelection("fastMode", true)), options(key("claude", "sonnet")))
        assertEquals(listOf(OptionSelection("reasoningEffort", "max"), OptionSelection("fastMode", true)), options(key("codex", "sol")))
        assertEquals(opus.options, options(key("work", "opus")))
        assertEquals(emptyList<OptionSelection>(), options(key("local", "qwen")))
    }

    @Test fun `a level that is not offered becomes the highest, a low one the model's own`() {
        assertEquals(listOf(OptionSelection("effort", "high")), options(key("claude", "haiku")))
        val odd = models.copy(catalog = ModelCatalog(catalog.instances, catalog.models + model("codex", "two", effort("reasoningEffort", "none", "some", "all"))))
        val low = run.copy(model = opus.copy(options = listOf(OptionSelection("effort", "low"))))
        assertEquals(emptyList<OptionSelection>(), pick(odd, low, key("codex", "two")).run.model.options)
    }

    @Test fun `any other choice is carried only where it is offered`() {
        fun terse(vararg ids: String) = models.copy(
            catalog = ModelCatalog(catalog.instances, catalog.models + model("codex", "terse", SelectOption("verbosity", "Verbosity", levels(*ids)))),
        )
        val sol = run.copy(model = ModelSelection("codex", "sol", listOf(OptionSelection("verbosity", "high"))))
        assertEquals(emptyList<OptionSelection>(), pick(terse("low"), sol, key("codex", "terse")).run.model.options)
        assertEquals(sol.model.options, pick(terse("low", "high"), sol, key("codex", "terse")).run.model.options)
    }

    @Test fun `what was left open stays open`() {
        val untouched = run.copy(model = ModelSelection("claude", "opus"))
        assertEquals(emptyList<OptionSelection>(), pick(models, untouched, key("codex", "sol")).run.model.options)
    }

    @Test fun `a recent one comes back as it was`() {
        val before = ModelSelection("codex", "sol", listOf(OptionSelection("reasoningEffort", "low")))
        assertEquals(before, pick(models, run, before.key, before).run.model)
    }

    @Test fun `the model that was left is the first recent, five at most, no doubles`() {
        val m = models.copy(recents = listOf("a", "b", "c", "d", "e").map { ModelSelection("x", it) })
        val next = pick(m, run, key("claude", "sonnet"))
        assertEquals(listOf("opus", "a", "b", "c", "d"), next.recents.map { it.model })
        val back = pick(m.copy(recents = next.recents), next.run, key("claude", "opus"))
        assertEquals(listOf("sonnet", "a", "b", "c", "d"), back.recents.map { it.model })
        assertEquals(m.recents, pick(m, run, opus.key).recents)
    }

    @Test fun `another provider says what happens to the session`() {
        val m = models.copy(switching = ProviderSwitch.Handoff)
        assertEquals("Codex starts a fresh session and reads this thread first.", pick(m, run, key("codex", "sol")).note)
        assertEquals("Work account starts a fresh session and reads this thread first.", pick(m, run, key("work", "opus")).note)
        assertEquals("", pick(m, run, key("claude", "sonnet")).note)
        assertEquals("", pick(models, run, key("codex", "sol")).note)
    }

    @Test fun `a thread that cannot hand over keeps its provider`() {
        val m = models.copy(switching = ProviderSwitch.Blocked)
        assertTrue(canPick(m, opus, key("claude", "haiku")))
        assertFalse(canPick(m, opus, key("work", "opus")))
        assertTrue(canPick(models, opus, key("codex", "sol")))
    }

    @Test fun `access never rises by choosing a model`() {
        assertEquals(Access.Edits, pick(models, run, key("codex", "nano")).run.access)
        assertEquals(Access.Ask, pick(models, run.copy(access = Access.Ask), key("codex", "nano")).run.access)
        val only = models.copy(catalog = ModelCatalog(catalog.instances, listOf(catalog.models[0], model("codex", "full").copy(access = setOf(Access.Full)))))
        // Nothing lower is offered: the user has to choose it.
        assertEquals(Access.Ask, pick(only, run.copy(access = Access.Ask), key("codex", "full")).run.access)
    }
}

class RunControlsTest {
    private fun controls(id: ModelKey, vararg chosen: OptionSelection) =
        runControls(catalog[id]!!, ModelSelection(id.instanceId, id.model, chosen.toList()))

    @Test fun `everything comes from the descriptors`() {
        val c = controls(key("codex", "sol"), OptionSelection("fastMode", true))
        assertEquals("reasoningEffort", c.effort?.id)
        assertEquals(2, c.effort?.selected)
        assertEquals(listOf("verbosity"), c.selects.map { it.id })
        assertEquals(listOf("Fast" to true), c.toggles.map { it.label to it.on })
    }

    @Test fun `what a model lacks is not there`() {
        val c = controls(key("local", "qwen"))
        assertNull(c.effort)
        assertTrue(c.selects.isEmpty() && c.toggles.isEmpty() && c.unknown.isEmpty())
    }

    @Test fun `a kind nobody knows is shown`() {
        val m = model("x", "y", UnknownOption("temperature", "Temperature", "0.7"), UnknownOption("seed", "Seed"))
        val c = runControls(m, ModelSelection("x", "y"))
        assertEquals(listOf("Temperature" to "0.7", "Seed" to ""), c.unknown.map { it.label to it.value })
    }

    @Test fun `choices sit side by side, only very long ones open a menu`() {
        fun segmented(vararg labels: String) = runControls(
            model("x", "y", SelectOption("s", "S", labels.map { OptionChoice(it, it) })), ModelSelection("x", "y"),
        ).selects.single().segmented
        assertTrue(segmented("Low", "Medium", "High", "Extra High", "Max"))
        assertTrue(segmented("Low", "Medium", "High", "xHigh", "Max", "Ultra"))
        assertTrue(segmented("None", "Minimal", "Low", "Medium", "High", "xHigh", "Max", "Ultra"))
        assertFalse(segmented("a", "b", "c", "d", "e", "f", "g", "h", "i"))
        assertFalse(segmented("Approval required", "Auto accept edits", "x"))
    }

    private val tier = SelectOption("serviceTier", "Service Tier", listOf(OptionChoice("default", "Standard", isDefault = true), OptionChoice("priority", "Fast"), OptionChoice("ultrafast", "Ultrafast")), "default")

    @Test fun `what Codex has as a choice is the toggle that Claude has`() {
        val m = model("x", "y", Codex4, tier)
        fun at(vararg o: OptionSelection) = runControls(m, ModelSelection("x", "y", o.toList()))
        assertTrue(at().selects.isEmpty())
        assertEquals(listOf("Fast" to false, "Ultrafast" to false), at().toggles.map { it.label to it.on })
        val on = at(OptionSelection("serviceTier", "priority")).toggles
        assertEquals(listOf("Fast" to true, "Ultrafast" to false), on.map { it.label to it.on })
        assertEquals(OptionValue.Text("default"), on[0].value(false))
        assertEquals(OptionValue.Text("ultrafast"), on[1].value(true))
        assertEquals(2, on.map { it.key }.toSet().size)
    }

    @Test fun `a choice without a standard stays a choice`() {
        val m = model("x", "y", SelectOption("contextWindow", "Context", listOf(OptionChoice("200k", "200k", isDefault = true), OptionChoice("1m", "1M"))))
        val c = runControls(m, ModelSelection("x", "y"))
        assertEquals(listOf("contextWindow"), c.selects.map { it.id })
        assertTrue(c.toggles.isEmpty())
    }

    @Test fun `many efforts are said shortly, few in full`() {
        fun words(vararg all: String) = runControls(model("x", "y", SelectOption("effort", "E", all.map { OptionChoice(it, it) })), ModelSelection("x", "y")).effort!!.words
        assertEquals(listOf("Low", "Medium", "High", "xHigh", "Max"), words("Low", "Medium", "High", "xHigh", "Max"))
        assertEquals("Med", words("Low", "Medium", "High", "xHigh", "Max", "Ultra")[1])
    }

    @Test fun `a value that is not offered is named and nothing is marked`() {
        val d = SelectOption("effort", "Reasoning", levels("low", "high", default = "").plus(OptionChoice("ultra", "Ultra")), current = "ultra", promptInjected = listOf("ultra"))
        val c = runControls(model("x", "y", d), ModelSelection("x", "y")).effort!!
        assertEquals(listOf("low", "high"), c.choices.map { it.id })
        assertEquals(-1, c.selected)
    }

    @Test fun `access modes a model does not have are not offered`() {
        assertEquals(listOf(Access.Ask, Access.Edits), accessChoices(catalog[key("codex", "nano")]!!))
        assertEquals(Access.entries, accessChoices(catalog[key("local", "qwen")]!!))
    }
}

class ModelListTest {
    private val hidden = models.copy(hidden = setOf(key("claude", "old"), key("codex", "nano")))

    private fun lines(filter: ModelFilter, m: Models = hidden) = ModelIndex(m).items(filter).map {
        when (it) {
            is ModelItem.Head -> "# ${it.text}"
            is ModelItem.Row -> listOf(it.model.name, it.note).filter { s -> s.isNotEmpty() }.joinToString(", ")
            is ModelItem.Hidden -> "Hidden ${it.count}${if (it.open) " open" else ""}"
            is ModelItem.Notice -> "! ${it.text}"
        }
    }

    @Test fun `groups in the machine's order, hidden ones folded`() = assertEquals(
        listOf(
            "# Claude", "Opus, default", "Sonnet", "Haiku", "Opus, Work account", "Hidden 1",
            "# Codex", "Sol", "Hidden 1", "# OpenCode", "Qwen",
        ),
        lines(ModelFilter()),
    )

    @Test fun `a chip keeps one kind`() =
        assertEquals(listOf("# Codex", "Sol", "Hidden 1 open", "Nano"), lines(ModelFilter(driver = "codex", open = setOf("codex"))))

    @Test fun `search finds hidden ones and the best is first`() {
        assertEquals(listOf("# Codex", "Nano"), lines(ModelFilter("nano")))
        assertEquals(listOf("# Claude", "Opus, default", "Opus, Work account"), lines(ModelFilter("opus")))
        assertEquals("# Codex", lines(ModelFilter("sol")).first())
        assertEquals(key("codex", "sol"), firstRow(ModelIndex(hidden).items(ModelFilter("sol"))))
        assertEquals(listOf("# Claude", "Opus, Work account"), lines(ModelFilter("work opus")))
        assertEquals(emptyList<String>(), lines(ModelFilter("zzzz")))
    }

    @Test fun `keys are unique`() {
        val keys = ModelIndex(hidden).items(ModelFilter(open = setOf("claudeAgent", "codex"))).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }
}
