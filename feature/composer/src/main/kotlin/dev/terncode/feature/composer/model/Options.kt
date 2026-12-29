// Ported from T3 Code packages/contracts/src/model.ts and packages/shared/src/model.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.composer.model

import androidx.compose.runtime.Immutable

enum class OptionRole { Reasoning, Mode }

@Immutable
data class OptionChoice(val id: String, val label: String, val description: String? = null, val isDefault: Boolean = false)

/** What a model can be told besides its name. The server makes these up; nothing in the app knows them by heart. */
@Immutable
sealed interface OptionDescriptor {
    val id: String
    val label: String
}

@Immutable
data class SelectOption(
    override val id: String,
    override val label: String,
    val choices: List<OptionChoice>,
    val current: String? = null,
    /** Written into the prompt, not chosen: pickers leave them out. */
    val promptInjected: List<String> = emptyList(),
    val role: OptionRole? = null,
) : OptionDescriptor

@Immutable
data class ToggleOption(
    override val id: String,
    override val label: String,
    val current: Boolean? = null,
    val role: OptionRole? = null,
) : OptionDescriptor

/** A kind this version does not know. Shown, never changed. */
@Immutable
data class UnknownOption(override val id: String, override val label: String, val shown: String? = null) : OptionDescriptor

@Immutable
sealed interface OptionValue {
    data class Text(val value: String) : OptionValue
    data class Flag(val value: Boolean) : OptionValue
}

@Immutable
data class OptionSelection(val id: String, val value: OptionValue) {
    constructor(id: String, value: String) : this(id, OptionValue.Text(value))
    constructor(id: String, value: Boolean) : this(id, OptionValue.Flag(value))
}

@Immutable
data class ModelSelection(val instanceId: String, val model: String, val options: List<OptionSelection> = emptyList()) {
    val key get() = ModelKey(instanceId, model)

    fun value(id: String): OptionValue? = options.firstOrNull { it.id == id }?.value
}

/** The choice that sends no variant; distinct from any variant name a provider defines. */
const val DEFAULT_VARIANT_CHOICE = "t3:default"

/** The descriptors with the values that [selections] give them. */
fun describe(base: List<OptionDescriptor>, selections: List<OptionSelection>): List<OptionDescriptor> {
    val chosen = withLegacyUltracode(base, selections)
    return base.map { d -> d.withCurrent(chosen.firstOrNull { it.id == d.id }?.value) }
}

private fun OptionDescriptor.withCurrent(raw: OptionValue?): OptionDescriptor = when (this) {
    is ToggleOption -> if (raw is OptionValue.Flag) copy(current = raw.value) else this
    is SelectOption -> copy(current = resolve((raw as? OptionValue.Text)?.value ?: current))
    is UnknownOption -> this
}

private val SelectOption.defaultId get() = choices.firstOrNull { it.isDefault }?.id

private fun SelectOption.offers(id: String) = choices.any { it.id == id }

private fun SelectOption.resolve(raw: String?): String? {
    val wanted = raw?.trim().orEmpty()
    return when {
        wanted.isEmpty() -> current ?: defaultId
        choices.isEmpty() -> wanted
        !offers(wanted) -> current ?: defaultId
        wanted in promptInjected -> defaultId
        else -> wanted
    }
}

/** Ultracode was a Claude effort before it became a toggle; that effort ran at xhigh. */
internal fun withLegacyUltracode(base: List<OptionDescriptor>, selections: List<OptionSelection>): List<OptionSelection> {
    val old = OptionSelection("effort", "ultracode")
    if (selections.firstOrNull { it.id == "effort" } != old) return selections
    if (base.none { it.id == "ultracode" && it is ToggleOption }) return selections
    val moved = selections.map { if (it == old) OptionSelection("effort", "xhigh") else it }
    return if (selections.any { it.id == "ultracode" }) moved else moved + OptionSelection("ultracode", true)
}

/** What a run has told about an option that [selection] leaves open; for display only. */
private fun reported(id: String, selection: ModelSelection?, report: ModelSelection?): OptionValue? {
    if (selection == null || report == null || selection.key != report.key) return null
    return if (selection.value(id) != null) null else report.value(id)
}

/** [d] must come from [describe]. */
fun currentValue(d: OptionDescriptor, selection: ModelSelection? = null, report: ModelSelection? = null): OptionValue? {
    reported(d.id, selection, report)?.let { return it }
    if (d.id == "variant" && selection != null && selection.value(d.id) == null) {
        val offersDefault = d is SelectOption && d.offers(DEFAULT_VARIANT_CHOICE)
        return if (offersDefault) OptionValue.Text(DEFAULT_VARIANT_CHOICE) else null
    }
    return when (d) {
        is ToggleOption -> d.current?.let { OptionValue.Flag(it) }
        is SelectOption -> (d.current?.takeIf { it.isNotEmpty() } ?: d.defaultId)?.let { OptionValue.Text(it) }
        is UnknownOption -> null
    }
}

fun currentLabel(d: OptionDescriptor, selection: ModelSelection? = null, report: ModelSelection? = null): String? = when (d) {
    is UnknownOption -> d.shown
    is ToggleOption -> d.current?.let { if (it) "On" else "Off" }
    is SelectOption -> {
        val id = (currentValue(d, selection, report) as? OptionValue.Text)?.value
        d.choices.firstOrNull { it.id == id }?.label ?: when {
            reported(d.id, selection, report) == OptionValue.Text("default") -> "Default"
            d.id == "variant" -> "Unknown"
            else -> null
        }
    }
}

/** What is sent: only what somebody chose, as the descriptors understand it. */
fun explicitSelections(described: List<OptionDescriptor>, chosen: List<OptionSelection>): List<OptionSelection> {
    val ids = withLegacyUltracode(described, chosen).mapTo(HashSet()) { it.id }
    return described.mapNotNull { d ->
        if (d.id in ids) currentValue(d)?.let { OptionSelection(d.id, it) } else null
    }
}

/** The same model with the same options, in any order. */
fun sameSelection(a: ModelSelection, b: ModelSelection): Boolean =
    a.key == b.key && a.options.size == b.options.size && a.options.sortedBy(::sortKey) == b.options.sortedBy(::sortKey)

private fun sortKey(o: OptionSelection) = o.id + "\u0000" + o.value

/** [selection] with one option changed and everything else as it was, also what this version does not know. */
fun withOption(selection: ModelSelection, base: List<OptionDescriptor>, id: String, value: OptionValue): ModelSelection {
    val now = withLegacyUltracode(base, selection.options)
    val next = OptionSelection(id, value)
    val options = if (now.any { it.id == id }) now.map { if (it.id == id) next else it } else now + next
    return selection.copy(options = options)
}

/** In the order T3 looks for them (client-runtime threadExecution.ts, modelTraits.ts). */
private val ReasoningIds = listOf(
    "reasoningEffort", "effort", "reasoning", "variant", "reasoning_effort", "thinking_level", "thought_level", "thinking",
)

/** The one select that is the effort: what the agent marked as reasoning, else a known name. */
fun effortOf(described: List<OptionDescriptor>): SelectOption? {
    val selects = described.filterIsInstance<SelectOption>()
    return selects.firstOrNull { it.role == OptionRole.Reasoning }
        ?: ReasoningIds.firstNotNullOfOrNull { id -> selects.firstOrNull { it.id == id } }
}

/** Levels that only work when typed into the prompt are not offered. */
fun pickable(d: SelectOption): List<OptionChoice> = d.choices.filter { it.id !in d.promptInjected }
