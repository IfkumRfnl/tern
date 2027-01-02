package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.MenuAlign
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.AgentBlock
import dev.terncode.feature.thread.model.AgentCard
import dev.terncode.feature.thread.model.ArtifactTemplates
import dev.terncode.feature.thread.model.AttachmentsBlock
import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.Citations
import dev.terncode.feature.thread.model.CodeBlock
import dev.terncode.feature.thread.model.CodeInfo
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.EntryKind
import dev.terncode.feature.thread.model.FoldBlock
import dev.terncode.feature.thread.model.MoreBlock
import dev.terncode.feature.thread.model.NoteBlock
import dev.terncode.feature.thread.model.PageRef
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.model.SenderBlock
import dev.terncode.feature.thread.model.SpokenPlaces
import dev.terncode.feature.thread.model.StatusLine
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.ViewedBlock
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.markdown.CodeKind
import dev.terncode.markdown.Target
import dev.terncode.markdown.TargetKind

/** What can be done with the messages and the thread: menus, taps on links, what a screen reader offers. Main thread. */
@Stable
internal class MessageActions(private val model: ThreadModel, private val overlays: Overlays, private val host: ThreadHost, private val pages: Pages) : ItemActions {
    // Items

    override fun copyCode(b: CodeBlock) = host.copy(b.code.all)

    override fun copyText(text: String) = host.copy(text)

    override fun openCode(b: CodeBlock) = pages.open(Page.Code(b.info, b.code.all, b.lines))

    override fun openPatch(path: String, diff: String) =
        pages.open(Page.Code(CodeInfo(CodeKind.CODE, "diff", path.substringAfterLast('/'), path), diff, diff.count { it == '\n' } + 1))

    override fun copyReply(b: ActsBlock) {
        model.entryOf(b.key)?.text?.let { host.copy(it.text) }
    }

    override fun shareReply(b: ActsBlock) {
        model.entryOf(b.key)?.text?.text?.takeIf { it.isNotBlank() }?.let(host::share)
    }

    override val aloud get() = host.aloud

    override fun readAloud(b: ActsBlock) {
        model.entryOf(b.key)?.text?.text?.let { host.aloud?.press(b.messageId, it) }
    }

    override fun reads(message: Entry) = SpokenMarks.canRead(message, host.aloud)

    override fun readFrom(message: Entry, key: BlockKey, at: Int) {
        val words = message.text ?: return
        host.aloud?.readFrom(words.messageId, words.text) { SpokenPlaces(it, message.blocks).from(key, at) }
    }

    override fun openThread(href: String, title: String) = host.openMention(Target(TargetKind.THREAD, href, title))

    override val savePlan: ((ActsBlock) -> Unit)?
        get() = host.savePlan?.let { save -> { b -> model.entryOf(b.key)?.text?.let { save(it.text) } } }

    @Composable
    override fun Rendered(theme: Theme, page: PageRef, modifier: Modifier) = host.Rendered(theme, page, modifier.keepsEnd())

    override fun openPage(page: PageRef) = host.openPage(page)

    override fun openAgent(card: AgentCard) {
        card.link?.let { host.openMention(Target(TargetKind.THREAD, it, card.title)) }
    }

    override fun openAgents(b: FoldBlock) = overlays.openAgents(model, if (b.live) null else model.agentsOf(b.key), host::account, ::openAgent)

    @Composable
    override fun Drawing(theme: Theme, b: CodeBlock, plain: @Composable () -> Unit) = host.Drawing(theme, b.info.kind == CodeKind.MATH, b.code.all, Modifier.padding(top = b.top.dp).keepsEnd(), { openCode(b) }, plain)

    /** What comes late and is of another height than its place: an end that was in sight stays in sight. */
    private fun Modifier.keepsEnd() = onSizeChanged { if (model.follow.follows) model.toEnd() }

    override fun fork(b: ActsBlock) = if (host.readOnly) Unit else model.send(ThreadAction.Fork(b.messageId))

    override fun openFile(file: AttachmentMark) = openFile(file, listOf(file))

    /** A picture opens among the others of its message. */
    override fun openFile(file: AttachmentMark, message: List<AttachmentMark>) = if (file.image) pages.open(Page.Picture(Gallery.of(file, message))) else host.openAttachment(file)

    override fun holdPicture(file: AttachmentMark) = pictureMenu(overlays, file, host::picture)

