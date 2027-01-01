package dev.terncode.feature.thread.ui

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadChoices
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.WorkLoad
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.AgentBlock
import dev.terncode.feature.thread.model.AgentCard
import dev.terncode.feature.thread.model.AnswersBlock
import dev.terncode.feature.thread.model.AttachmentsBlock
import dev.terncode.feature.thread.model.ViewedBlock
import dev.terncode.feature.thread.model.CardPart
import dev.terncode.feature.thread.model.CodeBlock
import dev.terncode.feature.thread.model.DetailBlock
import dev.terncode.feature.thread.model.DetailsBlock
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.FoldBlock
import dev.terncode.feature.thread.model.MoreBlock
import dev.terncode.feature.thread.model.HandoffBlock
import dev.terncode.feature.thread.model.NoteBlock
import dev.terncode.feature.thread.model.WorkflowBlock
import dev.terncode.feature.thread.model.PageBlock
import dev.terncode.feature.thread.model.PageRef
import dev.terncode.feature.thread.model.PictureBlock
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.model.RuleBlock
import dev.terncode.feature.thread.model.SenderBlock
import dev.terncode.feature.thread.model.StatusBlock
import dev.terncode.feature.thread.model.StepBlock
import dev.terncode.feature.thread.model.TableBlock
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.UnsupportedBlock
import dev.terncode.feature.thread.model.WorkBlock
import dev.terncode.feature.thread.model.homeWidgetId
import dev.terncode.feature.thread.model.workedWords
import dev.terncode.feature.thread.text.CodeDrawn
import dev.terncode.feature.thread.text.LineMaker
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.markdown.CodeKind
import kotlinx.coroutines.delay

/** What taps in the list lead to. */
@Stable
internal interface ItemActions : BlockGestures {
    fun copyCode(b: CodeBlock)
    fun openCode(b: CodeBlock)
    fun openPatch(path: String, diff: String)
    fun copyReply(b: ActsBlock)
    fun copyText(text: String)

    /** T3 AssistantShareButton: the reply's markdown to the share sheet. */
    fun shareReply(b: ActsBlock) = Unit

    /** Reads a reply aloud; null where nobody does. */
    val aloud: dev.terncode.feature.thread.view.ReadsAloud? get() = null
    fun readAloud(b: ActsBlock) = Unit

    /** Whether [message] can be read from a word chosen in it. */
    fun reads(message: Entry): Boolean = false

    /** Reads [message] from [at] of the text of its block [key] on. */
    fun readFrom(message: Entry, key: BlockKey, at: Int) = Unit

    /** The plan of [ActsBlock.plan] as a file of the workspace; null where it cannot be saved. */
    val savePlan: ((ActsBlock) -> Unit)? get() = null

    /** A `t3-thread://` link of a step. */
    fun openThread(href: String, title: String) = Unit
    fun fork(b: ActsBlock)
    fun openFile(file: AttachmentMark)

    /** [message]: all files of its message, for a picture among the others. */
    fun openFile(file: AttachmentMark, message: List<AttachmentMark>) = openFile(file)

    /** A long press on a picture in a message: what can be done with it. */
    fun holdPicture(file: AttachmentMark) = Unit

    /** A video playing in a message, to full screen from [at] milliseconds. */
    fun openVideo(file: AttachmentMark, at: Int) = Unit
    fun discard(messageId: String, warning: String, at: Anchor)

    /** A page an agent made, in a frame. */
    @Composable
    fun Rendered(theme: Theme, page: PageRef, modifier: Modifier)
    fun openPage(page: PageRef)

    /** The thread of a helper the agent started. */
    fun openAgent(card: AgentCard)

    /** The sheet of the agents of the run whose line this is. */
    fun openAgents(b: FoldBlock) = Unit

    /** A diagram or a formula; [plain] is its source as any code. */
    @Composable
    fun Drawing(theme: Theme, b: CodeBlock, plain: @Composable () -> Unit)

