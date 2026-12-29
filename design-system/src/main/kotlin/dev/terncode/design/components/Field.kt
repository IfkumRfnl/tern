package dev.terncode.design.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** `.fld` and `.npf`: 52 dp, full outline. Holds any editor; [TextField] puts a single line in it. */
@Composable
fun FieldShell(
    theme: Theme,
    modifier: Modifier = Modifier,
    icon: IconShape? = null,
    focused: Boolean = false,
    error: Boolean = false,
    radius: Dp = Radius.bar,
    content: @Composable RowScope.() -> Unit,
) {
    val edge = when {
        focused -> theme.accent.base
        error -> theme.status.danger
        else -> theme.stroke.strong
    }
    Row(
        modifier
            .fillMaxWidth()
            .surface(Color.Transparent, edge, radius)
            .defaultMinSize(minHeight = 52.dp)
            .padding(horizontal = 17.dp),
        Arrangement.spacedBy(10.dp),
        Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, theme.text.tertiary)
        content()
    }
}

/** A single line in a [FieldShell]. [label] is for screen readers; the prototype shows only the placeholder. */
@Composable
fun TextField(
    theme: Theme,
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    icon: IconShape? = null,
    placeholder: String = label,
    error: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    onDone: (() -> Unit)? = null,
    hidden: Boolean = false,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val style = remember(theme) { Type.bodyL.copy(color = theme.text.primary) }
    val caret = remember(theme) { SolidColor(theme.text.primary) }
    FieldShell(theme, modifier, icon, focused, error) {
        val decorator = TextFieldDecorator { inner ->
            Box(Modifier.defaultMinSize(minHeight = 48.dp), Alignment.CenterStart) {
                if (state.text.isEmpty()) {
                    Text(placeholder, Type.bodyL, theme.text.tertiary, Modifier.clearAndSetSemantics { }, maxLines = 1)
                }
                inner()
            }
        }
        val line = Modifier.weight(1f).semantics { contentDescription = label }
        val done = onDone?.let { KeyboardActionHandler { _ -> it() } }
        // A password is neither shown nor copied.
        if (hidden) BasicSecureTextField(
            state, line, textStyle = style, keyboardOptions = keyboard, onKeyboardAction = done, interactionSource = source, cursorBrush = caret, decorator = decorator,
        ) else BasicTextField(
            state, line, textStyle = style, keyboardOptions = keyboard, onKeyboardAction = done, lineLimits = TextFieldLineLimits.SingleLine,
            interactionSource = source, cursorBrush = caret, decorator = decorator,
        )
    }
}
