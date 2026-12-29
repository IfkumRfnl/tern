package dev.terncode.feature.camera

import android.annotation.SuppressLint
import android.content.Context
import android.util.Rational
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executor

/**
 * CameraX behind the panel. The library is first touched in [open], off the main thread; [release] gives the camera back.
 *
 * After T3 Code (MIT): apps/mobile-nitro/Modules/T3UIKit/android/.../t3uikit/ComposerCamera.kt at 79b50ac5c.
 */
internal class PhoneLens(private val context: Context, private val owner: LifecycleOwner, private val mostBytes: Long) : Lens {
    /** What the preview is drawn from. Stays after [release], so the last picture stands while the panel leaves. */
    var surface by mutableStateOf<SurfaceRequest?>(null)
        private set
    var canFlip by mutableStateOf(false)
        private set
    var opened: () -> Unit = {}
    var failed: () -> Unit = {}

    private class Parts(val provider: ProcessCameraProvider, val live: Preview, val image: ImageCapture, val video: VideoCapture<Recorder>)

    private val main = Executor { context.mainExecutor.execute(it) }
    private var parts: Parts? = null
    private var recording: Recording? = null
    private var isFront = false
    private var isReleased = false
    private var size = IntSize.Zero
    private var turn = Surface.ROTATION_0

    /** This camera cannot give a photo and a video at once: they take turns. */
    private var takesTurns = false
    private var isTurned = false
    private var watched: LiveData<CameraState>? = null
    private val watcher = Observer<CameraState> { state ->
        when {
            isReleased -> Unit
            state.error?.type == CameraState.ErrorType.CRITICAL -> failed()
            state.type == CameraState.Type.OPEN -> opened()
        }
    }

    /** The display may be locked while the phone is not held upright: the picture is upright all the same. */
    private val tilt = object : OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
            val p = parts ?: return
            if (degrees == ORIENTATION_UNKNOWN || recording != null) return
            val held = when (degrees) {
                in 45..134 -> Surface.ROTATION_270
                in 135..224 -> Surface.ROTATION_180
                in 225..314 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
            if (p.image.targetRotation != held) p.image.targetRotation = held
            if (p.video.targetRotation != held) p.video.targetRotation = held
        }
    }

    /** [size] and [turn] of the preview as it stands on the screen: the picture is cut to what is seen. */
    suspend fun open(size: IntSize, turn: Int) {
        this.size = size
        this.turn = turn
        try {
            val p = parts ?: withContext(Dispatchers.Default) { make() }.also { parts = it }
            if (isReleased) return
            if (recording != null) {
                isTurned = true
                return
            }
            val back = p.provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
            val front = p.provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
            if (!back) isFront = true
            canFlip = back && front
            tilt.enable()
            bind()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (!isReleased) failed()
        }
    }

    private suspend fun make(): Parts {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val quality = QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD))
        return Parts(provider, Preview.Builder().build(), ImageCapture.Builder().build(), VideoCapture.withOutput(Recorder.Builder().setQualitySelector(quality).build()))
    }

    fun flip() {
        isFront = !isFront
        try {
            bind()
        } catch (_: RuntimeException) {
            failed()
        }
    }

    private fun bind() {
        val p = parts ?: return
        takesTurns = false
        isTurned = false
        try {
            bind(p, p.image, p.video)
        } catch (_: IllegalArgumentException) {
            takesTurns = true
            bind(p, p.image)
        }
    }

    private fun bind(p: Parts, vararg takes: UseCase) {
        p.provider.unbindAll()
        p.live.targetRotation = turn
        p.live.setSurfaceProvider(main) { if (!isReleased) surface = it }
        val group = UseCaseGroup.Builder().addUseCase(p.live)
        for (t in takes) group.addUseCase(t)
        if (size.width > 0 && size.height > 0) group.setViewPort(ViewPort.Builder(Rational(size.width, size.height), turn).build())
        watch(p.provider.bindToLifecycle(owner, if (isFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, group.build()))
    }

    private fun watch(camera: Camera) {
        watched?.removeObserver(watcher)
        watched = camera.cameraInfo.cameraState.also { it.observe(owner, watcher) }
    }

    override fun photo(to: File, saved: (ok: Boolean) -> Unit) {
        val image = parts?.image ?: return saved(false)
        image.takePicture(
            ImageCapture.OutputFileOptions.Builder(to).build(), main,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) = saved(true)
                override fun onError(exception: ImageCaptureException) = saved(false)
            },
        )
    }

    @SuppressLint("MissingPermission") // [sound] says that it is there.
    override fun film(to: File, sound: Boolean, told: (Film) -> Unit) {
        val p = parts ?: return told(Film.Ended(false))
        try {
            if (takesTurns) bind(p, p.video)
            // CameraX keeps a part of this for the container.
            val pending = p.video.output.prepareRecording(context, FileOutputOptions.Builder(to).setFileSizeLimit(mostBytes).build())
            recording = (if (sound) pending.withAudioEnabled() else pending).start(main) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    recording = null
                    val isWhole = !event.hasError() || event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED
                    told(Film.Ended(isWhole && event.recordingStats.numBytesRecorded > 0, event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA))
                } else if (event is VideoRecordEvent.Status && event.recordingStats.recordedDurationNanos > 0) {
                    // Start comes before the first picture is in the file.
                    told(Film.Runs)
                }
            }
        } catch (_: RuntimeException) {
            told(Film.Ended(false))
        }
    }

    override fun stop() {
        recording?.stop()
    }

    /** The panel may have been turned meanwhile. */
    override fun rest() {
        if (!takesTurns && !isTurned) return
        try {
            bind()
        } catch (_: RuntimeException) {
            failed()
        }
    }

    override fun release() {
        isReleased = true
        tilt.disable()
        watched?.removeObserver(watcher)
        recording?.close()
        parts?.provider?.unbindAll()
    }
}
