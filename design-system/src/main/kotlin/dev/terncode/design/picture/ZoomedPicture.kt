package dev.terncode.design.picture

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.toSize

/**
 * A picture fitted into its room: two fingers zoom, one moves it once it is zoomed, two taps zoom in and out. [onZoom]:
 * whether it is zoomed in. One finger on a picture that is not zoomed is left to what is around it, such as a gallery.
 */
@Composable
fun ZoomedPicture(picture: ImageBitmap, name: String?, modifier: Modifier, onZoom: (Boolean) -> Unit = {}) {
    var place by remember(picture) { mutableStateOf(ZoomPlace()) }
    val tell by rememberUpdatedState(onZoom)
    Box(
        modifier.clipToBounds()
            .pointerInput(picture) {
                val whole = Size(picture.width.toFloat(), picture.height.toFloat())
                fun put(next: ZoomPlace) {
                    if (next.isIn != place.isIn) tell(next.isIn)
                    place = next
                }
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2 || place.isIn) {
                            put(place.after(event.calculateZoom(), event.calculatePan(), event.calculateCentroid(), whole, size.toSize()))
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(picture) {
                detectTapGestures(onDoubleTap = { at ->
                    val next = place.tapped(at, Size(picture.width.toFloat(), picture.height.toFloat()), size.toSize())
                    tell(next.isIn)
                    place = next
                })
            },
    ) {
        Image(
            picture, name,
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = place.scale
                scaleY = place.scale
                translationX = place.moved.x
                translationY = place.moved.y
            },
            contentScale = ContentScale.Fit,
        )
    }
}
