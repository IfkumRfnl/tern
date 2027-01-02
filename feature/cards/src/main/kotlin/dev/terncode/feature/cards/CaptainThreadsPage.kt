// What a row says and does follows T3 Code apps/mobile/src/features/threads/ThreadAgentsSheet.tsx at b8e36dc67 (MIT, see NOTICE). The looks are Tern's.
package dev.terncode.feature.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.anchor
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.flow.StateFlow

/** In the order they are shown. */
enum class CaptainGroup(val tone: AgentTone) {
    NeedsYou(AgentTone.Waiting), Working(AgentTone.Working), Waiting(AgentTone.Waiting), Failed(AgentTone.Failed), Done(AgentTone.Done), Stopped(AgentTone.Stopped),
}

/**
 * [status]: in a word. [from], [to]: when it ran, in milliseconds; 0 when that is not known, [to] also while it runs. [detail]: what it
 * asks, or why it failed. [environmentId], [place]: of another machine. [depth]: below how many others of this list it is.
 */
@Immutable
data class CaptainThread(
    val id: String, val title: String, val group: CaptainGroup, val status: String, val detail: String = "", val model: String = "", val from: Long = 0, val to: Long = 0,
    val environmentId: String = "", val place: String = "", val depth: Int = 0, val pull: Int = 0, val asks: Boolean = false, val canLeave: Boolean = false, val canDelete: Boolean = false,
)

/** [about]: what goes on in all of them, and the model when it is the same everywhere: the rows leave it out then. */
@Immutable
data class CaptainThreads(val about: String = "", val threads: List<CaptainThread> = emptyList())

/** What the page does with a thread. */
interface CaptainThreadsHost {
    val clockAhead: Long
    fun open(thread: CaptainThread)
    fun menu(thread: CaptainThread, at: Rect)
    fun openPull(thread: CaptainThread)
}

/** The threads a captain runs, those that need the user first, each above its own. */
@Composable
fun CaptainThreadsPage(theme: Theme, source: StateFlow<CaptainThreads>, host: CaptainThreadsHost, onBack: () -> Unit) {
    val all = source.collectAsState().value
    Page(theme, "Threads", onBack, head = if (all.about.isEmpty()) null else ({ Text(all.about, Type.labelM, theme.text.secondary, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) })) {
        if (all.threads.isEmpty()) item("none") { PageWords(theme, "No threads yet") }
        items(all.threads, { "${it.environmentId}/${it.id}" }) { CaptainRow(theme, it, host) }
    }
}

@Composable
private fun CaptainRow(theme: Theme, t: CaptainThread, host: CaptainThreadsHost) {
    val at = remember { Anchor() }
    val menu = if (t.canLeave || t.canDelete) ({ host.menu(t, at.bounds()) }) else null
    Row(
        Modifier.anchor(at).tap(theme, label = if (t.asks) "Shows its request in the captain's chat" else "Open the thread", onLongClick = menu) { host.open(t) }
            .fillMaxWidth().defaultMinSize(minHeight = 60.dp).padding(start = 16.dp + 20.dp * minOf(t.depth, 4), end = 16.dp, top = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        val dot = dot(theme, t.group.tone)
        Spacer(Modifier.size(8.dp).drawBehind { drawCircle(dot) })
        Column(Modifier.weight(1f)) {
            Text(t.title, Type.bodyM, theme.text.primary, maxLines = 1)
            if (t.detail.isNotEmpty()) Text(t.detail, Type.labelM, if (t.group == CaptainGroup.Failed) theme.status.dangerText else theme.text.secondary, maxLines = 3)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t.status, Type.labelM, if (t.asks) theme.status.warning else theme.text.secondary, maxLines = 1)
                if (t.from > 0) {
                    Text(" · ", Type.labelM, theme.text.tertiary)
                    SetupTime(theme, t.from, t.to, host.clockAhead)
                }
                val rest = listOfNotNull(t.place.ifEmpty { null }?.let { "on $it" }, t.model.ifEmpty { null })
                if (rest.isNotEmpty()) Text(rest.joinToString(" · ", " · "), Type.labelM, theme.text.tertiary, Modifier.weight(1f, fill = false), maxLines = 1)
            }
        }
        if (t.pull > 0) Text("#${t.pull}", Type.labelM, theme.accent.text, Modifier.tap(theme, label = "Open pull request ${t.pull}") { host.openPull(t) }.padding(8.dp))
    }
}
