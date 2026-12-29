// The sheet follows T3 Code apps/mobile/src/features/threads/worktree-setup-card.tsx (WorktreeSetupDetails, StageRow,
// Elapsed, OutputTail) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** "Worktree setup": every stage with its time, what the script says, and while the agent has not begun, the ways out of it. */
@Composable
fun SetupSheet(theme: Theme, source: CardsSource, clockAhead: Long, close: () -> Unit) {
    val view by source.setup.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var trouble by remember { mutableStateOf("") }
    fun give(answer: CardAnswer) {
        val now = view ?: return
        busy = true
        trouble = ""
        scope.launch {
            trouble = source.answer(ThreadCard.Preparing("prepare", now), answer).orEmpty()
            busy = false
            if (trouble.isEmpty()) close()
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).sheetBottom(16.dp)) {
        SheetHeader(theme, "Worktree setup")
        val v = view
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(4.dp)) {
            if (v == null) return@Column Text("Nothing is known of it any more.", Type.bodyM, theme.text.secondary)
            for (s in v.stages) {
                StageLine(theme, s, v, clockAhead, Modifier.heightIn(min = 40.dp))
                if (s.isScript && (s.state == StageState.Running || s.state == StageState.Failed || s.tail.isNotEmpty())) SelectionContainer(Modifier.padding(start = 26.dp)) {
                    Text(
                        s.tail.joinToString("\n").ifEmpty { "No output yet" }, Type.codeBlock, if (s.state == StageState.Failed) theme.status.dangerText else theme.text.secondary,
                        Modifier.fillMaxWidth().surface(theme.bg.inset, theme.stroke.subtle, Radius.input).padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
            if (v.phase == SetupPhase.Failed && v.error.isNotEmpty()) SelectionContainer(Modifier.padding(start = 26.dp, top = 4.dp)) { Text(v.error, Type.bodyM, theme.status.dangerText) }
            if (trouble.isNotEmpty()) Text(trouble, Type.labelM, theme.status.dangerText)
            if (v.canCancel) Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
                Button(theme, "Cancel setup", Modifier.weight(1f), ButtonKind.Danger, enabled = !busy) { give(CardAnswer.Decline) }
                if (v.canWorkLocally) Button(theme, "Work locally", Modifier.weight(1f), enabled = !busy) { give(CardAnswer.WorkLocally) }
            }
        }
    }
}

@Composable
internal fun StageLine(theme: Theme, s: SetupStage, view: SetupView, clockAhead: Long, modifier: Modifier = Modifier) {
    val (icon, ink) = when (s.state) {
        StageState.Waiting -> Icons.Clock to theme.text.tertiary
        StageState.Running -> Icons.Refresh to theme.accent.text
        StageState.Done -> Icons.Check to theme.text.secondary
        StageState.Skipped -> Icons.Check to theme.text.tertiary
        StageState.Warned -> Icons.Warning to theme.status.warning
        StageState.Failed -> Icons.Close to theme.status.dangerText
    }
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "${s.title}, ${s.state.name}" }, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Icon(icon, ink, size = 16.dp)
        Text(s.title, Type.labelL, if (s.state == StageState.Waiting) theme.text.tertiary else theme.text.primary, maxLines = 1)
        Text(s.detail, Type.labelM, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
        // What was still open when the setup ended ended with it.
        if (s.state != StageState.Waiting && s.state != StageState.Skipped) SetupTime(theme, s.from, if (s.to > 0) s.to else view.to, clockAhead)
    }
}

/** From [from] to [to], or counting while [to] is 0. */
@Composable
internal fun SetupTime(theme: Theme, from: Long, to: Long, clockAhead: Long) {
    if (from <= 0) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis() + clockAhead) }
    if (to <= 0) LaunchedEffect(from, clockAhead) {
        while (true) {
            now = System.currentTimeMillis() + clockAhead
            delay(1000 - (now - from).mod(1000L))
        }
    }
    Text(setupTime((if (to > 0) to else now) - from, live = to <= 0), Type.labelM, theme.text.tertiary, maxLines = 1)
}

/** `0.4s` of what is over, else `8s`, `2m 05s`, `1h 02m`. */
internal fun setupTime(ms: Long, live: Boolean): String {
    val s = maxOf(0, ms) / 1000
    return when {
        s < 10 && !live -> "$s.${maxOf(0, ms) % 1000 / 100}s"
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m ${"%02d".format(s % 60)}s"
        else -> "${s / 3600}h ${"%02d".format(s % 3600 / 60)}m"
    }
}
