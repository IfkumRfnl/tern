package dev.terncode.shell

// The comment sheet of a review: after T3 Code apps/mobile/src/features/review/ReviewCommentComposerSheet.tsx (origin/main
// 678a906e): the lines it is about, the words and pictures; Comment puts it into the thread's draft at once.

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Chip
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextArea
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.diff.LineKind
import dev.terncode.diff.PatchFile
import dev.terncode.diff.ReviewComment
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.live.Drafts
import dev.terncode.live.PickedUri

/** Opens the sheet for a comment on lines [a] to [b] of [f]; [done] gets its words, and its pictures go into [key]'s draft. */
internal fun Overlays.reviewComment(app: AppModel, key: ThreadKey, f: PatchFile, a: Int, b: Int, start: String, done: (String) -> Unit) {
    openSheet("Add comment") { sheet -> CommentSheet(theme, sheet, app, key, f, a, b, start, done) }
}

/** T3's label of the lines: `Line 12`, `Lines 12-15`, or how many. */
internal fun linesLabel(f: PatchFile, a: Int, b: Int): String {
    val first = ReviewComment.excerptLine(f, a).let { it.new ?: it.old }
    val last = ReviewComment.excerptLine(f, b).let { it.new ?: it.old }
    return when {
        a == b -> if (first != null) "Line $first" else "File comment"
        first != null && last != null && first < last -> "Lines $first-$last"
        else -> "${b - a + 1} lines selected"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommentSheet(theme: Theme, sheet: SheetState, app: AppModel, key: ThreadKey, f: PatchFile, a: Int, b: Int, start: String, done: (String) -> Unit) {
    val text = rememberTextFieldState(start)
    val focus = remember { FocusRequester() }
    val picked = remember { mutableStateListOf<Uri>() }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MOST_PICTURES)) { picked += it }
    val context = LocalContext.current
    // A picture pasted, or put in by the keyboard, joins those picked; its words go into the field as ever.
    val paste = remember(context) {
        ReceiveContentListener { content ->
            if (!content.hasMediaType(MediaType.Image)) return@ReceiveContentListener content
            content.consume { item ->
                val uri = item.uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT && context.contentResolver.getType(it)?.startsWith("image/") == true }
                if (uri != null && picked.size < MOST_PICTURES) picked += uri
                uri != null
            }
        }
    }
    val may by remember { derivedStateOf { text.text.isNotBlank() } }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxWidth().sheetBottom(16.dp, keyboard = true)) {
        SheetHeader(theme, if (start.isEmpty()) "Add comment" else "Edit comment")
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            Text("${f.path.substringAfterLast('/')} · ${linesLabel(f, a, b)}", Type.labelS, theme.text.secondary, maxLines = 1)
            Lines(theme, f, a, b)
            TextArea(theme, text, "Comment", Modifier.focusRequester(focus).contentReceiver(paste), min = 80.dp)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                IconButton(theme, Icons.Plus, "Add image") {
                    runCatching { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                }
                if (picked.isNotEmpty()) Chip(theme, if (picked.size == 1) "1 picture" else "${picked.size} pictures", icon = Icons.Close) { picked.clear() }
                Spacer(Modifier.weight(1f))
                fun give() {
                    sheet.close()
                    done(text.text.toString().trim())
                    val backend = app.phone?.backend ?: return
                    // T3 appendComposerDraftAttachments: the pictures join the thread's message beside the comment.
                    if (picked.isNotEmpty()) backend.attachments.add(Drafts.key(key.environmentId, key.threadId), picked.toList().map { uri -> { PickedUri(context.applicationContext, uri).picked() } })
                }
                // T3: the lines alone, to write about in the message itself.
                if (!may) Button(theme, "Quote", onClick = ::give)
                Button(theme, "Comment", Modifier.widthIn(min = 120.dp), ButtonKind.Primary, icon = Icons.ArrowUp, enabled = may, onClick = ::give)
            }
        }
    }
}

/** The lines the comment is about, at most [PREVIEW] of them. */
@Composable
private fun Lines(theme: Theme, f: PatchFile, a: Int, b: Int) = Column(Modifier.fillMaxWidth().surface(theme.bg.inset, theme.stroke.subtle, Radius.input).padding(vertical = 6.dp)) {
    val scroll = rememberScrollState()
    for (i in a..minOf(b, a + PREVIEW - 1)) {
        val kind = f.kind(i)
        val (sign, bg, ink) = when (kind) {
            LineKind.Added -> Triple("+", theme.code.diff.addBg, theme.code.diff.addText)
            LineKind.Removed -> Triple("−", theme.code.diff.delBg, theme.code.diff.delText)
            LineKind.Same -> Triple(" ", theme.bg.inset, theme.text.primary)
        }
        Row(Modifier.fillMaxWidth().background(bg).horizontalScroll(scroll).padding(horizontal = 10.dp, vertical = 1.dp)) {
            Text("$sign ${f.text(i).removeSuffix("\r")}", Type.codeS, ink, maxLines = 1)
        }
    }
    if (b - a + 1 > PREVIEW) Text("${b - a + 1 - PREVIEW} more lines", Type.labelS, theme.text.tertiary, Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
}

private const val PREVIEW = 5
private const val MOST_PICTURES = 8
