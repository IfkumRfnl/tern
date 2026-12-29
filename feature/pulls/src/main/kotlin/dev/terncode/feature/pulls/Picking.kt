// Picking labels and people, searched at the host past its first page: after T3 Code packages/client-runtime/src/
// pullRequestReviewers.ts (hostReviewerQuery, reviewerCandidateView) and apps/mobile/src/features/pull-requests
// (PullRequestLabelsScreen.tsx, PullRequestReviewersScreen.tsx: picks go out when the sheet closes) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.foldSearchText
import dev.terncode.design.components.Button
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** One to pick. [on]: the host has it already. */
class Pick<T>(val key: String, val value: T, val title: String, val sub: String? = null, val icon: IconShape? = null, val on: Boolean = false)

/** What the host has for a query. [isCut]: more than it said. [trouble]: why nothing came. [searches]: false where it turns out not to look for more. */
class Picks<T>(val all: List<Pick<T>>, val isCut: Boolean = false, val trouble: String? = null, val searches: Boolean = true)

/**
 * What a picker shows. [ask] gets a query, empty for the first page. [searches]: the host is searched when that page was
 * cut; [always]: also when it was not said to be. Main thread.
 */
@Stable
class Picker<T>(private val searches: Boolean, private val always: Boolean = false, private val ask: suspend (String) -> Picks<T>) {
    val query = TextFieldState()
    var first by mutableStateOf<Picks<T>?>(null)
        private set
    private var found by mutableStateOf<Pair<String, Picks<T>>?>(null)
    var waits by mutableStateOf(true)
        private set

    /** Taps by key: how it shall be. What was picked from a search stays with the list. */
    private val taps = mutableStateMapOf<String, Pair<Pick<T>, Boolean>>()

    suspend fun load() {
        waits = true
        first = ask("")
        waits = false
    }

    private fun typed() = query.text.toString().trim()

    suspend fun watch() = snapshotFlow { typed() }.collectLatest { q ->
        val f = first
        if (q.isEmpty() || f == null || !searches || !f.searches || !f.isCut && !always) return@collectLatest
        waits = true
        delay(REST)
        found = q to ask(q.take(MOST_QUERY))
        waits = false
    }

    fun isOn(p: Pick<T>): Boolean = taps[p.key]?.second ?: p.on

    fun tap(p: Pick<T>) {
        if (taps.containsKey(p.key)) taps.remove(p.key) else taps[p.key] = p to !p.on
    }

    /** The first page's that match here or at the host, then the host's others. */
    fun shown(): List<Pick<T>> {
        val mine = first?.all.orEmpty()
        val extra = taps.values.map { it.first }.filter { t -> mine.none { it.key == t.key } }
        val q = typed()
        if (q.isEmpty()) return mine + extra
        val words = foldSearchText(q)
        val hosts = found?.takeIf { it.first == q }?.second?.all.orEmpty()
        val keys = hosts.mapTo(HashSet()) { it.key }
        val near = (mine + extra).filter { it.key in keys || words in foldSearchText(it.title) || it.sub != null && words in foldSearchText(it.sub) }
        val have = near.mapTo(HashSet()) { it.key }
        return near + hosts.filter { it.key !in have }
    }

    /** One line under the list, or null: [more] when the first page was cut and nothing searches the rest. */
    fun note(more: String): String? {
        val f = first ?: return null
        val q = typed()
        val h = found?.takeIf { it.first == q }?.second
        return when {
            f.trouble != null && f.all.isNotEmpty() -> f.trouble
            q.isNotEmpty() && h?.trouble != null -> "Only listed ones are matched: the search at the host failed. ${h.trouble}"
            q.isNotEmpty() && h?.isCut == true -> "More match than the host returned. Keep typing to narrow it down."
            !f.isCut -> null
            !searches || !f.searches -> more
            q.isEmpty() -> "There are more than are listed here. Search to find them."
            else -> null
        }
    }

    /** What is not as the host had it: with true what was added. */
    fun changes(): List<Pair<Pick<T>, Boolean>> = taps.values.filter { (p, on) -> p.on != on }

    private companion object {
        const val REST = 250L
        const val MOST_QUERY = 100
    }
}

/** Several of many: they go to [done] together, once, when the sheet closes. */
fun <T> Overlays.pick(title: String, picker: Picker<T>, empty: String, more: String, done: (List<Pair<Pick<T>, Boolean>>) -> Unit) {
    openSheet(title, onClosed = { picker.changes().takeIf { it.isNotEmpty() }?.let(done) }) { sheet -> PickBody(theme, title, picker, empty, more, sheet, picker::tap) }
}

/** One of many, given at once. */
fun <T> Overlays.pickOne(title: String, picker: Picker<T>, empty: String, more: String, done: (Pick<T>) -> Unit) {
    openSheet(title) { sheet ->
        PickBody(theme, title, picker, empty, more, sheet, null) {
            sheet.close()
            done(it)
        }
    }
}

@Composable
private fun <T> PickBody(theme: Theme, title: String, picker: Picker<T>, empty: String, more: String, sheet: SheetState, many: ((Pick<T>) -> Unit)?, one: (Pick<T>) -> Unit = {}) {
    LaunchedEffect(picker) {
        if (picker.first == null) picker.load()
        picker.watch()
    }
    Column(Modifier.fillMaxWidth().sheetBottom(8.dp, keyboard = true)) {
        SheetHeader(theme, title) { if (many != null) Button(theme, "Done", small = true) { sheet.close() } }
        TextField(theme, picker.query, "Search", Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp), Icons.Search)
        val all = picker.shown()
        if (all.isEmpty()) {
            val words = if (picker.waits) "Loading…" else picker.first?.trouble ?: if (picker.query.text.isBlank()) empty else "Nothing matches"
            Text(words, Type.bodyM, theme.text.secondary, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            items(all, { it.key }) { p -> ListRow(theme, p.title, icon = p.icon, sub = p.sub, onClick = { if (many != null) many(p) else one(p) }) { if (picker.isOn(p)) Icon(Icons.Check, theme.accent.text, size = 18.dp) } }
        }
        picker.note(more)?.let { Text(it, Type.labelM, theme.text.tertiary, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
    }
}
