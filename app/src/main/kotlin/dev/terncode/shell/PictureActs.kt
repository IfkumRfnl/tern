// Saving and sharing a picture of a message follows T3 Code apps/mobile/src/state/mediaActions.ts and
// apps/mobile/src/lib/saveToMediaLibrary.ts at 2fe9f932 (MIT, see NOTICE): saved into a folder of the app's name
// under Pictures, and the phone says where it went.
package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import dev.terncode.feature.thread.ui.PictureAct
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.VideoMarks
import dev.terncode.live.ForgePlace
import dev.terncode.live.PictureResources
import dev.terncode.live.SharedFiles
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A picture of a message: fetched once (the machine's copy is kept), then saved, shared or copied. */
internal fun pictureAct(app: AppModel, context: Context, environmentId: String, picture: AttachmentMark, act: PictureAct, forge: ForgePlace? = null) {
    if (VideoMarks.isVideo(picture)) return videoAct(app, context, environmentId, picture, act, forge)
    val backend = app.phone?.backend ?: return
    app.scope.launch {
        // One on the web is the phone's own copy; the machine has none.
        val file = if (PictureResources.webOf(picture) != null) backend.pictures.file(environmentId, picture, forge) else backend.files.picture(environmentId, picture)
        if (file == null) {
            app.overlays?.toast("The picture did not come")
            return@launch
        }
        when (act) {
            PictureAct.Save -> app.overlays?.toast(if (withContext(Dispatchers.IO) { savePicture(context, file) }) "Saved to $FOLDER" else "Could not save image")
            PictureAct.Share -> start(app, context, Intent.createChooser(Intent(Intent.ACTION_SEND).setType(type(file)).putExtra(Intent.EXTRA_STREAM, SharedFiles.uri(context, file)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
            PictureAct.Copy -> {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(context.contentResolver, picture.name, SharedFiles.uri(context, file)))
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.overlays?.toast("Copied")
            }
        }
    }
}

private fun type(file: File): String = SharedFiles.typeOf(file.name).takeIf { it.startsWith("image/") } ?: sniffed(file) ?: "image/*"

/** A picture kept under a name without its kind (one from the web) is known by its first bytes. */
private fun sniffed(file: File): String? {
    val head = ByteArray(12)
    val n = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
    fun at(i: Int, vararg b: Int) = n >= i + b.size && b.indices.all { head[i + it] == b[it].toByte() }
    return when {
        at(0, 0x89, 0x50, 0x4E, 0x47) -> "image/png"
        at(0, 0xFF, 0xD8, 0xFF) -> "image/jpeg"
        at(0, 0x47, 0x49, 0x46, 0x38) -> "image/gif"
        at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50) -> "image/webp"
        else -> null
    }
}

/** Into the phone's pictures, where its gallery app finds it; no permission is needed for that. Not on the main thread. */
internal fun savePicture(context: Context, file: File): Boolean {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
        put(MediaStore.Images.Media.MIME_TYPE, type(file))
        put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return false
    return try {
        (resolver.openOutputStream(uri) ?: throw IOException()).use { out -> file.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        true
    } catch (_: IOException) {
        resolver.delete(uri, null, null)
        false
    } catch (_: SecurityException) {
        resolver.delete(uri, null, null)
        false
    }
}

private fun start(app: AppModel, context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        app.overlays?.toast("Nothing on this phone opens that")
    }
}

private const val FOLDER = "Pictures/Tern Code"
