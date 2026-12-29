package dev.terncode.feature.thread.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.ViewedBlock

/** The pictures a work group's tools looked at, as T3 shows them under the group: there while it is closed too. */
@Composable
internal fun Viewed(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    val b = cell.block as? ViewedBlock ?: return
    Row(
        Modifier.fillMaxWidth()
            .padding(top = b.top.dp, bottom = 4.dp)
            .horizontalScroll(rememberScrollState())
            .padding(start = 46.dp, end = Space.gutter),
        Arrangement.spacedBy(8.dp),
    ) {
        for (picture in b.pictures) Attachment(theme, model.source.pictures, picture, model.workspace) { actions.openFile(picture, b.pictures) }
    }
}
