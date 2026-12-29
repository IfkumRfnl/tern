// Saving and sharing a video of a message follows T3 Code apps/mobile/src/state/mediaActions.ts ("Save video", "Share",
// "Saved to Movies/T3 Code") and apps/mobile/src/lib/saveToMediaLibrary.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import dev.terncode.feature.thread.ui.PictureAct
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.VideoMarks
import dev.terncode.live.FileDesk
import dev.terncode.live.ForgePlace
import dev.terncode.live.SharedFiles
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A video of a message: its copy on the phone (fetched once), saved into the phone's videos or handed to another app. */
internal fun videoAct(app: AppModel, context: Context, environmentId: String, video: AttachmentMark, act: PictureAct, forge: ForgePlace? = null) {
    val backend = app.phone?.backend ?: return
    app.scope.launch {
        val file = backend.pictures.video(environmentId, video, forge)
        if (file == null) {
            app.overlays?.toast("The video did not come")
            return@launch
        }
        when (act) {
            PictureAct.Save -> app.overlays?.toast(if (withContext(Dispatchers.IO) { saveVideo(context, file, video) }) "Saved to $MOVIES" else "Could not save video")
            PictureAct.Share, PictureAct.Copy -> {
                val shared = withContext(Dispatchers.IO) { handed(context, file, video.name) }
                if (shared == null) app.overlays?.toast("Could not share file")
                else share(app, context, Intent(Intent.ACTION_SEND).setType(VideoMarks.mimeOf(video)).putExtra(Intent.EXTRA_STREAM, SharedFiles.uri(context, shared)))
            }
        }
    }
}

/** A copy where [SharedFiles] lets another app read it, under the video's own name; it goes with the others when there is too much. */
private fun handed(context: Context, file: File, name: String): File? = try {
    File(File(SharedFiles.folder(context), UUID.randomUUID().toString().filter { it != '-' }), FileDesk.clean(name)).also {
        it.parentFile?.mkdirs()
        file.copyTo(it, overwrite = true)
    }
} catch (_: IOException) {
    null
}

/** Into the phone's videos, where its gallery app finds it; no permission is needed for that. Not on the main thread. */
internal fun saveVideo(context: Context, file: File, video: AttachmentMark): Boolean {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, FileDesk.clean(video.name))
        put(MediaStore.Video.Media.MIME_TYPE, VideoMarks.mimeOf(video))
        put(MediaStore.Video.Media.RELATIVE_PATH, MOVIES)
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return false
    return try {
        (resolver.openOutputStream(uri) ?: throw IOException()).use { out -> file.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        true
    } catch (_: IOException) {
        resolver.delete(uri, null, null)
        false
    } catch (_: SecurityException) {
        resolver.delete(uri, null, null)
        false
    }
}

private fun share(app: AppModel, context: Context, send: Intent) {
    try {
        context.startActivity(Intent.createChooser(send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    } catch (_: ActivityNotFoundException) {
        app.overlays?.toast("Nothing on this phone opens that")
    }
}

private const val MOVIES = "Movies/Tern Code"
