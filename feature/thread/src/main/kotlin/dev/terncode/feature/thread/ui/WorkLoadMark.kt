// T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx (RunFoldRow: busy while deferred work loads, "Couldn't load
// work. Tap to retry.") at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.WorkLoad

/** At the end of a work group's line: a word while its steps come, the words when they did not. */
@Composable
internal fun WorkLoadMark(theme: Theme, load: WorkLoad?, modifier: Modifier) {
    when (load) {
        WorkLoad.Loading -> Text("Loading", Type.labelS, theme.text.tertiary, modifier.padding(end = 18.dp, bottom = 16.dp).clearAndSetSemantics { }, maxLines = 1)
        WorkLoad.Failed -> Text(
            "Couldn't load work. Tap to retry.", Type.labelS, theme.status.dangerText,
            modifier.padding(start = 160.dp, end = 18.dp, bottom = 16.dp).clearAndSetSemantics { }, maxLines = 1,
        )
        null -> Unit
    }
}
