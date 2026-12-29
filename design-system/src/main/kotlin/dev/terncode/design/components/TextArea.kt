package dev.terncode.design.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** Several lines. Grows with its words up to [max]. */
@Composable
fun TextArea(
    theme: Theme,
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = label,
    min: Dp = 112.dp,
    max: Dp = 260.dp,
    style: TextStyle = Type.bodyL,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val ink = remember(theme, style) { style.copy(color = theme.text.primary) }
    val caret = remember(theme) { SolidColor(theme.text.primary) }
    Box(modifier.fillMaxWidth().surface(Color.Transparent, if (focused) theme.accent.base else theme.stroke.strong, Radius.card).padding(horizontal = 16.dp, vertical = 12.dp)) {
        BasicTextField(
            state, Modifier.fillMaxWidth().heightIn(min, max).semantics { contentDescription = label }, textStyle = ink, interactionSource = source, cursorBrush = caret,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), lineLimits = TextFieldLineLimits.MultiLine(),
            decorator = TextFieldDecorator { inner ->
                if (state.text.isEmpty()) Text(placeholder, style, theme.text.tertiary, Modifier.clearAndSetSemantics { })
                inner()
            },
        )
    }
}
