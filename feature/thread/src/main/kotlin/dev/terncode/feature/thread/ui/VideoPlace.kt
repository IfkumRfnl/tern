// A message's video for pages outside the thread (a pull request, an issue), as T3 Code shows one there:
// apps/mobile/src/features/pull-requests/PullRequestMedia.tsx (MediaVideoPlayer, VideoPreviewModal) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Pictures

/** [video] in its frame, played there on a tap; [full]: over the whole screen, from where it was. */
@Composable
fun VideoPlace(theme: Theme, pictures: Pictures?, video: AttachmentMark, label: String, modifier: Modifier, hold: (() -> Unit)?, full: (AttachmentMark, Int) -> Unit) =
    VideoFrame(theme, pictures, video, label, modifier, hold, full)

/** [video] over the whole screen, played at once from [at]. */
@Composable
fun VideoSheet(theme: Theme, pictures: Pictures?, video: AttachmentMark, at: Int, act: (AttachmentMark, PictureAct) -> Unit, onBack: () -> Unit) =
    VideoPage(theme, pictures, video, at, act) { title -> GalleryBar(theme, title, "", onBack) }