    /** Whether the words chosen in [message] can be cited into the draft: a reply's, as T3's. */
    fun cites(message: Entry): Boolean = false

    /** The selection's bar was asked for [choice] of [text], chosen in [message]; [at]: where it stood, in the root. */
    fun selected(message: Entry, choice: Choice, text: String, at: androidx.compose.ui.geometry.Rect) = Unit
}

@Composable
private fun PageItem(theme: Theme, cell: BlockCell, actions: ItemActions) {
    val b = cell.block as? PageBlock ?: return
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 8.dp, top = b.top.dp, end = 8.dp)) {
        val height = b.page.heightAt(maxWidth.value.toInt())
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(b.page.title, Type.labelM, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
                IconButton(theme, Icons.Expand, "Open ${b.page.title}", size = 16.dp) { actions.openPage(b.page) }
            }
            // An app and a widget say themselves how high they are.
            actions.Rendered(theme, b.page, if (b.page.app == null && b.page.homeWidgetId == null) Modifier.fillMaxWidth().height(height.dp) else Modifier.fillMaxWidth())
        }
    }
}

/** For the list, so that an item is composed again into one that was of the same kind. */
internal fun kindOf(b: RBlock): Int = when (b) {
    is TextBlock, is RuleBlock, is PictureBlock -> 0
    is CodeBlock -> if (b.info.isDiff) 1 else 2
    is TableBlock -> 3
    is WorkBlock -> 4
    is StepBlock -> 5
    is DetailBlock -> 6
    is NoteBlock -> 7
    is ActsBlock -> 8
    is AttachmentsBlock -> 9
    is StatusBlock -> 10
    is AnswersBlock -> 11
    is UnsupportedBlock -> 12
    is PageBlock -> 13
    is FoldBlock -> 14
    is MoreBlock -> 15
    is AgentBlock -> 16
    is ViewedBlock -> 17
    is DetailsBlock -> 18
    is HandoffBlock -> 19
    is WorkflowBlock -> 20
    is SenderBlock -> 21
}

/** One item. [block] only says of which kind it is; what is drawn is read from [cell]. */
@Composable
internal fun Item(theme: Theme, model: ThreadModel, block: RBlock, cell: BlockCell, actions: ItemActions) {
    when (block) {
        is TextBlock, is RuleBlock, is NoteBlock -> Spacer(Modifier.fillMaxWidth().block(model, cell, gestures = actions))
        is PictureBlock -> PictureItem(theme, model, cell, actions)
        is TableBlock -> Table(model, cell, actions)
        is CodeBlock -> Code(theme, model, cell, actions)
        is WorkBlock -> Work(theme, model, cell)
        is StepBlock -> StepRow(theme, model, cell)
        is DetailBlock -> StepDetail(theme, model, cell, actions)
        is ActsBlock -> Acts(theme, cell, actions)
        is AttachmentsBlock -> Attachments(theme, model, cell, actions)
        is StatusBlock -> Status(theme, model, cell, actions)
        is AnswersBlock -> Answers(theme, model, cell, actions)
        is UnsupportedBlock -> Unsupported(theme, cell)
        is PageBlock -> PageItem(theme, cell, actions)
        is FoldBlock -> Fold(theme, model, cell, actions)
        is MoreBlock -> More(theme, model, cell)
        is SenderBlock -> SenderRow(theme, model, cell)
        is AgentBlock -> AgentItem(theme, cell, actions)
        is ViewedBlock -> Viewed(theme, model, cell, actions)
        is DetailsBlock -> DetailsItem(theme, model, cell)
        is HandoffBlock -> (cell.block as? HandoffBlock)?.let { HandoffRow(theme, "Context handoff", it.ends, it.bad, Modifier.padding(top = it.top.dp)) }
        is WorkflowBlock -> WorkflowPhases(theme, model, actions)
    }
}

