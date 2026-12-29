// One commit of a pull request, as T3 Code shows it at 2fe9f932 (MIT, see NOTICE): apps/mobile/src/features/pull-requests/
// PullRequestRouteScreen.tsx ("Commit changes": the diff read with `commit`, without comments or viewed marks).
package dev.terncode.feature.pulls

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.page.Loaded
import dev.terncode.design.page.PageFailed
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.here
import dev.terncode.design.tokens.Theme
import dev.terncode.diff.Patch
import dev.terncode.diff.PatchReader
import dev.terncode.feature.review.PatchView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put

/** What one commit of [key] changes. [sha]: its full id. Main thread. */
@Stable
class CommitModel(private val calls: MachineCalls, val key: PullKey, val sha: String) {
    var patch by mutableStateOf<Loaded<Patch>>(Loaded.Waiting)
        private set
    var cursor by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    private val parts = ArrayList<Patch>()

    suspend fun load(from: String? = null) {
        if (busy) return
        busy = true
        try {
            val answer = calls.http("api/pull-requests/diff", key.payload {
                put("commit", sha)
                from?.let { put("cursor", it) }
            }, LONG)
            val json = answer.value
            if (json == null) {
                if (parts.isEmpty()) patch = Loaded.Failed(said(answer, calls.name).orEmpty())
                return
            }
            if (from == null) parts.clear()
            parts += withContext(Dispatchers.Default) { PatchReader.read(json.words("patch")) }
            patch = Loaded.Here(Patch.of(parts.toList()))
            cursor = json.text("nextCursor")
            // A file too large for the page is named, as the pull request's own changes do.
            json.list("omittedFileStats").takeIf { it.isNotEmpty() }?.let { withheld = it.map { f -> f.words("path") } }
        } finally {
            busy = false
        }
    }

    var withheld by mutableStateOf<List<String>>(emptyList())
        private set

    private companion object {
        const val LONG = 60_000L
    }
}

@Composable
fun PullCommit(theme: Theme, model: CommitModel, host: PullHost) {
    LaunchedEffect(model) { if (model.patch.here == null) model.load() }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, "Commit changes", onBack = host::back)
        HairlineProgress(theme, model.busy)
        PageWords(theme, "${model.sha.take(7)} of #${model.key.number}")
        when (val p = model.patch) {
            Loaded.Waiting -> PageWords(theme, "Loading changes…", Modifier.weight(1f))
            is Loaded.Failed -> Column(Modifier.weight(1f)) { PageFailed(theme, p.words) { scope.launch { model.load() } } }
            is Loaded.Here -> if (p.value.isEmpty) PageWords(theme, "This commit changes no file.", Modifier.weight(1f)) else {
                PatchView(theme, p.value, Modifier.weight(1f), end = {
                    Column(Modifier.padding(16.dp)) {
                        val next = model.cursor
                        if (next != null) Button(theme, "Load more files", Modifier.fillMaxWidth(), enabled = !model.busy) { scope.launch { model.load(next) } }
                        if (model.withheld.isNotEmpty()) PageWords(theme, "Too large to show here: ${model.withheld.joinToString { it.substringAfterLast('/') }}")
                    }
                })
            }
        }
    }
}
