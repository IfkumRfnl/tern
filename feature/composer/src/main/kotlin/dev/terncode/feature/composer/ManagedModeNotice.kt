package dev.terncode.feature.composer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.ComposerState

/**
 * T3's `ManagedRuntimeModeNotice` (apps/mobile/src/features/threads/ManagedRuntimeModeNotice.tsx at 678a906e, MIT, see NOTICE):
 * the thread's mode is above what the machine allows, so every send is refused; the way out is one tap.
 */
internal object ManagedMode {
    /** The reason, while it is why a send is refused. */
    fun denial(state: ComposerState): String? = state.models.accessDenied[state.run.access]?.takeIf { it == state.models.refused }

    /** T3 `clampManagedRuntimeMode`: the most the thread may have, below what it has. */
    fun target(state: ComposerState): Access? = Access.entries.filter { it < state.run.access && it !in state.models.accessDenied }.maxOrNull()
}

@Composable
internal fun ManagedModeNotice(theme: Theme, control: ComposerControl) {
    val state = control.state
    val denial = ManagedMode.denial(state) ?: return
    val target = ManagedMode.target(state)
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text("$denial Switch this thread's mode to continue.", Type.labelM, theme.text.secondary)
        if (target != null) Button(theme, "Switch to ${target.label}", small = true) { control.run.setAccess(target) }
    }
}
