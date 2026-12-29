// The place of a picture in a message follows T3 Code apps/mobile/src/features/threads/markdownImageSize.ts
// (resolveMarkdownImageDisplaySize, MARKDOWN_IMAGE_MAX_WIDTH) and ThreadMarkdownImage.tsx (the 16:9 frame while its size is not
// known) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.view

import dev.terncode.markdown.MediaSources
import java.util.concurrent.ConcurrentHashMap

/**
 * The sizes of pictures written in messages, in dp, once one was loaded. A message is laid out before its pictures come, and
 * a place that changed once it is drawn would move what is below it: a picture whose size is known gets T3's place (as
 * large as it is, the room or 480 by 480, its shape kept) the next time it is laid out; one that is not known yet gets a
 * 16:9 place as wide as T3's frame, and is fitted into it.
 */
object PictureSizes {
    private val known = ConcurrentHashMap<String, Pair<Float, Float>>()

    fun put(href: String, width: Float, height: Float) {
        if (width > 0f && height > 0f && known.size < MOST) known[href] = width to height
    }

    /** Width and height in dp within [room] dp. */
    fun placeOf(href: String, room: Float): Pair<Float, Float> {
        val size = known[href]?.let { (w, h) -> MediaSources.displaySize(w, h, room) }
        if (size != null) return size
        val width = minOf(room, MediaSources.MOST_SIDE)
        return width to width * 9f / 16f
    }

    private const val MOST = 2_000
}
