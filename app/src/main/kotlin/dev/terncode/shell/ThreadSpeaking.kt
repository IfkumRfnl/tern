// The hook follows T3 Code apps/mobile/src/features/threads/useThreadStatusAnnouncements.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalView
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.view.ViewPhase
import dev.terncode.live.LiveThread
import dev.terncode.live.ThreadSpeaker
import dev.terncode.live.ThreadSpeech
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tells TalkBack when the open thread starts working, needs the user, or finishes ("Working", "Needs approval",
 * "Needs your input", "Done", "Failed", "Stopped"). Only while the thread is in front; shown again, it starts from a
 * silent baseline. A frame that is not live yet replays nothing. A provider's subagent says nothing, as in T3.
 */
@Composable
internal fun SpeakThread(app: AppModel, live: LiveThread?, key: ThreadKey, active: State<Boolean>) {
    if (live == null) return
    val view = LocalView.current
    val stale = remember(live) { AtomicBoolean(true) }
    LaunchedEffect(live) { snapshotFlow { active.value }.collect { if (!it) stale.set(true) } }
    DisposableEffect(live, view) {
        val speaker = ThreadSpeaker()
        val handle = live.watch { seen, _ ->
            if (stale.getAndSet(false)) speaker.forget()
            if (!active.value || live.isSubagent) return@watch stale.set(true)
            if (seen.phase != ViewPhase.Live) return@watch
            val request = app.phone?.backend?.inbox?.row(key)?.request?.let { it.id to (it.kind == RequestKind.Question) }
            val words = speaker.heard(ThreadSpeech.input(seen.runs, seen.requests, request)) ?: return@watch
            @Suppress("DEPRECATION")
            view.post { view.announceForAccessibility(words) }
        }
        onDispose { handle.close() }
    }
}