    override fun openVideo(file: AttachmentMark, at: Int) = pages.open(Page.Video(file, at))

    override fun tap(cell: BlockCell, at: Offset) {
        // A tap away from a selection ends it, as in a text view.
        if (model.selection.active) return model.selection.clear()
        val drawn = cell.drawn() ?: return
        val x = if (drawn.reach > 0f) model.scroll(cell.key).x else 0f
        drawn.targetAt(at.x + x, at.y)?.let { return open(it) }
        // Only while the reply is read: that word is read next.
        model.spoken.tapped(cell, at)?.let { (message, from) -> host.aloud?.seek(message, from) }
    }

    /** What is written in a message is not trusted: only plain web and mail addresses leave the app. */
    private fun open(target: Target) {
        val link = if (target.kind == TargetKind.IMAGE) target.link ?: target else target
        when {
            link.kind == TargetKind.LINK && ArtifactTemplates.promptOf(link.href) != null -> if (!host.readOnly) host.useTemplate(ArtifactTemplates.promptOf(link.href)!!)
            link.kind != TargetKind.LINK && link.kind != TargetKind.IMAGE -> host.openMention(link)
            OPENED.any { link.href.startsWith(it, ignoreCase = true) } -> host.openLink(link.href)
            else -> host.openMention(link)
        }
    }

    /** It may have arrived, and nobody can be asked: the user decides, knowing that. */
    override fun discard(messageId: String, warning: String, at: Anchor) {
        val items = listOf(
            MenuItem.Action("Drop it", Icons.Trash, danger = true) { model.send(ThreadAction.Discard(messageId)) },
            MenuItem.Action("Keep it", Icons.Close) { },
        )
        overlays.openMenu(at.bounds(), items, MenuPlace(MenuAlign.End, up = true, width = 300.dp, head = warning))
    }

    // The menu of a message

    override fun hold(cell: BlockCell, at: Offset, where: LayoutCoordinates): Boolean {
        val density = cell.look?.density?.density ?: 1f
        val point = where.positionInRoot() + at
        if (holdChip(cell, at, point, density)) return true
        // T3: the words of a message are selectable; a long press on them chooses the word there.
        if (model.selection.begin(cell, at)) return true
        val entry = model.entryOf(cell.key)?.takeIf { it.text != null } ?: return false
        model.held = cell.key.entry
        overlays.openMenu(Rect(point - Offset(20 * density, 0f), Size(40 * density, 0f)), menuOf(entry, point, density)) { model.held = null }
        return true
    }

    /** T3: a chip under the finger has a menu of its own; a skill, context, quote or model chip offers what its tap does. */
    private fun holdChip(cell: BlockCell, at: Offset, point: Offset, density: Float): Boolean {
        val drawn = cell.drawn() ?: return false
        val target = drawn.targetAt(at.x + if (drawn.reach > 0f) model.scroll(cell.key).x else 0f, at.y) ?: return false
        if (target.kind in CHIPS) return true.also { host.openMention(target) }
        val items = (if (target.kind == TargetKind.LINK || target.kind == TargetKind.THREAD) host.linkMenu(target) else null) ?: return false
        overlays.openMenu(Rect(point - Offset(20 * density, 0f), Size(40 * density, 0f)), items, MenuPlace(head = target.title?.takeIf { it.isNotBlank() } ?: target.href))
        return true
    }

    private fun menuOf(entry: Entry, at: Offset, density: Float): List<MenuItem> {
        val words = entry.text ?: return emptyList()
        if (host.readOnly) return listOf(
            MenuItem.Action("Copy", Icons.Copy) { host.copy(words.text) },
            MenuItem.Action("Share", Icons.ShareNodes) { host.share(words.text) },
        )
        return listOfNotNull(
            MenuItem.Action("Copy", Icons.Copy) { host.copy(words.text) },
            MenuItem.Action("Reply to this", Icons.Undo, "It goes with your next message") { model.send(ThreadAction.Quote(words.messageId)) },
            if (words.forks) MenuItem.Action("Fork from here", Icons.Fork) { model.send(ThreadAction.Fork(words.messageId)) } else null,
            MenuItem.Action("Share", Icons.ShareNodes) { host.share(words.text) },
            // T3 UserMessageCopyButton: a link that starts a new task with these words.
            if (entry.kind == EntryKind.User) host.promptLink(words.text)?.let { link -> MenuItem.Action("Copy prompt link", Icons.Link) { host.copy(link) } } else null,
            if (entry.kind == EntryKind.Plan) host.savePlan?.let { save -> MenuItem.Action("Save to workspace", Icons.File) { save(words.text) } } else null,
            MenuItem.Line,
            MenuItem.Action("Roll back to here", Icons.Undo, "Takes back what came after", danger = true) { confirmRollBack(words.messageId, at, density) },
        )
    }

