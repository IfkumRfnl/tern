package dev.terncode.feature.composer.fake

import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.CatalogModel
import dev.terncode.feature.composer.model.ModelCatalog
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.Models
import dev.terncode.feature.composer.model.OptionChoice
import dev.terncode.feature.composer.model.OptionDescriptor
import dev.terncode.feature.composer.model.OptionSelection
import dev.terncode.feature.composer.model.ProviderInstance
import dev.terncode.feature.composer.model.ProviderSwitch
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.SelectOption
import dev.terncode.feature.composer.model.Skill
import dev.terncode.feature.composer.model.SlashCommand
import dev.terncode.feature.composer.model.ToggleOption
import dev.terncode.feature.composer.model.UnknownOption

/** The models of the prototype (data.js), as a server would describe them; Fable and Astra have what T3 really sends for such models. Everything is invented. */
object FakeCatalog {
    private val Four = listOf("low" to "Low", "medium" to "Medium", "high" to "High", "max" to "Max")
    private val Six = Four.take(3) + listOf("xhigh" to "xHigh", "max" to "Max", "ultra" to "Ultra")
    private val Three = Four.take(3)

    private fun choices(all: List<Pair<String, String>>) = all.map { OptionChoice(it.first, it.second, isDefault = it.first == "high") }
    private fun effort(id: String, all: List<Pair<String, String>>) = SelectOption(id, "Reasoning", choices(all))
    private val E4 = effort("effort", Four)
    private val E3 = effort("effort", Three)
    private val C3 = effort("reasoningEffort", Three)
    private val Fast = ToggleOption("fastMode", "Fast Mode")
    private val Ultra = ToggleOption("ultracode", "Ultracode")
    private val Tier = SelectOption(
        "serviceTier", "Service Tier", listOf(OptionChoice("default", "Standard", isDefault = true), OptionChoice("priority", "Fast"), OptionChoice("ultrafast", "Ultrafast")), "default",
    )
    private val Verbosity = SelectOption(
        "verbosity", "Verbosity", listOf(OptionChoice("low", "Low"), OptionChoice("med", "Medium", isDefault = true), OptionChoice("high", "High")),
    )

    private fun model(instance: String, id: String, name: String, vararg options: OptionDescriptor) =
        CatalogModel(ModelKey(instance, id), name, options = options.toList())

    val catalog = ModelCatalog(
        listOf(
            ProviderInstance("claude", "claudeAgent", "Claude"),
            ProviderInstance("claude-work", "claudeAgent", "Claude", "Work account"),
            ProviderInstance("codex", "codex", "Codex"),
            ProviderInstance("gemini", "antigravity", "Gemini"),
            ProviderInstance("local", "opencode", "Local"),
        ),
        listOf(
            model("claude", "opus", "Opus 5.5", E4, Fast, Ultra).copy(isDefault = true),
            model("claude", "sonnet", "Sonnet 5.5", E4, Fast),
            model("claude", "fable", "Fable 5.2", effort("effort", Six.take(5)), Fast, Ultra),
            model("claude", "haiku", "Haiku 5.5", E3),
            model("claude-work", "opus", "Opus 5.5", E4, Fast, Ultra),
            model("claude", "opus5", "Opus 5", E3, Fast),
            model("claude", "sonnet5", "Sonnet 5", E3),
            model("codex", "sol", "GPT-6.2 Sol", effort("reasoningEffort", Three + ("max" to "Extra")), Fast, Verbosity),
            model("codex", "astra", "GPT-6 Astra", effort("reasoningEffort", Six), Tier),
            model("codex", "mini6", "GPT-6 Mini", C3),
            model("codex", "nano6", "GPT-6 Nano"),
            model("gemini", "gpro", "Gemini 4 Pro", E3),
            model("gemini", "gflash", "Gemini 4 Flash", E3),
            model("gemini", "gold", "Gemini 3 Pro", E3),
            model("local", "qwen", "Qwen 4 Coder 32B").copy(access = setOf(Access.Ask, Access.Edits)),
            model("local", "dev", "Devstral 3", UnknownOption("temperature", "Temperature", "0.7")),
        ),
    )

    private fun key(instance: String, id: String) = ModelKey(instance, id)

    private fun recent(instance: String, id: String, effort: String? = null, option: String = "effort") =
        ModelSelection(instance, id, effort?.let { listOf(OptionSelection(option, it)) }.orEmpty())

    /** [more] adds models, for the speed of the search. */
    fun models(switching: ProviderSwitch = ProviderSwitch.Handoff, more: Int = 0) = Models(
        if (more == 0) catalog else ModelCatalog(catalog.instances, catalog.models + (1..more).map { extra(it) }),
        favorites = listOf(key("claude", "opus"), key("claude", "sonnet"), key("codex", "sol")),
        hidden = setOf(key("claude", "opus5"), key("claude", "sonnet5"), key("codex", "nano6"), key("gemini", "gold")),
        recents = listOf(
            recent("codex", "astra", "medium", "reasoningEffort"), recent("gemini", "gpro", "high"), recent("claude", "fable", "max"),
            recent("local", "qwen"), recent("claude", "haiku", "low"),
        ),
        switching = switching,
    )

    private val Words = listOf("Kite", "Reed", "Dune", "Ember", "Sable", "Wren", "Onyx", "Fjord")

    private fun extra(i: Int) = CatalogModel(
        ModelKey("local", "vendor-${i % 12}/${Words[i % 8].lowercase()}-$i"), "${Words[i % 8]} ${i / 8}.${i % 10}", subProvider = "Vendor ${i % 12}", options = listOf(E3),
    )

    val defaults = RunSettings(
        ModelSelection("claude", "opus", listOf(OptionSelection("effort", "high"))), Access.Edits,
    )

    val commands = listOf(
        SlashCommand("model", "Switch model", anywhere = true, does = dev.terncode.feature.composer.model.CommandDoes.OpenModels),
        SlashCommand("review", "Review the current changes"),
        SlashCommand("compact", "Shorten the context"),
        SlashCommand("test", "Run tests and fix failures"),
        SlashCommand("commit", "Commit the changes"),
        SlashCommand("pr", "Open a pull request"),
        SlashCommand("init", "Write project notes"),
    )

    val skills = listOf(Skill("release-notes", "Release notes", "Writes the notes of a release"), Skill("tidy", null, "Cleans up a folder"))
}
