package dev.terncode.shell

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.ToastAction
import dev.terncode.feature.camera.Shot
import dev.terncode.feature.camera.openCamera
import dev.terncode.live.AttachDesk
import dev.terncode.live.CameraFile
import dev.terncode.live.Picked
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The camera over the composer (T3 `useComposerCamera`, ComposerCamera.tsx at 79b50ac5c). It goes with the screen it was
 * opened on. [taken] gets what a picker would give. [system]: the phone's camera app, where this one cannot open.
 *
 * An app that names the camera permission may not ask a camera app for a picture while the user refuses it (Android,
 * MediaStore.ACTION_IMAGE_CAPTURE): then the camera app is opened as such, and [pickPhoto] takes what was made there.
 */
@Composable
internal fun rememberCamera(app: AppModel, taken: (() -> Picked) -> Unit, pickPhoto: () -> Unit, system: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val take by rememberUpdatedState(taken)
    val pick by rememberUpdatedState(pickPhoto)
    val instead by rememberUpdatedState(system)
    val desk = remember { PanelDesk() }
    DisposableEffect(desk) { onDispose { desk.sheet?.close() } }
    fun open() {
        if (desk.sheet?.shown == true) return
        val here = app.stack.top
        val sheet = app.overlays?.openCamera(context, CameraFile.folder(context), AttachDesk.MOST_FILE) { shot ->
            desk.sheet = null
            when (shot) {
                is Shot.Taken -> take { picked(shot) }
                Shot.Closed -> Unit
                Shot.NoCamera -> instead()
                Shot.Failed -> app.overlays?.toast("The camera stopped. Try again")
            }
        } ?: return
        desk.sheet = sheet
        // Another screen came over this one: a link, a notification.
        scope.launch {
            snapshotFlow { app.stack.top !== here || !sheet.shown }.first { it }
            sheet.close()
        }
    }
    val outside = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { pick() }
    fun refused() {
        app.overlays?.toast(
            "No access to the camera",
            ToastAction("Camera app") {
                try {
                    outside.launch(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
                } catch (_: ActivityNotFoundException) {
                    app.overlays?.toast("Nothing on this phone can do that")
                }
            },
            ToastAction("Settings") { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) },
        )
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) open() else refused() }
    return remember(desk, ask) {
        {
            when {
                !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) -> instead()
                context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> open()
                else -> ask.launch(Manifest.permission.CAMERA)
            }
        }
    }
}

private class PanelDesk {
    var sheet: SheetState? = null
}

/** As a picked file: the picture is made smaller and the video goes as a file, and what the camera wrote is gone when it was read. */
private fun picked(shot: Shot.Taken): Picked {
    val file: File = shot.file
    return Picked(if (shot.isVideo) "video.mp4" else "photo.jpg", if (shot.isVideo) "video/mp4" else "image/jpeg", { file.delete() }) { file.inputStream() }
}
