// What a context chip of a sent message holds, whole, after T3 Code apps/mobile/src/components/ComposerContextSheet.tsx at
// ff1c5d1081 (MIT, see NOTICE).
package dev.terncode.shell

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.terncode.calls.at
import dev.terncode.calls.int
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.serialization.json.JsonElement

/** A context record as it is read: where it is from, what was said about it, and the lines themselves. */
internal class ContextShown(val title: String, val about: String, val words: String, val code: String, val isDiff: Boolean = false) {
    /** For the clipboard. */
    val whole: String get() = listOf(words, code).filter { it.isNotEmpty() }.joinToString("\n\n").ifEmpty { title }

    companion object {
        fun of(record: JsonElement, label: String): ContextShown {
            val title = record.text("label")?.ifEmpty { null } ?: label
            fun about(vararg parts: String) = parts.filter { it.isNotBlank() }.joinToString("\n")
            return when (record.text("kind")) {
                "terminal" -> ContextShown(record.words("terminalLabel").ifEmpty { title }, "Lines ${record.int("lineStart")}–${record.int("lineEnd")}", "", record.words("text"))
                "review-comment" -> {
                    val pull = record.at("pullRequest")?.let { "#${it.int("number")} · ${it.words("title")}\n${it.words("headBranch")} → ${it.words("baseBranch")}" }.orEmpty()
                    val lines = record.words("diff")
                    ContextShown(title, about(pull, record.words("filePath"), record.words("rangeLabel")), record.words("text"), lines, isDiff = !record.words("sectionId").startsWith("file:"))
                }
                "element", "preview-annotation" -> ContextShown(
                    title, about(record.words("pageTitle"), record.words("pageUrl"), record.words("selector")), record.words("comment").ifEmpty { record.words("targetSummary") },
                    record.words("htmlPreview").ifEmpty { record.texts("styleChanges").joinToString("\n") },
                )
                else -> ContextShown(title, "", record.words("text"), "")
            }
        }
    }
}

internal fun Overlays.context(c: ContextShown, copy: (String) -> Unit) = openSheet(c.title) { sheet -> ContextSheet(theme, sheet, c, copy) }.let { }

@Composable
private fun ContextSheet(theme: Theme, sheet: SheetState, c: ContextShown, copy: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).sheetBottom(16.dp)) {
        SheetHeader(theme, c.title)
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            if (c.about.isNotEmpty()) Text(c.about, Type.labelM, theme.text.secondary)
            if (c.words.isNotEmpty()) Text(c.words, Type.bodyM, theme.text.primary)
            if (c.code.isNotEmpty()) Box(Modifier.fillMaxWidth().surface(theme.bg.inset, theme.stroke.subtle, Radius.input).horizontalScroll(rememberScrollState()).padding(12.dp)) {
                BasicText(remember(c, theme) { if (c.isDiff) tinted(c.code, theme) else AnnotatedString(c.code) }, style = Type.codeS.copy(color = theme.text.primary), softWrap = false)
            }
            Button(theme, "Copy", Modifier.fillMaxWidth(), icon = Icons.Copy) {
                sheet.close()
                copy(c.whole)
            }
        }
    }
}

private fun tinted(diff: String, theme: Theme) = buildAnnotatedString {
    diff.lineSequence().forEachIndexed { i, line ->
        if (i > 0) append('\n')
        val ink = when (line.firstOrNull()) {
            '+' -> theme.code.diff.addText
            '-' -> theme.code.diff.delText
            else -> null
        }
        if (ink == null) append(line) else withStyle(SpanStyle(color = ink)) { append(line) }
    }
}
