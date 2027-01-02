package dev.terncode.feature.composer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Chip
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.SplitChip
import dev.terncode.design.components.SplitPart
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.AccountIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawIcon
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.anchor
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.PressAlpha
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.bar
import dev.terncode.design.tokens.edge
import dev.terncode.feature.composer.field.ComposerField
import dev.terncode.feature.composer.field.FieldEvents
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.CompactOffer
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ContextChip
import dev.terncode.feature.composer.model.redirectHint
import dev.terncode.feature.composer.model.redirected
import dev.terncode.feature.composer.model.sendLabel
import dev.terncode.feature.composer.settings.RunControl
import dev.terncode.feature.composer.settings.rememberRunSheet
import dev.terncode.feature.composer.settings.toggleIcon

/**
 * `.cwrap`: the popover, the answer line and the card. Stands at the bottom of a thread and of a new thread. [crown]: what
 * the thread has to say, as the first row of the card: one shape with the words, not a box on a box.
 */
@Composable
fun Composer(theme: Theme, control: ComposerControl, modifier: Modifier = Modifier, crown: @Composable () -> Unit = {}) {
    val sheet = rememberRunSheet(theme, control.run, control.overlays)
    val openRun = remember(sheet) { sheet::open }
    SideEffect { control.openModels = sheet::openModels }
    Column(modifier.fillMaxWidth()) {
        // T3: a provider's own subagent takes no messages; its bar stands in the composer's place.
        val subagent = control.state.thread.subagent
        if (subagent != null) {
            crown()
            return@Column SubagentBarView(theme, control.run, subagent) { control.store.send(ComposerAction.OpenParent) }
        }
        OffersSlot(theme, control)
        AnswerBar(theme, control)
        if (control.state.thread.fresh) FreshSessionNotice(theme) { control.store.send(ComposerAction.KeepSession) }
        if (control.state.thread.captain) CaptainDraftNotice(theme) { control.store.send(ComposerAction.StayOrdinary) }
        if (!control.state.isNew) ManagedModeNotice(theme, control)
        // T3 ThreadComposer: nothing can be sent until another model is chosen.
        if (control.state.models.modelRefused) {
            Text(
                "Model unavailable. Open model settings.", Type.labelM, theme.accent.text,
                Modifier.fillMaxWidth().clickable(role = Role.Button) { sheet.openModels() }.padding(horizontal = 15.dp, vertical = 15.dp),
            )
        }
        val hearing = rememberHearing(control.host.dictation)
        if (hearing != null) {
            DictationEnds(control, hearing)
            DictationFloat(theme, control, hearing)
        }
        Card(theme, control, hearing, openRun, crown)
    }
}

@Composable
private fun OffersSlot(theme: Theme, control: ComposerControl) {
    val offers = control.offers
    val trouble = control.offersTrouble
    if (offers.isEmpty() && trouble == null) return
    BackHandler(control.active) { control.dismissOffers() }
    if (trouble != null) return OffersNote(theme, trouble)
    Offers(theme, offers, control.run, control::accept)
}

@Composable
private fun AnswerBar(theme: Theme, control: ComposerControl) {
    val mode = control.answering ?: return
    BackHandler(control.active) { control.leaveAnswer() }
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(mode.label, Type.labelM, theme.accent.text, Modifier.weight(1f), maxLines = 1)
        IconButton(theme, Icons.Close, mode.cancel, size = 18.dp) { control.leaveAnswer() }
    }
    QueuedFilesRow(theme, mode)
}

