package dev.terncode.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.int
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.diff.Patch
import dev.terncode.diff.PatchFile
import dev.terncode.diff.ReviewComment
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.review.FileFilter
import dev.terncode.feature.review.PatchExtras
import dev.terncode.live.ChangesPart
import dev.terncode.live.ContextDesk
import dev.terncode.live.ContextPiece
import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A comment at lines, said to the agent as T3's `review-comment` record (contracts composerContext.ts): T3 shows it as a card. */
internal class LineNote(val comment: ReviewComment, val end: Int, val id: String = UUID.randomUUID().toString()) {
    val path: String get() = comment.filePath
    val body: String get() = comment.text

    fun piece(): ContextPiece = ContextPiece(id, comment.label.take(LABEL), buildJsonObject {
        put("version", 1)
        put("kind", "review-comment")
        put("contextId", id)
        put("label", comment.label.take(LABEL))
        put("sectionId", comment.sectionId)
        put("sectionTitle", comment.sectionTitle)
        put("filePath", comment.filePath.take(PATH))
        put("startIndex", comment.startIndex)
        put("endIndex", comment.endIndex)
        put("rangeLabel", comment.rangeLabel.take(PATH))
        put("text", comment.text.take(TEXT))
        put("diff", comment.diff.take(DIFF))
        put("fenceLanguage", comment.fence)
    })

    companion object {
        // The limits of contracts composerContext.ts.
        private const val LABEL = 200
        private const val PATH = 2_048
        private const val TEXT = 16_000
        private const val DIFF = 32_000

        /** A piece of the draft that is a comment at lines of a review; not a pull request's record, which names no lines. */
        fun of(p: ContextPiece): LineNote? {
            val r = p.record
            if (r.text("kind") != "review-comment" || r.text("sectionId") == null || r["endIndex"] == null) return null
            val c = ReviewComment(r.words("sectionId"), r.words("sectionTitle"), r.words("filePath"), r.int("startIndex"), r.int("endIndex"), r.words("rangeLabel"), r.words("text"), r.words("diff"), r.text("fenceLanguage") ?: "diff")
            return LineNote(c, c.endIndex, p.id)
        }
    }
}

/**
 * The review comments in a thread's draft, as T3's `appendReviewCommentToDraft` puts them there at once; they stay drawn
 * under their lines while the draft has them (T3 `parseReviewInlineComments`).
 */
@Stable
internal class ReviewDrafts(private val contexts: ContextDesk, private val key: ThreadKey) : AutoCloseable {
    var all by mutableStateOf(read())
        private set
    private val watch = contexts.observe { all = read() }

    private fun read(): List<LineNote> = contexts[key].mapNotNull(LineNote::of)

    /** [old] goes, [new] comes in its place. */
    fun put(old: LineNote?, new: LineNote?) {
        old?.let { contexts.remove(key, it.id) }
        new?.let { contexts.add(key, it.piece()) }
        all = read()
    }

    override fun close() = watch.close()
}

/** T3's section of the review a comment is in: `git:working-tree`, `git:branch-range`, `turn:3`; "thread" is Tern's own. */
internal fun sectionOf(part: ChangesPart): Pair<String, String> = when (part) {
    ChangesPart.Thread -> "thread" to "This thread"
    ChangesPart.Uncommitted -> "git:working-tree" to "Uncommitted"
    ChangesPart.Branch -> "git:branch-range" to "Changes"
    is ChangesPart.Turn -> "turn:${part.number}" to "Turn ${part.number}"
}

/**
 * A tap on a line writes, in [write]'s sheet; a long press offers a stretch from it or its copy. [viewed]: the files of this
 * section marked as read, by path.
 */
@Stable
internal class NoteExtras(
    private val patch: Patch, private val drafts: ReviewDrafts, private val overlays: Overlays, private val part: ChangesPart,
    private val viewed: SnapshotStateMap<String, Boolean>, private val filter: FileFilter, private val copy: (String) -> Unit,
    private val write: (f: PatchFile, a: Int, b: Int, before: LineNote?, done: (String) -> Unit) -> Unit,
) : PatchExtras {
    private var held by mutableStateOf<Pair<Int, Int>?>(null)
    override val canComment: Boolean get() = true
    private val section = sectionOf(part)

    /** Of this section, as the draft has them now. */
    private val notes: List<LineNote> get() = drafts.all.filter { it.comment.sectionId == section.first }

    override fun isRead(file: PatchFile): Boolean = viewed[file.path] == true

    override fun read(file: PatchFile, on: Boolean) {
        viewed[file.path] = on
        if (on) filter.marked(file.path)
    }

    override fun tap(file: Int, line: Int) {
        val from = held?.takeIf { it.first == file }?.second ?: line
        held = null
        val a = minOf(from, line)
        val b = maxOf(from, line)
        val f = patch.files[file]
        val before = notes.firstOrNull { it.path == f.path && it.end == b }
        val start = before?.comment?.startIndex?.takeIf { from == line } ?: a
        write(f, start, b, before) { text -> drafts.put(before, note(f, start, b, text)) }
    }

    /** The comment [text] at lines [a] to [b] of [f] in this section. */
    private fun note(f: PatchFile, a: Int, b: Int, text: String) = LineNote(ReviewComment.of(section.first, section.second, f, a, b, text), b)

    override fun hold(file: Int, line: Int) {
        val choices = listOf(Choice(true, "Comment on lines from here", "Then tap the last one", Icons.Compose), Choice(false, "Copy line", icon = Icons.Copy))
        overlays.choose("Line", choices, find = false) { stretch ->
            if (!stretch) return@choose copy(patch.files[file].text(line).removeSuffix("\r"))
            held = file to line
            overlays.toast("Now tap the last line")
        }
    }

    override fun isHeld(file: Int, line: Int): Boolean = held == file to line

    override fun has(file: Int, line: Int): Boolean = notes.any { it.path == patch.files[file].path && it.end == line }

    @Composable
    override fun Below(theme: Theme, file: Int, line: Int) {
        for (n in notes.filter { it.path == patch.files[file].path && it.end == line }) Column(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().surface(theme.accent.subtle, radius = Radius.card).padding(14.dp), Arrangement.spacedBy(8.dp)) {
            Text("In the message · ${n.comment.rangeLabel}", Type.labelS, theme.text.tertiary)
            if (n.body.isNotEmpty()) Text(n.body, Type.bodyM, theme.text.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(theme, "Edit", small = true) { tap(file, line) }
                Button(theme, "Remove", kind = ButtonKind.Quiet, small = true) { drafts.put(n, null) }
            }
        }
    }
}
