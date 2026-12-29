package dev.terncode.feature.thread.view

import androidx.compose.ui.graphics.ImageBitmap
import dev.terncode.feature.thread.model.ToolIcon

/** The pictures of [ToolIcon]s, for a light or a [dark] ground. [side] as in [Pictures]. */
interface ToolPictures {
    /** Main thread, at once: what is in memory. */
    fun ready(icon: ToolIcon, dark: Boolean, side: Int): ImageBitmap?

    /** Null: there is none, or the machine is not there. One that did not come is not asked for again for a while. */
    suspend fun load(icon: ToolIcon, dark: Boolean, side: Int): ImageBitmap?
}