@Composable
private fun Card(theme: Theme, control: ComposerControl, hearing: Hearing?, openRun: () -> Unit, crown: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            // T3's composer: its fill, and no ring while it has the focus (the caret says so). The light keeps its outline.
            .surface(theme.bar, if (control.focused && !theme.dark) theme.stroke.strong else theme.edge, Radius.bar),
    ) {
        crown()
        val attached = control.shownFiles
        LaunchedEffect(control, attached.size) { control.attached() }
        if (attached.isNotEmpty()) AttachmentRow(theme, attached, control::removeAttachment, control::retryAttachment)
        val context = control.state.thread.context
        if (context.isNotEmpty()) ContextRow(theme, context) { control.store.send(ComposerAction.RemoveContext(it)) }
        val shape = remember(control) { EditorShape(control.editor) }
        val events = remember(control) {
            FieldEvents(
                onKeys = control::keysPasted,
                suggestion = { control.suggestion },
                onSuggestion = control::takeSuggestion,
                room = { shape.compactWidth },
                onFocus = { control.focused = it },
                onEnter = {
                    val best = control.offers.firstOrNull()
                    if (best != null) control.accept(best) else control.send()
                    true
                },
                enterSends = { control.host.enterSends },
                onEscape = { control.offers.isNotEmpty().also { if (it) control.dismissOffers() } },
                onPaste = control::pasted,
                onChip = control::openChip,
                isJustSent = { control.isJustSent },
            )
        }
        val isEmpty by remember(control) { derivedStateOf { control.editor.text.isEmpty() } }
        // T3 ThreadDetailScreen: "Ask anything", and while an approval waits what Send does to it.
        val hint = when {
            control.answering != null -> "Your answer"
            control.state.isNew -> "Ask anything"
            else -> redirectHint(redirected(control.state)) ?: "Ask anything"
        }
        val laidOut = remember(shape) { { get: () -> androidx.compose.ui.text.TextLayoutResult? -> shape.laidOut(get) } }
        // T3: one row while the draft fits a line; past that the words rise above the controls.
        EditorRow(
            shape, control.focused,
            field = {
                Box(Modifier.onPlaced { at -> control.wordsAt = { if (at.isAttached) at.positionInRoot() else null } }, contentAlignment = Alignment.CenterStart) {
                    val speaks = hearing?.isOn == true
                    ComposerField(theme, control.editor, if (speaks) "" else hint, control.focusRound, events, Modifier, laidOut)
                    if (speaks && isEmpty) HeardInField(theme, hearing) { shape.compactWidth }
                }
            },
            // While somebody speaks nothing is attached: Cancel stands there.
            lead = { if (hearing?.isOn == true) IconButton(theme, Icons.Close, "Cancel dictation", size = 20.dp) { hearing.by.cancel() } else AttachButton(theme, control) },
            mark = { if (shape.showsMark) ModelMark(theme, control.run, openRun) },
            chips = { if (shape.showsChips) Chips(theme, control.run, openRun, Modifier.padding(end = 2.dp)) },
            actions = { Actions(theme, control, hearing) },
        )
    }
}

/**
 * The end of the bar in both shapes: the microphone and Send. They are the same two whether the words stand beside them
 * or above them, so the move between the shapes never draws them anew.
 */
@Composable
private fun Actions(theme: Theme, control: ComposerControl, hearing: Hearing?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // The offer to compact stands where the microphone stands, beside Send: it says what Send does next.
        val compact = control.state.thread.compact
        if (compact != null && hearing?.isOn != true) CompactButton(theme, compact) {
            control.store.send(ComposerAction.KeepHistory)
            val tokens = tokenWords(compact.tokens)
            // What it is now, after the tap.
            control.overlays.toast(if (compact.keepsAll) "Next send compacts $tokens tokens first" else "Next send keeps all $tokens tokens")
        }
        else if (hearing != null) MicButton(theme, control, hearing)
        SendButton(theme, control, hearing)
    }
}

/** The bar's first control, in the middle of its round end as Send is in the other. */
@Composable
private fun AttachButton(theme: Theme, control: ComposerControl) {
    IconButton(theme, Icons.Plus, "Attach", size = 20.dp) { control.attach() }
}

/** A quiet control of the bar: the glyph alone, 40 wide in the bar's 48, so three of them and Send keep one step. */
@Composable
internal fun BarButton(theme: Theme, icon: IconShape, label: String, onClick: () -> Unit) {
    Box(Modifier.size(40.dp, 48.dp).tap(theme, BarPress, onClick = onClick).semantics { contentDescription = label }, Alignment.Center) {
        Icon(icon, theme.text.secondary, size = 20.dp)
    }
}

private val BarPress = PressLook(radius = 20.dp, insetY = 4.dp, alpha = PressAlpha.ICON)

/** `.chips`: the split model chip, and access where it differs from what new threads start with. */
@Composable
private fun Chips(theme: Theme, run: RunControl, openRun: () -> Unit, modifier: Modifier) {
    Row(
        modifier.defaultMinSize(minHeight = 48.dp).horizontalScroll(rememberScrollState()),
        Arrangement.spacedBy(6.dp),
        Alignment.CenterVertically,
    ) {
        ModelChip(theme, run, openRun)
        if (run.showsAccess) {
            val at = remember { Anchor() }
            val access = run.accessNow
            Chip(
                theme, access.label,
                Modifier.anchor(at).semantics { contentDescription = "Access ${access.label}" },
                icon = Icons.Shield, start = 9.dp, end = 12.dp, gap = 5.dp,
            ) { run.accessMenu(at.bounds()) }
        }
    }
}

/**
 * T3's chip for a thread whose prompt cache has gone (ThreadComposer.tsx, compactControl): lit, the next send compacts the
 * history first; a tap keeps all of it.
 */
