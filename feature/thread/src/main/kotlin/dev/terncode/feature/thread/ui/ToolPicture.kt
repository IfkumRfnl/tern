// How it looks follows T3 Code apps/mobile/src/features/threads/thread-work-log.tsx (ToolActivityImage) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.model.ToolIcon
import dev.terncode.feature.thread.view.ToolPictures

/** Over the glyph that is drawn in its place, which stays while the picture is not here and when it does not come. */
@Composable
internal fun ToolPicture(theme: Theme, pictures: ToolPictures, icon: ToolIcon, modifier: Modifier) = key(icon, theme.dark) {
    val side = with(LocalDensity.current) { 16.dp.roundToPx() }
    var picture by remember { mutableStateOf(pictures.ready(icon, theme.dark, side)) }
    if (picture == null) LaunchedEffect(pictures) { picture = pictures.load(icon, theme.dark, side) }
    picture?.let {
        // Beside glyphs in quiet ink: T3 darkens it on a light ground and thins it on a dark one.
        Box(modifier.size(16.dp).background(theme.bg.base)) {
            Image(it, null, Modifier.fillMaxSize().clip(RoundedCornerShape(3.dp)), contentScale = ContentScale.Fit, alpha = if (theme.dark) 0.7f else 1f, colorFilter = if (theme.dark) null else DARKER)
        }
    }
}

private val DARKER = ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(0.7f, 0.7f, 0.7f, 1f) })
