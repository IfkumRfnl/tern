package dev.terncode.feature.composer.model

import androidx.compose.runtime.Immutable

/** One choice out of [choices]. [selected] is -1 when the current value is not among them. */
@Immutable
data class SelectControl(
    val id: String,
    val label: String,
    val choices: List<OptionChoice>,
    val selected: Int,
    /** The words for the current value, also when it is not offered. */
    val value: String,
) {
    /** The words as they stand side by side: short ones where there are many. */
    val words: List<String> = if (choices.size <= ROOMY) choices.map { it.label } else choices.map { SHORT[it.label] ?: it.label }

    /** Side by side for every provider; only what cannot have room there opens a menu. */
    val segmented: Boolean get() = choices.size <= MOST_SEGMENTS && words.sumOf { it.length } <= MOST_LETTERS

    /** Smaller letters. */
    val tight: Boolean get() = choices.size > ROOMY + 1

    private companion object {
        const val ROOMY = 5

        /** As many as Codex knows efforts. */
        const val MOST_SEGMENTS = 8
        const val MOST_LETTERS = 30
        val SHORT = mapOf("Medium" to "Med", "Minimal" to "Min")
    }
}

@Immutable
data class ToggleControl(
    val id: String,
    val label: String,
    val on: Boolean,
    val whenOn: OptionValue = OptionValue.Flag(true),
    val whenOff: OptionValue = OptionValue.Flag(false),
) {
    val key: String get() = "$id/$whenOn"

    fun value(on: Boolean): OptionValue = if (on) whenOn else whenOff
}

@Immutable
data class InfoControl(val id: String, val label: String, val value: String)

/** What the half sheet shows for a model, made only from its descriptors. */
@Immutable
data class RunControls(
    val effort: SelectControl? = null,
    val selects: List<SelectControl> = emptyList(),
    val toggles: List<ToggleControl> = emptyList(),
    val unknown: List<InfoControl> = emptyList(),
)

fun runControls(model: CatalogModel, selection: ModelSelection, report: ModelSelection? = null): RunControls {
    val described = describe(model.options, selection.options)
    val effort = effortOf(described)
    val selects = described.filterIsInstance<SelectOption>().filter { it.id != effort?.id }
        .map { control(it, selection, report) }.filter { it.choices.isNotEmpty() }
    return RunControls(
        effort = effort?.let { control(it, selection, report) }?.takeIf { it.choices.isNotEmpty() },
        selects = selects.filter { it.base() == null },
        toggles = described.filterIsInstance<ToggleOption>().map { ToggleControl(it.id, toggleLabel(it), isOn(it, selection, report)) } +
            selects.flatMap { it.asToggles() },
        unknown = described.filterIsInstance<UnknownOption>().map { InfoControl(it.id, it.label, it.shown.orEmpty()) },
    )
}

private fun isOn(d: ToggleOption, selection: ModelSelection, report: ModelSelection?) =
    currentValue(d, selection, report) == OptionValue.Flag(true)

/** "Standard" and one or two others is something that is on or off: what Claude has as a toggle, Codex has as such a choice. */
private fun SelectControl.base(): OptionChoice? = choices.firstOrNull { it.label == "Standard" }?.takeIf { selected >= 0 && choices.size in 2..3 }

private fun SelectControl.asToggles(): List<ToggleControl> {
    val base = base() ?: return emptyList()
    return choices.filter { it != base }.map { c ->
        ToggleControl(id, c.label.removeSuffix(" Mode").removeSuffix(" mode"), choices[selected] == c, OptionValue.Text(c.id), OptionValue.Text(base.id))
    }
}

private fun control(d: SelectOption, selection: ModelSelection, report: ModelSelection?): SelectControl {
    val choices = pickable(d)
    val now = (currentValue(d, selection, report) as? OptionValue.Text)?.value
    val label = currentLabel(d, selection, report).orEmpty()
    return SelectControl(d.id, d.label, choices, choices.indexOfFirst { it.id == now }, label)
}

/** The sheet has no room for "Fast Mode". */
private fun toggleLabel(d: ToggleOption) = if (d.id == FAST) d.label.removeSuffix(" Mode").removeSuffix(" mode") else d.label

const val FAST = "fastMode"
const val ULTRACODE = "ultracode"

/** Codex: what it calls the fast mode. */
const val SERVICE_TIER = "serviceTier"

/** The modes this model can run in, least first. */
fun accessChoices(model: CatalogModel): List<Access> = Access.entries.filter { model.access == null || it in model.access }