@Composable
private fun CompactButton(theme: Theme, offer: CompactOffer, onKeep: () -> Unit) {
    val tokens = tokenWords(offer.tokens)
    val said = if (offer.keepsAll) "Next send keeps all $tokens tokens of history. Tap to compact first" else "Next send compacts $tokens tokens of history first. Tap to keep it all"
    // The microphone's place and size: the row looks the same with the offer and without it.
    Box(Modifier.tap(theme, label = said, onClick = onKeep).semantics { contentDescription = said }.size(40.dp, 48.dp), Alignment.Center) {
        val on = !offer.keepsAll
        Spacer(Modifier.size(32.dp).surface(if (on) theme.accent.subtle else Color.Transparent, if (on) theme.accent.subtle else theme.stroke.strong, 16.dp))
        Icon(Icons.Compress, if (on) theme.accent.text else theme.text.secondary, size = 18.dp)
    }
}

/** What goes with the message beside its words; a tap takes one out. */
@Composable
private fun ContextRow(theme: Theme, all: List<ContextChip>, onRemove: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, top = 10.dp, end = 12.dp),
        Arrangement.spacedBy(6.dp),
        Alignment.CenterVertically,
    ) {
        for (c in all) Chip(theme, c.label, Modifier.semantics { contentDescription = "${c.label}, goes with the message. Tap to take it out" }, icon = Icons.Close, start = 9.dp, end = 12.dp, gap = 5.dp) { onRemove(c.id) }
    }
}

/** `245k`, `1.2M`: as T3's `formatTokens`. */
private fun tokenWords(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(java.util.Locale.US, n / 1_000_000.0).replace(".0M", "M")
    n >= 1_000 -> "${(n + 500) / 1_000}k"
    else -> n.toString()
}

/**
 * T3's model control while the composer is one row: whose model it is and a chevron, with no fill and no outline; a tap
 * opens the model sheet. The chevron is small and quiet: it only says that the mark is a choice and not a deed, as the
 * plus and the microphone beside it are.
 */
@Composable
private fun ModelMark(theme: Theme, run: RunControl, openRun: () -> Unit) {
    val model = run.model
    val effort = run.effort?.value.orEmpty()
    val said = if (effort.isEmpty()) "Model and reasoning settings, ${model.shown}" else "Model and reasoning settings, ${model.shown}, $effort"
    val brand = Brands.of(run.models.catalog.driver(model.key), model.key.model)
    Row(
        Modifier
            .tap(theme, MarkPress, onClick = openRun)
            .semantics { contentDescription = said }
            .height(48.dp)
            .padding(start = 7.dp, end = 6.dp),
        Arrangement.spacedBy(3.dp),
        Alignment.CenterVertically,
    ) {
        AccountIcon(theme, brand, run.models.badges[model.key.instanceId], ring = theme.bar)
        Icon(Icons.ChevronDown, theme.text.tertiary, size = 10.dp)
    }
}

private val MarkPress = PressLook(radius = 12.dp, insetY = 6.dp)

@Composable
private fun ModelChip(theme: Theme, run: RunControl, openRun: () -> Unit) {
    val at = remember { Anchor() }
    val model = run.model
    val toggles = run.toggles
    val effort = run.effort?.value.orEmpty()
    val first = remember(model.shown, openRun) { SplitPart(model.shown, "Model ${model.shown}", openRun) }
    val second = remember(effort, run) { if (effort.isEmpty()) null else SplitPart(effort, "Effort $effort") { run.effortMenu(at.bounds()) } }
    val marks = remember(toggles) { toggles.filter { it.on }.map { toggleIcon(it.id) }.distinct() }
    val brand = Brands.of(run.models.catalog.driver(model.key), model.key.model)
    SplitChip(theme, brand, first, second, Modifier.anchor(at), marks, run.models.badges[model.key.instanceId], ring = theme.bar)
}

/** Send and Stop: a disc in the middle of the bar's round end, six from its edge all the way round. */
private val DISC = 36.dp

private fun sendWhenHeard(control: ComposerControl, h: Hearing?) {
    if (h == null || control.sendsWhenHeard) return
    control.sendsWhenHeard = true
    if (!h.isWorking) h.by.stop()
}

/** What stands on the disc at the end of the bar. */
private enum class Glyph { Send, Stop, Resume }

private data class DiscLook(val fill: Color, val ink: Color, val glyph: Glyph)

/**
 * `.send`: 36 in 48. The arrow rises under the finger; a long press offers the ways to send. While a run goes on and
 * nothing is typed it is T3's "Stop agent", and where a stopped thread can go on, "Continue": one disc that turns from
 * one into the other.
 */
