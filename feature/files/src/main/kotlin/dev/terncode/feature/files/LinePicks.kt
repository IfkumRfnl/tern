// Lines of a file picked to go into the message, after T3 Code apps/mobile/src/features/files/ThreadFilesRouteScreen.tsx
// (quote selected lines) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.ask
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** The first tap picks a line, the next stretches to there, one more begins anew. Lines count from 1. */
@Stable
internal class LinePicks {
    var on by mutableStateOf(false)
    var range by mutableStateOf<IntRange?>(null)
        private set

    fun tap(line: Int) {
        val now = range
        range = if (now != null && now.first == now.last && now.first != line) minOf(now.first, line)..maxOf(now.first, line) else if (now == line..line) null else line..line
    }

    fun end() {
        on = false
        range = null
    }
}

@Composable
internal fun PickBar(theme: Theme, picks: LinePicks, text: String, path: String, host: FileHost, overlays: Overlays?) {
    BackHandler { picks.end() }
    val range = picks.range
    fun send(comment: String) {
        val r = range ?: return
        host.quote?.invoke(path, r.first, linesOf(text, r), comment)
        picks.end()
    }
    Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 16.dp, vertical = 9.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        val words = if (range == null) "Tap the first line, then the last" else if (range.first == range.last) "Line ${range.first}" else "Lines ${range.first} to ${range.last}"
        Text(words, Type.labelM, theme.text.secondary, Modifier.weight(1f), maxLines = 1)
        if (range != null) {
            if (overlays != null) Chip(theme, "Comment", icon = Icons.Compose) { overlays.ask("Comment", "Your comment", "Add", about = words, long = true) { send(it) } }
            Chip(theme, "Quote", tone = ChipTone.Accent, icon = Icons.Select) { send("") }
        }
        Chip(theme, "Cancel") { picks.end() }
    }
}

/** As they are written, not as they are drawn. */
internal fun linesOf(text: String, range: IntRange): List<String> = text.replace("\r\n", "\n").split('\n').drop(range.first - 1).take(range.last - range.first + 1)
