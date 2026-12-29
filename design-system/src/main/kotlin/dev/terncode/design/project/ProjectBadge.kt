package dev.terncode.design.project

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.terncode.design.components.Text
import dev.terncode.design.tokens.Fonts

/** Where favicons come from: the app sets it. Reading [icon] in composition or in draw follows its arrival. */
object ProjectIcons {
    interface Source {
        /** Null while there is none, or none yet: the mark stands in. Asks the machine once per process. */
        fun icon(mark: ProjectMark): ProjectIcon?
    }

    @Volatile
    var source: Source? = null

    fun icon(mark: ProjectMark): ProjectIcon? = if (mark.chosen || mark.root.isEmpty()) null else source?.icon(mark)
}

/**
 * A favicon. [isMark]: an SVG drawn in `currentColor` only, which has no colour of its own in a picture (a browser draws
 * it black): it takes the colour of the text, so it shows on dark and on light.
 */
class ProjectIcon(val bitmap: ImageBitmap, val isMark: Boolean)

/** How a favicon is drawn on [theme]'s ground. */
fun ProjectIcon.filter(text: Color): ColorFilter? = if (isMark) ColorFilter.tint(text, BlendMode.SrcIn) else null

/** A project's favicon, or its emoji, or its monogram on its colour. */
@Composable
fun ProjectBadge(mark: ProjectMark, size: Dp = 20.dp, modifier: Modifier = Modifier, ink: Color = Color.Black) {
    val icon = ProjectIcons.icon(mark)
    if (icon != null) {
        Image(icon.bitmap, null, modifier.size(size).clip(RoundedCornerShape(size * 0.16f)), contentScale = ContentScale.Fit, colorFilter = icon.filter(ink))
        return
    }
    if (mark.isScratch) {
        Box(modifier.size(size).background(ProjectColors.fill(mark.color), RoundedCornerShape(size * 0.25f)), Alignment.Center) {
            dev.terncode.design.icons.Icon(dev.terncode.design.icons.Icons.NoProject, ProjectColors.ink(mark.color), size = size * 0.7f)
        }
        return
    }
    val emoji = mark.emoji
    if (emoji != null) {
        Box(modifier.size(size), Alignment.Center) { Text(emoji, TextStyle(fontSize = (size.value * 0.75f).sp), androidx.compose.ui.graphics.Color.Unspecified, maxLines = 1) }
        return
    }
    val scale = if (mark.text.codePointCount(0, mark.text.length) == 1) 0.6f else 0.5f
    Box(modifier.size(size).background(ProjectColors.fill(mark.color), RoundedCornerShape(size * 0.25f)), Alignment.Center) {
        Text(mark.text, TextStyle(fontFamily = Fonts.code, fontWeight = FontWeight.Bold, fontSize = (size.value * scale).sp), ProjectColors.ink(mark.color), maxLines = 1)
    }
}