@Composable
private fun SendButton(theme: Theme, control: ComposerControl, hearing: Hearing?) {
    // T3: a send while somebody speaks waits for the words.
    val speaks = hearing?.isOn == true
    val on = if (speaks) !control.sendsWhenHeard else control.canSend && control.sendsWhenUp == null
    val isFree = !on && !speaks && control.answering == null
    val stopper = control.stopper.takeIf { isFree }
    val resumer = control.resumer.takeIf { isFree && stopper == null && !control.canSend }
    val at = remember { Anchor() }
    val source = remember { MutableInteractionSource() }
    val pressed = source.collectIsPressedAsState()
    val quiet = theme.stroke.subtle
    val look = when {
        // Quieter than T3's solid danger: a red tint and a red square, so the bar does not shout while the agent works.
        stopper != null -> if (stopper.busy) DiscLook(quiet, theme.text.tertiary, Glyph.Stop) else DiscLook(theme.status.subtle.danger, theme.status.danger, Glyph.Stop)
        resumer != null -> if (resumer.busy) DiscLook(quiet, theme.text.tertiary, Glyph.Resume) else DiscLook(theme.accent.fill, theme.accent.onFill, Glyph.Resume)
        else -> if (on) DiscLook(theme.accent.fill, theme.accent.onFill, Glyph.Send) else DiscLook(quiet, theme.text.tertiary, Glyph.Send)
    }
    val does = when {
        stopper != null -> Modifier.plain(if (stopper.busy) "Stopping" else "Stop agent", stopper.busy) { stopper.stop() }
        resumer != null -> Modifier.plain(if (resumer.busy) "Continuing" else "Continue", resumer.busy) { resumer.resume() }
        else -> {
            val label = sendLabel(control.state.activity, control.answering != null)
            // Where there is nothing to choose a long touch is a tap.
            val hold: (() -> Unit)? = if (control.hasSendChoices && !speaks) ({ control.sendMenu(at.bounds()) }) else null
            Modifier
                .combinedClickable(source, null, role = Role.Button, onLongClick = hold) { if (speaks) sendWhenHeard(control, hearing) else control.send() }
                .semantics {
                    contentDescription = label
                    if (!on) disabled()
                }
        }
    }
    Box(Modifier.anchor(at).then(does).size(48.dp), Alignment.Center) { Disc(look) { on && pressed.value } }
}

private fun Modifier.plain(label: String, busy: Boolean, onClick: () -> Unit): Modifier = clickable(enabled = !busy, role = Role.Button, onClick = onClick).semantics {
    contentDescription = label
    if (busy) disabled()
}

@Composable
private fun Disc(look: DiscLook, lifted: () -> Boolean) {
    var before by remember { mutableStateOf(look) }
    var now by remember { mutableStateOf(look) }
    val turn = remember { Animatable(1f) }
    LaunchedEffect(look) {
        if (look == now) return@LaunchedEffect
        // From what is seen at this moment, also when it was still turning.
        val t = turn.value
        before = DiscLook(lerp(before.fill, now.fill, t), lerp(before.ink, now.ink, t), if (t < 0.5f) before.glyph else now.glyph)
        turn.snapTo(0f)
        now = look
        turn.animateTo(1f, tween(Motion.NAV_MS, easing = Motion.ease))
    }
    Spacer(
        Modifier.size(DISC).drawBehind {
            val t = turn.value
            drawCircle(lerp(before.fill, now.fill, t))
            val ink = lerp(before.ink, now.ink, t)
            val rise = if (lifted()) 2.dp.toPx() else 0f
            if (before.glyph == now.glyph) return@drawBehind glyph(now.glyph, ink, rise)
            if (t < 0.5f) scale(1f - t) { glyph(before.glyph, ink.copy(alpha = ink.alpha * (1f - 2 * t)), 0f) }
            else scale(t) { glyph(now.glyph, ink.copy(alpha = ink.alpha * (2 * t - 1f)), 0f) }
        },
    )
}

private fun DrawScope.glyph(glyph: Glyph, ink: Color, rise: Float) {
    if (glyph == Glyph.Stop) {
        val side = 11.dp.toPx()
        drawRoundRect(ink, Offset((size.width - side) / 2, (size.height - side) / 2), Size(side, side), CornerRadius(2.5.dp.toPx()))
        return
    }
    val high = 18.dp
    val edge = (size.width - high.toPx()) / 2
    drawIcon(if (glyph == Glyph.Send) Icons.ArrowUp else Icons.Play, ink, Offset(edge, edge - rise), high)
}
