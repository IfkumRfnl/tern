package dev.terncode.feature.files

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import dev.terncode.design.picture.ZoomedPicture
import dev.terncode.design.page.PageWords
import dev.terncode.design.picture.SvgRaster
import dev.terncode.design.tokens.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An SVG file drawn as a picture as large as the page (no web page, the user's choice), zoomed as any other picture. */
@Composable
internal fun SvgFile(theme: Theme, text: String, modifier: Modifier) = BoxWithConstraints(modifier) {
    val side = minOf(constraints.maxWidth, constraints.maxHeight).coerceAtLeast(1)
    val density = LocalDensity.current.density
    // Null while it is drawn; a failure stays a failure for this text.
    val drawn by produceState<Result<ImageBitmap>?>(null, text, side) {
        value = withContext(Dispatchers.Default) {
            SvgRaster.render(text, side, LARGEST, density, grow = true)?.asImageBitmap()?.let { Result.success(it) } ?: Result.failure(NoPicture())
        }
    }
    val shown = drawn
    when {
        shown == null -> PageWords(theme, "Loading…")
        shown.isFailure -> PageWords(theme, "Image unavailable")
        else -> ZoomedPicture(shown.getOrThrow(), null, Modifier.fillMaxSize())
    }
}

private class NoPicture : RuntimeException()

private const val LARGEST = 4096f
