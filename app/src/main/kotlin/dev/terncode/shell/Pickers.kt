package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.terncode.feature.composer.PickKind
import dev.terncode.live.CameraFile
import dev.terncode.live.PickedUri

/** The phone's own pickers, for the message of [draftKey]: they need no permission, and give only what the user picks. Null: there is no machine to send to. */
@Composable
internal fun rememberPickers(app: AppModel, draftKey: String): ((PickKind) -> Unit)? = rememberPickers(app) { draftKey }

/** Pickers whose files go to the field named when one is opened: the answer to a question (T3's question attachments). */
@Composable
internal fun rememberTargetedPickers(app: AppModel): ((String, PickKind) -> Unit)? {
    var target by rememberSaveable { mutableStateOf("") }
    val pick = rememberPickers(app) { target } ?: return null
    return remember(pick) {
        { key, kind ->
            target = key
            pick(kind)
        }
    }
}

/** [draftKey] is asked when the picked files come. */
@Composable
internal fun rememberPickers(app: AppModel, draftKey: () -> String): ((PickKind) -> Unit)? {
    val backend = app.phone?.backend ?: return null
    val context = LocalContext.current
    fun take(uris: List<Uri>, isOurs: Boolean = false) {
        val app = context.applicationContext
        if (uris.isNotEmpty()) backend.attachments.add(draftKey(), uris.map { uri -> { PickedUri(app, uri, isOurs).picked() } })
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MOST_PHOTOS)) { take(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { take(it) }
    // The app may be ended while the camera is in front.
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { isTaken ->
        shot?.let { if (isTaken) take(listOf(Uri.parse(it)), isOurs = true) }
        shot = null
    }
    val panel = rememberCamera(app, taken = { backend.attachments.add(draftKey(), listOf(it)) }, pickPhoto = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }) {
        try {
            CameraFile.make(context).let {
                shot = it.toString()
                camera.launch(it)
            }
        } catch (_: ActivityNotFoundException) {
            app.overlays?.toast("Nothing on this phone can do that")
        } catch (_: SecurityException) {
            app.overlays?.toast("Nothing on this phone can do that")
        }
    }
    return remember(photos, files, panel) {
        { kind ->
            try {
                when (kind) {
                    PickKind.Photos -> photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    PickKind.Files -> files.launch(arrayOf("*/*"))
                    PickKind.Camera -> panel()
                }
            } catch (_: ActivityNotFoundException) {
                app.overlays?.toast("Nothing on this phone can do that")
            } catch (_: SecurityException) {
                app.overlays?.toast("Nothing on this phone can do that")
            }
        }
    }
}

private const val MOST_PHOTOS = 20
