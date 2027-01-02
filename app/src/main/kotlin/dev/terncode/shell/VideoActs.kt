// Saving and sharing a video of a message follows T3 Code apps/mobile/src/state/mediaActions.ts ("Save video", "Share",
// "Saved to Movies/T3 Code") and apps/mobile/src/lib/saveToMediaLibrary.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import dev.terncode.calls.Took
import dev.terncode.feature.thread.ui.PictureAct
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.VideoMarks
import dev.terncode.live.Backend
import dev.terncode.live.CopyNote
import dev.terncode.live.FileDesk
import dev.terncode.live.ForgePlace
import dev.terncode.live.Seen
import dev.terncode.live.SharedFiles
import dev.terncode.live.VideoDesk
import dev.terncode.live.roomOf
import dev.terncode.live.take
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** A video of a message, of any size: saved into the phone's videos or handed to another app. */
internal fun videoAct(app: AppModel, context: Context, environmentId: String, video: AttachmentMark, act: PictureAct, forge: ForgePlace? = null) {
    val backend = app.phone?.backend ?: return
    val resource = VideoDesk.resourceOf(video, forge)
    app.scope.launch {
        when (act) {
            PictureAct.Save -> saveVideo(app, context, backend, environmentId, video.name, VideoMarks.mimeOf(video)) { out, room, seen ->
                val took = resource?.let { backend.calls(environmentId).file(it).take(out, room, seen) }
                // One the machine may not read on the web is there for everybody, as T3 has it.
                if (took == Took.Whole) null
                else if (took != null && !(took == Took.Refused && forge != null)) took.words(backend.calls(environmentId).name)
                else backend.pictures.webVideo(environmentId, video)?.let { if (written(it, out)) null else NO_ROOM } ?: NOT_THERE
            }
            PictureAct.Share, PictureAct.Copy -> {
                app.overlays?.toast("Fetching the video…")
                var why: String? = null
                val shared = backend.staying(environmentId) {
                    CopyNote.during(context, video.name, null) { seen ->
                        why = NOT_THERE
                        (resource?.let { backend.files.fetch(environmentId, it, video.name, again = false, seen = seen) { words -> why = words } }
                            ?: backend.pictures.webVideo(environmentId, video)?.let { withContext(Dispatchers.IO) { handed(context, it, video.name) } }).also { if (it != null) why = null }
                    }
                }
                if (shared == null) app.overlays?.toast(why ?: STOPPED)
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

private suspend fun written(file: File, out: OutputStream): Boolean = withContext(Dispatchers.IO) {
    try {
        file.inputStream().use { it.copyTo(out) }
        true
    } catch (_: IOException) {
        false
    }
}

/** A video of a machine's, saved as it comes. */
internal suspend fun saveVideo(app: AppModel, context: Context, environmentId: String, resource: JsonObject, name: String) {
    val backend = app.phone?.backend ?: return
    val machine = backend.calls(environmentId)
    saveVideo(app, context, backend, environmentId, name, VideoMarks.mimeOf(AttachmentMark("", name, false))) { out, room, seen -> machine.file(resource).take(out, room, seen).takeIf { it != Took.Whole }?.words(machine.name) }
}

/** One that is on the phone already. */
internal suspend fun saveVideo(app: AppModel, context: Context, file: File) {
    val backend = app.phone?.backend ?: return
    saveVideo(app, context, backend, null, file.name, VideoMarks.mimeOf(AttachmentMark("", file.name, false))) { out, _, _ -> if (written(file, out)) null else NO_ROOM }
}

/**
 * Into the phone's videos, where its gallery app finds it; no permission is needed for that. It is written there as it comes, so a
 * large one does not need its room twice, and is not to be seen before it is whole. It goes on when the user leaves the screen or
 * the app. [write]: all of it, at most so many bytes; null when it is there, else why not.
 */
private suspend fun saveVideo(app: AppModel, context: Context, backend: Backend, environmentId: String?, name: String, mime: String, write: suspend (OutputStream, Long, Seen) -> String?) = backend.staying(environmentId) {
    app.overlays?.toast("Saving video…")
    val resolver = context.contentResolver
    val problem = CopyNote.during(context, name, STOPPED) { seen -> withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, FileDesk.clean(name))
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.RELATIVE_PATH, MOVIES)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return@withContext NOT_SAVED
        var isThere = false
        try {
            val out = resolver.openOutputStream(uri) ?: return@withContext NOT_SAVED
            val why = out.use { write(it, roomOf(Environment.getExternalStorageDirectory()), seen) }
            if (why == null) isThere = resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) > 0
            why ?: NOT_SAVED.takeIf { !isThere }
        } catch (_: IOException) {
            NOT_SAVED
        } catch (_: SecurityException) {
            NOT_SAVED
        } finally {
            if (!isThere) runCatching { resolver.delete(uri, null, null) }
        }
    } }
    app.overlays?.toast(problem ?: "Saved to $MOVIES")
}

private fun share(app: AppModel, context: Context, send: Intent) {
    try {
        context.startActivity(Intent.createChooser(send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    } catch (_: ActivityNotFoundException) {
        app.overlays?.toast("Nothing on this phone opens that")
    }
}

private const val MOVIES = "Movies/Tern Code"
private const val NOT_SAVED = "Could not save video"
private const val STOPPED = "Stopped"
private const val NOT_THERE = "The video did not come"
private val NO_ROOM = Took.TooLarge.words("")
