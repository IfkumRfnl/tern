// The line follows T3 Code apps/mobile/src/features/threads/thread-work-log.tsx and QuestionAnswerHistory.tsx at bd8b92385,
// MIT, see NOTICE.
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.Answered
import dev.terncode.feature.thread.model.AnswersBlock

/** The question at the left, what was answered beside it in at most half of the line; a tap opens each question with its answer and files. */
@Composable
internal fun Answers(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    val b = cell.block as? AnswersBlock ?: return
    var open by rememberSaveable(b.key.toString()) { mutableStateOf(false) }
    val heading = remember(b.all) { Answered.heading(b.all) }
    val preview = remember(b.all) { Answered.preview(b.all) }
    Column(Modifier.padding(top = b.top.dp).fillMaxWidth()) {
        BoxWithConstraints(
            Modifier.padding(horizontal = 8.dp).fillMaxWidth()
                .tap(theme, AnswersPress) { open = !open }
                .semantics(mergeDescendants = true) {
                    contentDescription = "$heading: $preview"
                    stateDescription = if (open) "Expanded" else "Collapsed"
                }
                .padding(horizontal = 8.dp),
        ) {
            val half = maxWidth / 2
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Question, theme.text.tertiary, size = 16.dp)
                Spacer(Modifier.width(12.dp))
                Text(heading, Type.labelM, theme.text.secondary, Modifier.weight(1f, fill = false), maxLines = 1)
                if (preview.isNotEmpty()) Text(preview, Type.labelM, if (open) theme.text.secondary else theme.text.primary, Modifier.padding(start = 8.dp).widthIn(max = half), maxLines = 1)
            }
        }
        if (open) Column(Modifier.padding(start = 44.dp, end = 16.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            for (a in b.all) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (a.question.isNotEmpty()) Text(a.question, Type.labelM, theme.text.secondary)
                if (a.text.isNotEmpty()) Text(a.text, Type.bodyM, theme.text.primary, Modifier.padding(start = 12.dp))
                if (a.files.isNotEmpty()) Row(Modifier.padding(start = 12.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    for (file in a.files) Attachment(theme, model.source.pictures, file, model.workspace) { actions.openFile(file, a.files) }
                }
            }
            CopyButton(theme, "Copy questions and answers") { actions.copyText(Answered.copy(b.all)) }
        }
    }
}

private val AnswersPress = PressLook(radius = Radius.input)
