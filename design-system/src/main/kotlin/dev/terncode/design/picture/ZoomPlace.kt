package dev.terncode.design.picture

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified

/** Where a picture that is fitted into its room stands: [scale] times as large, its middle [moved] from the middle of the room. */
internal data class ZoomPlace(val scale: Float = 1f, val moved: Offset = Offset.Zero) {
    val isIn: Boolean get() = scale > 1f

    /**
     * After fingers around [at] moved by [pan] and spread by [zoom]: what is between them stays there. Without a finger
     * down there is no such place (Compose says [Offset.Unspecified]), and nothing moves.
     */
    fun after(zoom: Float, pan: Offset, at: Offset, picture: Size, room: Size): ZoomPlace {
        if (!at.isSpecified || !zoom.isFinite()) return this
        val next = (scale * zoom).coerceIn(1f, MOST)
        val from = at - Offset(room.width / 2, room.height / 2)
        return ZoomPlace(next, kept((moved - from) * (next / scale) + from + pan, next, picture, room))
    }

    /** Two taps at [at]: closer there, or back to the whole picture. */
    fun tapped(at: Offset, picture: Size, room: Size): ZoomPlace =
        if (scale > 1.05f) ZoomPlace() else ZoomPlace().after(CLOSER, Offset.Zero, at, picture, room)

    private companion object {
        const val MOST = 8f
        const val CLOSER = 2.5f

        /** The picture, not the room around it, covers the room as far as it can: it never leaves the screen. */
        fun kept(to: Offset, scale: Float, picture: Size, room: Size): Offset {
            if (picture.width <= 0f || picture.height <= 0f) return Offset.Zero
            val fit = minOf(room.width / picture.width, room.height / picture.height) * scale
            val x = maxOf(0f, (picture.width * fit - room.width) / 2)
            val y = maxOf(0f, (picture.height * fit - room.height) / 2)
            return Offset(to.x.coerceIn(-x, x), to.y.coerceIn(-y, y))
        }
    }
}
