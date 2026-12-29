// The fold's line follows T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx (`MarkdownDetailsFold`) at 2fe9f932
// (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.DetailsBlock

private val DetailsPress = PressLook(radius = 8.dp)

/** A `<details>` fold of a message: its summary after a chevron; a tap opens or closes what it holds. */
@Composable
internal fun DetailsItem(theme: Theme, model: ThreadModel, cell: BlockCell) {
    Box(Modifier.fillMaxWidth().block(model, cell)) {
        Spacer(
            Modifier.matchParentSize()
                .tap(theme, DetailsPress) { model.toggleDetails(cell.key) }
                .semantics {
                    val b = cell.block as? DetailsBlock ?: return@semantics
                    role = Role.Button
                    contentDescription = b.label.text
                    stateDescription = if (b.open) "Expanded" else "Collapsed"
                },
        )
    }
}
