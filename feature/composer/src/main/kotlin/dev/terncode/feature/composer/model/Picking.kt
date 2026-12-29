package dev.terncode.feature.composer.model

import androidx.compose.runtime.Immutable

/** One tile of the half sheet. [effort] is what a recent one remembers. */
@Immutable
data class ModelTile(val selection: ModelSelection, val favorite: Boolean, val effort: String = "") {
    val key get() = selection.key
}

const val TILES = 5

/** As many favourites as three rows have room for, beside the one for all models. */
const val MOST_TILES = 8
const val RECENTS = 5

/** Favourites first, then recents; the current model always has one. */
fun tiles(models: Models, current: ModelSelection): List<ModelTile> {
    val room = if (models.favorites.count { models.offers(it) } > TILES) MOST_TILES else TILES
    val out = ArrayList<ModelTile>(room)
    for (key in models.favorites) {
        if (out.size < room && models.offers(key)) out += ModelTile(ModelSelection(key.instanceId, key.model), true)
    }
    for (recent in models.recents) {
        if (out.size >= room) break
        if (out.none { it.key == recent.key } && models.offers(recent.key)) {
            out += ModelTile(recent, recent.key in models.favorites, effortLabel(models, recent))
        }
    }
    if (out.none { it.key == current.key }) {
        val tile = ModelTile(current, current.key in models.favorites, effortLabel(models, current))
        if (out.size < room) out += tile else out[room - 1] = tile
    }
    return out
}

private fun Models.offers(key: ModelKey) = key !in hidden && catalog[key] != null

fun effortLabel(models: Models, selection: ModelSelection): String {
    val model = models.catalog[selection.key] ?: return ""
    val described = describe(model.options, selection.options)
    return effortOf(described)?.let { currentLabel(it, selection, models.reported) }.orEmpty()
}

/** The result of choosing a model. [note] is the one line about the session, or empty. */
@Immutable
data class Picked(val run: RunSettings, val recents: List<ModelSelection>, val note: String)

/**
 * Chooses [key]. A tile of a recent model brings back what it remembers ([remembered]); otherwise what the user chose
 * before stays chosen as far as the new model offers it, and access never rises by itself. The model that was left becomes the first recent.
 */
fun pick(models: Models, run: RunSettings, key: ModelKey, remembered: ModelSelection? = null): Picked {
    val before = run.model
    if (before.key == key && remembered == null) return Picked(run, models.recents, "")
    val model = models.catalog.orUnknown(key)
    val selection = when {
        remembered != null && remembered.options.isNotEmpty() -> remembered
        before.key == key -> before
        else -> ModelSelection(key.instanceId, key.model, carried(models.catalog.orUnknown(before.key), before, model))
    }
    val access = accessChoices(model).let { all -> all.lastOrNull { it <= run.access } ?: run.access }
    return Picked(run.copy(model = selection, access = access), recents(models, before, key), note(models, before.key, key))
}

fun recents(models: Models, left: ModelSelection, next: ModelKey): List<ModelSelection> {
    if (left.key == next) return models.recents
    return (listOf(left) + models.recents.filter { it.key != left.key && it.key != next }).take(RECENTS)
}

private fun note(models: Models, from: ModelKey, to: ModelKey): String {
    if (models.switching != ProviderSwitch.Handoff || from.instanceId == to.instanceId) return ""
    val instance = models.catalog.instance(to.instanceId) ?: return ""
    return "${instance.name} starts a fresh session and reads this thread first."
}

/** A thread whose agent cannot hand over keeps its provider instance. */
fun canPick(models: Models, current: ModelSelection, key: ModelKey): Boolean =
    models.switching != ProviderSwitch.Blocked || current.instanceId == key.instanceId

/** Only what somebody chose is carried over; what was left open stays open, so a model keeps its own defaults. */
private fun carried(from: CatalogModel, before: ModelSelection, to: CatalogModel): List<OptionSelection> {
    val old = describe(from.options, before.options)
    val new = describe(to.options, emptyList())
    val effort = effortOf(old)
    val out = ArrayList<OptionSelection>()
    for (chosen in explicitSelections(old, before.options)) {
        if (effort != null && chosen.id == effort.id) {
            effortOf(new)?.let { target -> sameEffort(effort, chosen, target)?.let { out += OptionSelection(target.id, it) } }
            continue
        }
        val target = new.firstOrNull { it.id == chosen.id } ?: continue
        if (takes(target, chosen.value)) out += chosen
    }
    return out
}

private fun takes(d: OptionDescriptor, value: OptionValue): Boolean = when (d) {
    is ToggleOption -> value is OptionValue.Flag
    is SelectOption -> value is OptionValue.Text && pickable(d).any { it.id == value.value }
    is UnknownOption -> false
}

/** The level of the same name; a level the new model does not have becomes its highest, as in the prototype. */
private fun sameEffort(from: SelectOption, chosen: OptionSelection, to: SelectOption): String? {
    val id = (chosen.value as? OptionValue.Text)?.value ?: return null
    val offered = pickable(to)
    val label = from.choices.firstOrNull { it.id == id }?.label
    val same = offered.firstOrNull { it.id == id } ?: offered.firstOrNull { it.label == label }
    return (same ?: offered.lastOrNull()?.takeIf { from.rank(id) >= 0 && from.rank(id) >= offered.size - 1 })?.id
}

private fun SelectOption.rank(id: String) = pickable(this).indexOfFirst { it.id == id }