    // The selection's bar

    override fun cites(message: Entry) = (message.kind == EntryKind.Prose || message.kind == EntryKind.Sent) && host.cites && !host.readOnly

    override fun selected(message: Entry, choice: Choice, text: String, at: Rect) {
        when (choice) {
            Choice.Copy, Choice.Markdown -> host.copy(text)
            Choice.Share -> host.share(text)
            Choice.Cite -> cite(message, text, at)
            Choice.Read -> Unit
        }
    }

    /** T3 AssistantMarkdownContent onCiteText: where the words stand more than once, the user says which. */
    private fun cite(message: Entry, chosen: String, at: Rect) {
        val words = message.text ?: return
        if (chosen.isBlank()) return
        if (chosen.length > Citations.MOST) return overlays.toast("Quote is too long. Select up to %,d characters to cite.".format(java.util.Locale.US, Citations.MOST))
        val places = Citations.places(words.messageId, Citations.plain(words.text), chosen)
        when (places.size) {
            0 -> overlays.toast("Unable to locate quote. Select more surrounding text to cite its source accurately.")
            1 -> add(places[0])
            else -> overlays.openMenu(
                at,
                places.mapIndexed { i, q -> MenuItem.Action("Occurrence ${i + 1} of ${places.size}", Icons.Thought) { add(q) } },
                MenuPlace(head = "Choose quote source"),
            )
        }
    }

    private fun add(quote: dev.terncode.feature.thread.model.Quote) {
        if (!host.cite(quote)) overlays.toast("Could not add quote. This quote would make the message too long to send. Shorten the draft or select less text.")
    }

    /** It cannot be taken back, so it takes two taps. */
    private fun confirmRollBack(messageId: String, at: Offset, density: Float) {
        val items = listOf(
            MenuItem.Action("Thread and files", Icons.Undo, "Needs a worktree of its own", danger = true) { model.send(ThreadAction.RollBack(messageId, files = true)) },
            MenuItem.Action("Thread only", Icons.Undo, "The files stay as they are", danger = true) { model.send(ThreadAction.RollBack(messageId, files = false)) },
            MenuItem.Action("Keep everything", Icons.Close) { },
        )
        overlays.openMenu(
            Rect(at - Offset(20 * density, 0f), Size(40 * density, 0f)), items, MenuPlace(head = "Take back everything after this?"),
        )
    }

    /** The bar's menu. */
    fun threadMenu(at: Anchor, pinned: Boolean, done: () -> Unit) {
        val delete = host.deleteSideChat
        val bars = model.source.frame.value.bars
        val items = buildList {
            if (bars.isCaptain) add(MenuItem.Action("Threads", Icons.Threads, bars.lines.firstOrNull { it.key == StatusLine.CAPTAIN }?.label) { host.openThreads() })
            else if (bars.roster.isNotEmpty()) add(MenuItem.Action("Agents", Icons.Agents, bars.agents?.spoken) { overlays.openAgents(model, host) })
            add(MenuItem.Action("Rename", Icons.Pencil) { host.rename() })
            val own = if (delete == null) host.triage(at.bounds(), done) else null
            if (own != null) addAll(own)
            else if (delete == null) {
                add(MenuItem.Action(if (pinned) "Unpin" else "Pin", Icons.Pin) { model.send(ThreadAction.Pin(!pinned)) })
                add(MenuItem.Action("Snooze", Icons.Clock) { done(); model.send(ThreadAction.Snooze) })
                add(MenuItem.Action("Settle", Icons.Check) { done(); model.send(ThreadAction.Settle) })
            }
            host.sideChat?.let { start -> add(MenuItem.Action("Side chat", Icons.Question, "Beside this, and not in it") { start() }) }
            host.mergeBack?.let { merge -> add(MenuItem.Action("Merge back to source", Icons.Merged, "Its last turn goes into the thread it came from") { done(); merge() }) }
            add(MenuItem.Action("Share", Icons.ShareNodes) { host.shareThread() })
            add(MenuItem.Action("Copy link", Icons.Link) { host.copyLink() })
            val more = moreItems()
            if (more.size == 1) add(more[0]) else if (more.isNotEmpty()) add(MenuItem.Action("More", Icons.More) { overlays.openMenu(at.bounds(), more, MenuPlace(MenuAlign.End)) })
            add(MenuItem.Line)
            if (delete != null) add(MenuItem.Action("Delete side chat", Icons.Trash, danger = true) { delete() })
            else add(MenuItem.Action("Archive", Icons.Archive) { done(); model.send(ThreadAction.Archive) })
        }
        overlays.openMenu(at.bounds(), items, MenuPlace(MenuAlign.End))
    }

