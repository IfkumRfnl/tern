// A long press on a picture in a message follows T3 Code apps/mobile/src/components/MediaActionsMenu.tsx and
// apps/mobile/src/state/mediaActions.ts at 2fe9f932 (MIT, see NOTICE): the gallery's actions, from the picture itself.
package dev.terncode.feature.thread.ui

import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.VideoMarks

/** Save, copy or share [file], as the gallery offers them; a video is saved or shared (T3: "Save video", "Share"). */
fun pictureMenu(overlays: Overlays, file: AttachmentMark, act: (AttachmentMark, PictureAct) -> Unit) {
    val acts = if (VideoMarks.isVideo(file)) {
        listOf(Choice(PictureAct.Save, "Save video", icon = Icons.ArrowDown), Choice(PictureAct.Share, "Share", icon = Icons.ShareNodes))
    } else listOf(
        Choice(PictureAct.Save, "Save image", icon = Icons.ArrowDown),
        Choice(PictureAct.Copy, "Copy", icon = Icons.Copy),
        Choice(PictureAct.Share, "Share", icon = Icons.ShareNodes),
    )
    overlays.choose(file.name, acts, find = false) { act(file, it) }
}
