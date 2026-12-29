package dev.terncode.feature.thread.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.view.AttachmentMark

/** The pictures a tool answered with, above its words in its open row, as T3's work log shows them; a tap opens them to swipe through. */
@Composable
internal fun ToolPictures(theme: Theme, model: ThreadModel, pictures: List<AttachmentMark>, actions: ItemActions) {
    if (pictures.isEmpty()) return
    Row(Modifier.padding(bottom = 6.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        for (picture in pictures) Attachment(theme, model.source.pictures, picture, model.workspace) { actions.openFile(picture, pictures) }
    }
}
