// Unchanged lines of a diff shown on demand, as T3 Code's diff expands its hunks (apps/web/src/components/DiffPanel.tsx and
// PullRequestCodeTab.tsx with a `diffFileContents` loader) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.review

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.diff.FileText
import dev.terncode.diff.LineKind
import dev.terncode.diff.PatchFile
import dev.terncode.diff.Stretch
import dev.terncode.diff.Row as DiffRow

/** The whole of a file at both sides, for the lines the patch leaves out; null when it does not come (the reader says why). */
typealias FileReader = suspend (PatchFile) -> FileText?

/** A gap that opens into its lines by a tap, the file being read once for all its gaps. */
@Composable
internal fun OpenableGap(theme: Theme, pens: Pens, model: ChangesModel, row: DiffRow.Gap, read: FileReader) {
    val header = model.patch.files[row.file].hunks.getOrNull(row.hunk)?.header.orEmpty()
    val lines = if (model.isReading(row.file)) "Reading the file…" else if (row.skipped == 1) "Show 1 line" else "Show ${row.skipped} lines"
    val start = with(LocalDensity.current) { pens.start.toDp() }
    Text(
        listOf(lines, header).filter { it.isNotEmpty() }.joinToString("  ·  "), Type.labelS, theme.accent.text,
        Modifier.fillMaxWidth().tap(theme, label = lines) { model.expand(row.file, row.hunk, read) }.padding(start = start, top = 8.dp, end = 16.dp, bottom = 8.dp),
        maxLines = 1,
    )
}

/** An unchanged line the whole file gave, drawn as the patch's own unchanged lines are. */
@Composable
internal fun ContextLine(pens: Pens, model: ChangesModel, row: DiffRow.Context, wrap: Boolean) {
    val text = remember(model.rows, row) { LineText.of(model.rows.contextText(row), Stretch.NONE) }
    val starts = if (wrap) remember(text, model.width) { pens.rows(text, model.width) } else null
    val height = with(LocalDensity.current) { (pens.line * (starts?.size ?: 1)).toDp() }
    Spacer(
        Modifier.fillMaxWidth().height(height)
            .semantics { contentDescription = "Line ${row.new}: " + text.text.trim() }
            .drawBehind { with(pens) { if (starts == null) drawLine(text, LineKind.Same, row.new, model.x) else drawWrapped(text, LineKind.Same, row.new, starts) } },
    )
}