    /** What is asked for rarely. */
    private fun moreItems(): List<MenuItem> = buildList {
        host.childWork?.let { ask -> add(MenuItem.Action("What its helpers did", Icons.Agents) { ask { pages.open(Page.Text(it)) } }) }
        host.pullRequests?.let { open -> add(MenuItem.Action("Pull requests", Icons.PullRequest, "Link, watch, let go") { open() }) }
        host.settlesItself?.let { on -> add(MenuItem.Action(if (on) "Don't settle by itself" else "Settle by itself", Icons.Check) { host.settleItself(!on) }) }
        host.guests?.let { open -> add(MenuItem.Action("Guest link", Icons.User) { open() }) }
        host.openInDevin?.let { open -> add(MenuItem.Action("Open in Devin", Icons.Monitor) { open() }) }
        host.makeProject?.let { make -> add(MenuItem.Action("Make it a project", Icons.Folder, "Its folder becomes one") { make() }) }
        host.move?.let { move -> add(MenuItem.Action("Move to another machine", Icons.Laptop) { move() }) }
    }

    // A screen reader

    /**
     * A message is many items and one node: its first item on screen says all of it and has its actions, the others are
     * silent. Asked for only while a screen reader runs.
     */
    override fun SemanticsPropertyReceiver.speak(cell: BlockCell): Boolean {
        model.version
        val index = model.indexOf(cell.key)
        if (index < 0) return false
        val at = model.items.entryAt(index)
        val entry = model.items.entries[at]
        val words = entry.text
        if (words == null) {
            (cell.block as? NoteBlock)?.let { text = AnnotatedString(it.words) }
            return true
        }
        var speaker = maxOf(model.items.start(at), model.list.firstVisibleItemIndex)
        while (speaker < index && !speaks(model.items[speaker])) speaker++
        if (speaker != index) return false
        text = AnnotatedString((if (words.isUser) "You: " else "Reply: ") + words.text.take(SPOKEN))
        customActions = actionsOf(entry)
        return true
    }

    private fun speaks(b: RBlock) = b !is AttachmentsBlock && b !is ActsBlock && b !is MoreBlock && b !is SenderBlock && b !is FoldBlock && b !is AgentBlock && b !is ViewedBlock

    private fun actionsOf(entry: Entry): List<CustomAccessibilityAction> {
        val words = entry.text ?: return emptyList()
        fun action(label: String, run: () -> Unit) = CustomAccessibilityAction(label) { run(); true }
        val out = listOfNotNull(
            action("Copy") { host.copy(words.text) },
            action("Select text") { pages.open(Page.Text(words.text)) },
            if (words.forks) action("Fork from here") { model.send(ThreadAction.Fork(words.messageId)) } else null,
            action("Share") { host.share(words.text) },
        ).toMutableList()
        for (b in entry.blocks) when (b) {
            is TextBlock -> for (run in 0 until b.text.runCount) b.text.target(run)?.let { target ->
                if (out.size < MOST_ACTIONS) out += action("Open ${b.text.text.substring(b.text.start(run), b.text.end(run))}") { open(target) }
            }
            is CodeBlock -> if (out.size < MOST_ACTIONS) out += action("Open code, ${b.lines} lines") { openCode(b) }
            else -> Unit
        }
        return out
    }

    private companion object {
        val OPENED = listOf("https://", "http://", "mailto:")
        val CHIPS = setOf(TargetKind.CONTEXT, TargetKind.CITATION, TargetKind.SKILL, TargetKind.MODEL)
        const val SPOKEN = 20_000
        const val MOST_ACTIONS = 16
    }
}
