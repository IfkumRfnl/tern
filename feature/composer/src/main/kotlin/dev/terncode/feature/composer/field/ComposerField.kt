package dev.terncode.feature.composer.field

import android.view.KeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.foundation.text.input.then
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** What the field tells, and when it should take the focus: [focusRound] counts up with every wish. */
internal class FieldEvents(
    val onFocus: (Boolean) -> Unit,
    val onEnter: () -> Boolean,
    val enterSends: () -> Boolean,
    val onEscape: () -> Boolean,
    /** A large paste: true when it was taken as a file, or refused (PasteCatch). */
    val onPaste: (text: String, exceeds: Boolean) -> Boolean = { _, _ -> false },
    /** A paste brought a key: what it was, and the whole text with it. */
    val onKeys: (KeyPaste, String) -> Unit = { _, _ -> },
    /** What the empty field suggests: a space takes it, and so does a tap once the field has the focus. */
    val suggestion: () -> String? = { null },
    val onSuggestion: () -> Unit = {},
    /** The pixels the words have beside the controls. */
    val room: () -> Int = { 0 },
    /** A tap on a chip of the draft: a quote or a context record. */
    val onChip: (DraftChip) -> Unit = {},
    /** The words have just gone out: what stands in the empty field comes after them, and softly. */
    val isJustSent: () -> Boolean = { false },
)

/** T3: the expanded editor shows four lines, then scrolls. */
private const val LINES = 4
private val QuietPress = PressLook(alpha = 0f)
private val Keys = KeyboardOptions(KeyboardCapitalization.Sentences)

/**
 * One to four lines, then it scrolls. A text field is the costliest thing in the composer to build, so the first frame
 * draws only the words; the field takes their place in the next one. [onLayout] hears where the field's text layout can
 * be read.
 */
@Composable
internal fun ComposerField(theme: Theme, text: FieldText, placeholder: String, focusRound: Int, events: FieldEvents, modifier: Modifier, onLayout: (() -> TextLayoutResult?) -> Unit = {}) {
    var built by remember { mutableStateOf(false) }
    var touched by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        built = true
    }
    if (built) {
        BuiltField(theme, text, placeholder, if (touched) focusRound + 1 else focusRound, events, modifier, onLayout)
        return
    }
    Box(
        modifier
            .tap(theme, QuietPress) {
                touched = true
                built = true
            }
            .semantics { contentDescription = MESSAGE }
            .fillMaxWidth()
            .defaultMinSize(minHeight = 24.dp),
    ) {
        val words = text.text.toString()
        if (words.isEmpty()) Placeholder(theme, placeholder, events) else Text(words, Type.bodyL, theme.text.primary, maxLines = LINES)
    }
}

private const val MESSAGE = "Message"

@Composable
private fun Placeholder(theme: Theme, text: String, events: FieldEvents, focused: Boolean = false) {
    val suggestion = events.suggestion()
    // It ends before the controls, so a long one shows that it goes on.
    val within = Modifier.layout { m, c ->
        val room = events.room()
        val p = m.measure(c.copy(minWidth = 0, maxWidth = if (room > 0) minOf(room, c.maxWidth) else c.maxWidth))
        layout(p.width, p.height) { p.place(0, 0) }
    }.comes(events)
    if (suggestion == null) return Text(text, Type.bodyL, theme.text.tertiary, within.clearAndSetSemantics { }, maxLines = 1)
    val said = "Suggested: $suggestion. A space uses it"
    Row(within.clearAndSetSemantics { contentDescription = said }, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(oneLine(suggestion), Type.bodyL, theme.text.tertiary, Modifier.weight(1f, fill = false), maxLines = 1)
        if (focused) Text("Space to use", Type.labelS, theme.text.tertiary, maxLines = 1)
    }
}

@Composable
private fun Modifier.comes(events: FieldEvents): Modifier {
    val shown = remember { Animatable(if (events.isJustSent()) 0f else 1f) }
    LaunchedEffect(shown) { if (shown.value < 1f) shown.animateTo(1f, tween(Motion.NAV_MS, delayMillis = 120, easing = Motion.ease)) }
    return graphicsLayer { alpha = shown.value }
}

private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ")

/** T3: a space, also a full-width one, typed into the empty field takes what is suggested there. */
private class SuggestionTaken(private val events: FieldEvents) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (originalText.isNotEmpty() || length != 1 || asCharSequence()[0].let { it != ' ' && it != '\u3000' }) return
        val words = events.suggestion() ?: return
        replace(0, length, words)
        placeCursorAtEnd()
    }
}