@Composable
private fun Table(model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    val scroll = remember(cell) { model.scroll(cell.key) }
    Spacer(
        Modifier.fillMaxWidth()
            .scrollable(scroll.state, Orientation.Horizontal, reverseDirection = true)
            .block(model, cell, scroll, actions),
    )
}

/** The buttons are there while the code in the block grows: they stand where the frame is drawn. */
@Composable
private fun Code(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    // A diagram or a formula that is written to its end.
    val draws by remember(cell) { derivedStateOf { (cell.block as? CodeBlock)?.let { it.complete && it.info.kind != CodeKind.CODE && it.card == CardPart.None && ThreadChoices.draws } == true } }
    val b = if (draws) cell.block as? CodeBlock else null
    if (b == null) PlainCode(theme, model, cell, actions) else actions.Drawing(theme, b) { PlainCode(theme, model, cell, actions) }
}

@Composable
private fun PlainCode(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    val scroll = remember(cell) { model.scroll(cell.key) }
    Box(
        Modifier.fillMaxWidth()
            .scrollable(scroll.state, Orientation.Horizontal, reverseDirection = true)
            .block(model, cell, scroll, actions),
    ) {
        CodeButtons(theme, model, cell, actions)
        ShowAll(theme, cell, actions)
    }
}

@Composable
private fun CodeButtons(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    // Read through these so that a block that grows composes nothing.
    val diff by remember(cell) { derivedStateOf { (cell.block as? CodeBlock)?.info?.isDiff == true } }
    val wrapped by remember(cell) { derivedStateOf { cell.drawn() != null && model.renderer.code.isWrapped(cell.key) } }
    Row(
        Modifier.layout { m, c ->
            val f = (cell.drawn() as? CodeDrawn)?.frame
            val p = m.measure(Constraints())
            layout(c.maxWidth, p.height) { if (f != null) p.place((f.right - p.width).toInt(), f.top.toInt() - 6.dp.roundToPx()) }
        },
    ) {
        if (!diff) {
            val ink = if (wrapped) theme.accent.text else theme.text.secondary
            IconButton(theme, Icons.Wrap, "Wrap lines", Modifier.offset(x = 4.dp), size = 18.dp, color = ink) { model.toggleWrap(cell.block) }
        }
        CopyButton(theme, if (diff) "Copy diff" else "Copy code") { (cell.block as? CodeBlock)?.let(actions::copyCode) }
    }
}

private val MorePress = PressLook(radius = 11.dp)

/** As T3's: the icon is a check for a moment, with a light tap of the motor, so a copy is seen and felt. */
@Composable
internal fun CopyButton(theme: Theme, label: String, onCopy: () -> Unit) {
    var copied by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    if (copied) LaunchedEffect(Unit) {
        delay(COPIED_MS)
        copied = false
    }
    IconButton(theme, if (copied) Icons.Check else Icons.Copy, if (copied) "Copied" else label, size = 18.dp, color = if (copied) theme.status.success else theme.text.secondary) {
        onCopy()
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        copied = true
    }
}

private const val COPIED_MS = 1_500L

@Composable
private fun ShowAll(theme: Theme, cell: BlockCell, actions: ItemActions) {
    val clipped by remember(cell) { derivedStateOf { (cell.drawn() as? CodeDrawn)?.isClipped == true } }
    if (!clipped) return
    Spacer(
        Modifier
            .layout { m, c ->
                val f = (cell.drawn() as? CodeDrawn)?.frame
                val p = m.measure(Constraints.fixed(((f?.right ?: 0f) - (f?.left ?: 0f)).toInt(), 48.dp.roundToPx()))
                layout(c.maxWidth, p.height) { if (f != null) p.place(f.left.toInt(), (f.bottom - p.height).toInt()) }
            }
            .tap(theme, MorePress) { (cell.block as? CodeBlock)?.let(actions::openCode) }
            .semantics {
                val b = cell.block as? CodeBlock
                contentDescription = if (b?.complete == false) "Show the ${b.lines} lines so far" else "Show all ${b?.lines} lines"
            },
    )
}

