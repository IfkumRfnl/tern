// The gallery outside the thread follows T3 Code apps/mobile/src/components/ui/FilePreviewGallery.tsx (useFilePreviewGallery:
// a pull request's or a file's pictures open as one gallery) and apps/mobile/src/components/MediaActionsMenu.tsx (a long
// press offers what can be done with the picture) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.shell

import android.content.Context
import dev.terncode.feature.prose.ProsePicture
import dev.terncode.feature.thread.ui.Gallery
import dev.terncode.feature.thread.ui.PictureAct
import dev.terncode.feature.thread.ui.PictureGallery
import dev.terncode.feature.thread.ui.VideoSheet
import dev.terncode.feature.thread.ui.pictureMenu
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Pictures
import dev.terncode.live.ForgePlace

/** Pictures of a page outside a thread (a pull request, a file): the thread's gallery over the whole screen, and its menu on a long press. */
internal class PictureSheet(private val app: AppModel, private val context: Context, private val environmentId: String, private val forge: ForgePlace? = null) {
    /** [chosen] among [all] of its text; false where there is nowhere to show it. */
    fun open(pictures: Pictures, chosen: ProsePicture, all: List<ProsePicture>): Boolean {
        val mark = chosen.ref as? AttachmentMark ?: return false
        val overlays = app.overlays ?: return false
        val gallery = Gallery.of(mark, all.mapNotNull { it.ref as? AttachmentMark })
        // The same page as a message's pictures in the thread, over the whole screen.
        overlays.openSheet("Pictures", cover = true) { sheet -> PictureGallery(overlays.theme, pictures, gallery, ::act, sheet::close) }
        return true
    }

    /** A video over the whole screen, from [at] on. */
    fun play(pictures: Pictures, video: AttachmentMark, at: Int): Boolean {
        val overlays = app.overlays ?: return false
        overlays.openSheet(video.name, cover = true) { sheet -> VideoSheet(overlays.theme, pictures, video, at, ::act, sheet::close) }
        return true
    }

    /** T3's media actions: save, copy, share. */
    fun menu(chosen: ProsePicture) {
        val mark = chosen.ref as? AttachmentMark ?: return
        app.overlays?.let { pictureMenu(it, mark, ::act) }
    }

    private fun act(mark: AttachmentMark, act: PictureAct) = pictureAct(app, context, environmentId, mark, act, forge)
}
