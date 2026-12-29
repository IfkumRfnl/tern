package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import dev.terncode.design.page.SavedViews
import dev.terncode.live.Backend

/** The saved views of the list [kind]. */
@Composable
internal fun rememberViews(backend: Backend, kind: String): SavedViews {
    val prefs by backend.prefs.prefs.collectAsState()
    val mine = prefs.views.filter { it.first == kind }.map { it.second to it.third }
    return remember(mine, backend) {
        object : SavedViews {
            override val all = mine
            override fun save(name: String, filter: String) = backend.prefs.change { p -> p.copy(views = p.views.filter { it.first != kind || it.second != name } + Triple(kind, name, filter)) }
            override fun remove(name: String) = backend.prefs.change { p -> p.copy(views = p.views.filter { it.first != kind || it.second != name }) }
        }
    }
}