private val WorkPress = PressLook(radius = 12.dp, insetY = 4.dp)

/** `.wh`: the line of a work group. While it goes on it is the live line of the thread. */
@Composable
private fun Work(theme: Theme, model: ThreadModel, cell: BlockCell) {
    val running by remember(cell) { derivedStateOf { (cell.block as? WorkBlock)?.work?.running != null } }
    val open by remember(cell) { derivedStateOf { (cell.block as? WorkBlock)?.open == true } }
    val haptics = LocalHapticFeedback.current
    Box(Modifier.fillMaxWidth().block(model, cell), Alignment.BottomStart) {
        if (running) LiveLineThere(model)
        if (running) LiveLine(theme, remember(cell) { { (cell.block as? WorkBlock)?.let { workedWords(it.work).first }.orEmpty() } }, model.run?.since ?: 0, Modifier.clearAndSetSemantics { }, open)
        Spacer(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(48.dp)
                // T3: a selection tick on every fold (ThreadFeed.tsx).
                .tap(theme, WorkPress) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); model.toggleWork(cell.key) }
                .semantics {
                    val b = cell.block as? WorkBlock ?: return@semantics
                    contentDescription = workedWords(b.work).let { it.first + it.second } + (if (b.work.failed) ", tool call failed" else "") + if (b.work.running != null) ", ${b.work.steps} steps" else ""
                    stateDescription = (if (b.open) "Expanded" else "Collapsed") + when (model.workLoads.of(cell.key.entry)) {
                        WorkLoad.Loading -> ", loading"
                        WorkLoad.Failed -> ", couldn't load work, tap to retry"
                        null -> ""
                    }
                },
        )
        val icon by remember(cell) { derivedStateOf { (cell.block as? WorkBlock)?.work?.icon } }
        model.source.toolIcons?.let { all -> icon?.let { ToolPicture(theme, all, it, Modifier.padding(start = 16.dp, bottom = 16.dp)) } }
        WorkLoadMark(theme, model.workLoads.of(cell.key.entry), Modifier.align(Alignment.BottomEnd))
    }
}

/** The line a settled run folds behind; it opens like a work group. */
@Composable
private fun Fold(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    val haptics = LocalHapticFeedback.current
    val agents by remember(cell) { derivedStateOf { (cell.block as? FoldBlock)?.agents } }
    Box(Modifier.fillMaxWidth().block(model, cell), Alignment.BottomStart) {
        Spacer(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(48.dp)
                .tap(theme, WorkPress) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); model.toggleFold(cell.key) }
                .semantics {
                    val b = cell.block as? FoldBlock ?: return@semantics
                    contentDescription = b.words
                    stateDescription = if (b.open) "Expanded" else "Collapsed"
                },
        )
        agents?.let { a -> AgentsMark(theme, a, Modifier.align(Alignment.BottomEnd).padding(end = 6.dp)) { (cell.block as? FoldBlock)?.let(actions::openAgents) } }
    }
}

private val StepPress = PressLook(radius = 10.dp, insetY = 2.dp)

