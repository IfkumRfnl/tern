package dev.terncode.design.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.AvatarColors
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

private val Letter = Type.ui(14f, 14f, 600, -0.2f)
private val LetterSmall = Type.ui(11f, 11f, 600, -0.2f)

/** `.av`: the project's letter, 36 dp or 24 dp, with an environment dot that is cut out of [under]. Decorative. */
@Composable
fun Avatar(
    letter: String,
    colors: AvatarColors,
    modifier: Modifier = Modifier,
    small: Boolean = false,
    env: Color? = null,
    under: Color = Color.Transparent,
) {
    Box(
        modifier
            .clearAndSetSemantics { }
            .size(if (small) 24.dp else 36.dp)
            .surface(colors.fill, radius = if (small) Radius.avatarSmall else Radius.avatar)
            .drawWithContent {
                drawContent()
                if (env != null) {
                    val c = Offset(size.width - 3.dp.toPx(), size.height - 3.dp.toPx())
                    drawCircle(under, 6.dp.toPx(), c)
                    drawCircle(env, 4.dp.toPx(), c)
                }
            },
        Alignment.Center,
    ) { Text(letter, if (small) LetterSmall else Letter, colors.letter, maxLines = 1) }
}

/** `.envdot`: filled when the machine is reachable, a ring when not. Decorative: the name is next to it. */
@Composable
fun EnvDot(theme: Theme, color: Color, modifier: Modifier = Modifier, online: Boolean = true) {
    val ring = theme.text.tertiary
    Spacer(
        modifier.size(8.dp).drawBehind {
            if (online) drawCircle(color) else drawCircle(ring, 3.25.dp.toPx(), style = Stroke(1.5.dp.toPx()))
        },
    )
}
