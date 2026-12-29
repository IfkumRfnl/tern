package dev.terncode.design

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import dev.terncode.design.picture.ZoomPlace
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ZoomPlaceTest {
    private val room = Size(1000f, 2000f)

    /** Fitted it is 1000 x 500, in the middle of the room. */
    private val wide = Size(2000f, 1000f)

    @Test
    fun `lifting the last finger leaves a zoomed picture where it is`() {
        val zoomed = ZoomPlace().after(3f, Offset.Zero, Offset(200f, 1000f), wide, room)
        assertEquals(ZoomPlace(3f, Offset(600f, 0f)), zoomed)
        assertEquals(zoomed, zoomed.after(1f, Offset.Zero, Offset.Unspecified, wide, room))
    }

    @Test
    fun `a picture cannot be moved or tapped out of the screen`() {
        val far = ZoomPlace(2.5f).after(1f, Offset(9000f, 9000f), Offset(500f, 1000f), wide, room)
        // 2500 x 1250: it has more to show sideways only.
        assertEquals(Offset(750f, 0f), far.moved)
        assertEquals(Offset(0f, 0f), ZoomPlace().tapped(Offset(500f, 10f), wide, room).moved)
        // 6000 x 3000 can be moved both ways.
        assertEquals(Offset(-2500f, -500f), ZoomPlace(6f).after(1f, Offset(-9000f, -9000f), Offset(500f, 1000f), wide, room).moved)
        assertEquals(ZoomPlace(), far.after(0.1f, Offset.Zero, Offset(500f, 1000f), wide, room))
    }
}
