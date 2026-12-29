// Follows T3 Code apps/mobile/src/features/read-aloud/ReadAloudButton.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.view.ReadsAloud
import dev.terncode.feature.thread.view.SpokenStep

/** In a composition of its own: a step of the reading draws this button and not the reply. */
@Composable
internal fun AloudButton(theme: Theme, aloud: ReadsAloud, messageId: String, onPress: () -> Unit) {
    if (!aloud.isOffered) return
    val step = aloud.stepOf(messageId)
    val haptics = LocalHapticFeedback.current
    IconButton(
        theme, if (step == SpokenStep.Quiet) Icons.Speaker else if (step == SpokenStep.Paused) Icons.Play else Icons.Stop,
        when (step) { SpokenStep.Quiet -> "Read aloud"; SpokenStep.Preparing -> "Cancel speech generation"; SpokenStep.Reading -> "Stop reading"; SpokenStep.Paused -> "Resume reading" },
        size = 18.dp, color = if (step == SpokenStep.Quiet) theme.text.secondary else theme.accent.text,
    ) {
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        onPress()
    }
}