/** `.sth`: one step. */
@Composable
private fun StepRow(theme: Theme, model: ThreadModel, cell: BlockCell) {
    val live by remember(cell) { derivedStateOf { (cell.block as? StepBlock)?.step?.live == true } }
    val first by remember(cell) { derivedStateOf { cell.block.card.first } }
    Box(Modifier.fillMaxWidth().block(model, cell)) {
        Spacer(
            Modifier.padding(start = 40.dp, top = if (first) LineMaker.GROUP_TOP.dp else 0.dp, end = 8.dp).fillMaxWidth().height(48.dp)
                .tap(theme, StepPress) { (cell.block as? StepBlock)?.let { model.toggleStep(it.step.id) } }
                .semantics {
                    val b = cell.block as? StepBlock ?: return@semantics
                    contentDescription = listOf(b.step.kind.name, b.step.label, b.step.end.text).filter { it.isNotEmpty() }.joinToString(", ")
                    stateDescription = if (b.open) "Expanded" else "Collapsed"
                },
        )
        val icon by remember(cell) { derivedStateOf { (cell.block as? StepBlock)?.step?.icon } }
        model.source.toolIcons?.let { all -> icon?.let { ToolPicture(theme, all, it, Modifier.padding(start = 18.dp, top = 16.dp + if (first) LineMaker.GROUP_TOP.dp else 0.dp)) } }
        if (live) Pulse(theme, Modifier.align(Alignment.TopEnd).padding(top = 20.dp, end = 18.dp))
    }
}

/** What became of a message sent into the running turn, as small as the time beside it. Only what went wrong has a colour. */
@Composable
private fun Badge(theme: Theme, words: String, isFollowed: Boolean) {
    val isSteer = words.startsWith("Steer")
    val isBad = words.endsWith("Not sent") || words.endsWith("Cancelled")
    if (isSteer) Icon(Icons.Steer, theme.text.tertiary, Modifier.padding(end = 4.dp), size = 13.dp)
    Text(words, Type.labelS, if (isBad) theme.status.dangerText else theme.text.tertiary, maxLines = 1)
    if (isFollowed) Text(" · ", Type.labelS, theme.text.tertiary)
}

@Composable
private fun Acts(theme: Theme, cell: BlockCell, actions: ItemActions) {
    val b = cell.block as? ActsBlock ?: return
    if (b.plan) {
        Row(Modifier.fillMaxWidth().padding(start = 2.dp, top = b.top.dp, end = 16.dp).height(48.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            CopyButton(theme, "Copy plan") { actions.copyReply(b) }
            actions.savePlan?.let { save -> IconButton(theme, Icons.File, "Save plan to workspace", size = 18.dp) { save(b) } }
        }
        return
    }
    // Words the agent sent while it worked: they have no place to fork from.
    if (!b.user && b.messageId.isEmpty()) {
        Row(Modifier.fillMaxWidth().padding(start = 2.dp, top = b.top.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            CopyButton(theme, "Copy message") { actions.copyReply(cell.block as ActsBlock) }
        }
        return
    }
    if (b.user) {
        Row(Modifier.fillMaxWidth().padding(top = b.top.dp, end = 6.dp).height(40.dp), Arrangement.End, Alignment.CenterVertically) {
            if (b.switched.isNotEmpty()) Text(b.switched, Type.labelS, theme.text.tertiary, Modifier.weight(1f, fill = false).padding(start = 48.dp, end = 10.dp), maxLines = 1)
            b.sender?.let { OpenSender(theme, it, actions) }
            if (b.badge.isNotEmpty()) Badge(theme, b.badge, b.time.isNotEmpty())
            Text(b.time, Type.labelS, theme.text.tertiary, maxLines = 1)
            CopyButton(theme, "Copy message") { actions.copyReply(cell.block as ActsBlock) }
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(start = 2.dp, top = b.top.dp, end = 16.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        CopyButton(theme, "Copy reply") { actions.copyReply(cell.block as ActsBlock) }
        val haptics = LocalHapticFeedback.current
        IconButton(theme, Icons.ShareNodes, "Share response", size = 18.dp) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); actions.shareReply(cell.block as ActsBlock) }
        if (b.forks) IconButton(theme, Icons.Fork, "Fork from here", size = 18.dp) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); actions.fork(cell.block as ActsBlock) }
        actions.aloud?.let { AloudButton(theme, it, b.messageId) { actions.readAloud(cell.block as ActsBlock) } }
        Text(b.time, Type.labelS, theme.text.tertiary, maxLines = 1)
    }
}
