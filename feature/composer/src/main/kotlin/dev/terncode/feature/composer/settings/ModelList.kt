package dev.terncode.feature.composer.settings

import androidx.compose.runtime.Immutable
import dev.terncode.feature.composer.model.CatalogModel
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.Models
import dev.terncode.feature.composer.model.ProviderInstance
import dev.terncode.feature.composer.search.SearchableModel
import dev.terncode.feature.composer.search.rankModels
import dev.terncode.feature.composer.search.searchable

/** One line of All models. */
@Immutable
internal sealed interface ModelItem {
    val key: String

    data class Head(val driver: String, val text: String) : ModelItem {
        override val key get() = "head $driver"
    }

    data class Row(val model: CatalogModel, val note: String, val favorite: Boolean) : ModelItem {
        override val key get() = "row ${model.key.instanceId} ${model.key.model}"
    }

    data class Hidden(val driver: String, val count: Int, val open: Boolean) : ModelItem {
        override val key get() = "hidden $driver"
    }

    /** Models of the kind that need it updated first, in T3's words. */
    data class Notice(val driver: String, val text: String) : ModelItem {
        override val key get() = "notice $driver"
    }
}

/** What narrows the list. [driver] null means all; [open] are the kinds whose hidden models are shown. */
@Immutable
internal data class ModelFilter(val query: String = "", val driver: String? = null, val open: Set<String> = emptySet(), val favorites: Boolean = false)

/**
 * All models of one machine, ready to be searched on every keystroke: the words of the models are prepared once per
 * catalog. Groups follow the machine's order, or the best hit while searching.
 */
internal class ModelIndex(val models: Models) {
    private val entries = models.catalog.models.map { Entry(it, searchable(models, it), models.catalog.driver(it.key)) }

    private class Entry(val model: CatalogModel, val words: SearchableModel, val driver: String)

    /** What changes when a star or a hidden mark changes needs no new index of words, but this is cheap enough. */
    fun items(filter: ModelFilter): List<ModelItem> {
        val query = filter.query.trim()
        // T3's "Favorites only" filter.
        val pool = entries.filter { (filter.driver == null || it.driver == filter.driver) && (!filter.favorites || it.model.key in models.favorites) }
        val found = if (query.isEmpty()) pool else rankModels(pool, query) { it.words }
        val out = ArrayList<ModelItem>(found.size + 8)
        for (driver in drivers(found, query)) {
            val group = found.filter { it.driver == driver.driver }
            // Searching finds hidden ones too.
            val (hidden, shown) = group.partition { query.isEmpty() && it.model.key in models.hidden }
            val notice = notice(driver.driver, query)
            if (group.isEmpty() && notice == null) continue
            out += ModelItem.Head(driver.driver, driver.provider)
            notice?.let { out += ModelItem.Notice(driver.driver, it) }
            shown.mapTo(out) { row(it.model) }
            if (hidden.isEmpty()) continue
            val open = driver.driver in filter.open
            out += ModelItem.Hidden(driver.driver, hidden.size, open)
            if (open) hidden.mapTo(out) { row(it.model) }
        }
        return out
    }

    private fun drivers(found: List<Entry>, query: String): List<ProviderInstance> {
        if (query.isEmpty()) return models.catalog.drivers
        val order = found.map { it.driver }.distinct()
        return models.catalog.drivers.filter { it.driver in order || notice(it.driver, query) != null }.sortedBy { order.indexOf(it.driver).let { i -> if (i < 0) Int.MAX_VALUE else i } }
    }

    /** As T3's picker: the first instance of the kind that says some of its models need an update, for those that match. */
    private fun notice(driver: String, query: String): String? =
        models.catalog.instances.firstNotNullOfOrNull { i -> i.update?.takeIf { i.driver == driver }?.notice(query) }

    private fun row(m: CatalogModel): ModelItem.Row {
        val note = listOf(models.catalog.note(m.key), m.subProvider.orEmpty(), if (m.isDefault) "default" else "")
        return ModelItem.Row(m, note.filter { it.isNotEmpty() }.joinToString(" · "), m.key in models.favorites)
    }
}

/** What Enter picks. */
internal fun firstRow(items: List<ModelItem>): ModelKey? = items.firstNotNullOfOrNull { (it as? ModelItem.Row)?.model?.key }
