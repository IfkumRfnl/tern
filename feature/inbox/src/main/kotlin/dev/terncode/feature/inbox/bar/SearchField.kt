package dev.terncode.feature.inbox.bar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.delay

private const val PLACEHOLDER = "Search or jump"

/** How long after the first frame the real field is built. */
private const val FIELD_LATER_MS = 600L
private val QuietPress = PressLook(radius = 20.dp, alpha = 0f)

/**
 * `.sfield`. A text field is one of the costliest things to build, so the first frames show only its words; the field
 * takes their place once the app is idle, or at the first touch.
 */
@Composable
internal fun SearchField(theme: Theme, search: SearchState, handler: BarHandler, modifier: Modifier) {
    var built by remember { mutableStateOf(false) }
    var focusNow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(FIELD_LATER_MS)
        built = true
    }
    val open = search.open
    val row = if (open) modifier.padding(start = 15.dp, end = 12.dp) else modifier.fieldEdge(theme.stroke.subtle).padding(start = 17.dp, end = 12.dp)
    Row(row, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Icon(Icons.Search, theme.text.tertiary)
        if (built) {
            Field(theme, search, handler, focusNow)
        } else {
            Box(
                Modifier
                    .tap(theme, QuietPress) {
                        focusNow = true
                        built = true
                    }
                    .semantics { contentDescription = PLACEHOLDER }
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                Alignment.CenterStart,
            ) { Placeholder(theme) }
        }
    }
}

@Composable
private fun Placeholder(theme: Theme) {
    Text(PLACEHOLDER, Type.bodyL, theme.text.tertiary, Modifier.clearAndSetSemantics { }, maxLines = 1)
}

private val Keys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Go)

@Composable
private fun Field(theme: Theme, search: SearchState, handler: BarHandler, focusNow: Boolean) {
    val style = remember(theme) { Type.bodyL.copy(color = theme.text.primary) }
    val caret = remember(theme) { SolidColor(theme.text.primary) }
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    if (focusNow) LaunchedEffect(Unit) { focus.requestFocus() }
    // Closed from outside (back, the x, a result): the field lets go of the keyboard. Not when it is built closed: the
    // keyboard may belong to another screen by then.
    var wasOpen by remember { mutableStateOf(search.open) }
    LaunchedEffect(search.open) {
        if (!search.open && wasOpen) manager.clearFocus()
        wasOpen = search.open
    }
    BasicTextField(
        search.typed,
        Modifier
            .fillMaxWidth()
            .focusRequester(focus)
            .onFocusChanged { if (it.isFocused) handler.search() }
            .semantics { contentDescription = PLACEHOLDER },
        textStyle = style,
        keyboardOptions = Keys,
        onKeyboardAction = { handler.go() },
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = caret,
        decorator = { inner ->
            Box(Modifier.defaultMinSize(minHeight = 54.dp), Alignment.CenterStart) {
                if (search.typed.text.isEmpty()) Placeholder(theme)
                inner()
            }
        },
    )
}