@Composable
private fun BuiltField(theme: Theme, text: FieldText, placeholder: String, focusRound: Int, events: FieldEvents, modifier: Modifier, onLayout: (() -> TextLayoutResult?) -> Unit) {
    val style = remember(theme) { Type.bodyL.copy(color = theme.text.primary) }
    val caret = remember(theme) { SolidColor(theme.accent.base) }
    val focus = remember { FocusRequester() }
    val paste = remember(events) { SuggestionTaken(events).then(PasteCatch(events.onKeys, events.onPaste)).then(ChipsWhole) }
    val chips = remember(theme) { ChipsShown(SpanStyle(color = theme.accent.text, background = theme.accent.subtle)) }
    val laidOut = remember { arrayOfNulls<() -> TextLayoutResult?>(1) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focusRound) { if (focusRound > 0) focus.requestFocus() }
    BasicTextField(
        text.editor,
        modifier
            .fillMaxWidth()
            .chipTaps(text, laidOut, events) { focused }
            .focusRequester(focus)
            .onFocusChanged {
                focused = it.isFocused
                events.onFocus(it.isFocused)
            }
            .onPreviewKeyEvent { hardwareKey(it.nativeKeyEvent, events) }
            .semantics { contentDescription = MESSAGE },
        inputTransformation = paste,
        outputTransformation = chips,
        onTextLayout = { result ->
            laidOut[0] = result
            onLayout(result)
        },
        textStyle = style,
        keyboardOptions = Keys,
        lineLimits = TextFieldLineLimits.MultiLine(1, LINES),
        cursorBrush = caret,
        decorator = { inner ->
            Box(Modifier.defaultMinSize(minHeight = 24.dp)) {
                if (text.text.isEmpty()) Placeholder(theme, placeholder, events, focused)
                inner()
            }
        },
    )
}

/** A tap on a chip goes to [FieldEvents.onChip] and not to the field, which would put the cursor beside it. */
private fun Modifier.chipTaps(text: FieldText, laidOut: Array<(() -> TextLayoutResult?)?>, events: FieldEvents, focused: () -> Boolean): Modifier = pointerInput(text, events) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (text.text.isEmpty()) {
            // The first tap opens the keyboard; the next one takes what is suggested. A long touch stays the field's own (Paste).
            if (!focused() || events.suggestion() == null) return@awaitEachGesture
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation(PointerEventPass.Initial) } ?: return@awaitEachGesture
            if ((up.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
            up.consume()
            return@awaitEachGesture events.onSuggestion()
        }
        val chips = DraftChips.of(text.text)
        if (chips.isEmpty()) return@awaitEachGesture
        val layout = laidOut[0]?.invoke() ?: return@awaitEachGesture
        // getBoundingBox throws on an offset outside the laid-out text, and on any offset of an empty one.
        val shown = layout.layoutInput.text.length
        if (shown == 0) return@awaitEachGesture
        val at = layout.getOffsetForPosition(down.position)
        val box = layout.getBoundingBox(at.coerceIn(0, shown - 1))
        if (!box.inflate(4.dp.toPx()).contains(down.position)) return@awaitEachGesture
        val chip = chips.firstOrNull { at >= it.shownStart && at < it.shownEnd } ?: return@awaitEachGesture
        val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
        if ((up.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
        up.consume()
        events.onChip(chip)
    }
}

/** Enter sends on a real keyboard and Shift+Enter is a new line, or Ctrl+Enter sends. The keyboard on screen always writes a new line. */
private fun hardwareKey(e: KeyEvent, events: FieldEvents): Boolean {
    if (e.device?.isVirtual != false || e.flags and KeyEvent.FLAG_SOFT_KEYBOARD != 0) return false
    val mine = when (e.keyCode) {
        KeyEvent.KEYCODE_ENTER -> if (events.enterSends()) !e.isShiftPressed else e.isCtrlPressed
        KeyEvent.KEYCODE_ESCAPE -> true
        else -> false
    }
    if (!mine) return false
    if (e.action != KeyEvent.ACTION_DOWN) return e.keyCode == KeyEvent.KEYCODE_ENTER
    return if (e.keyCode == KeyEvent.KEYCODE_ENTER) events.onEnter() else events.onEscape()
}
