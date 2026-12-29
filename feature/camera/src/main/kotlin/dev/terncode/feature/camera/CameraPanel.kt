package dev.terncode.feature.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.terncode.design.components.IconButton
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The camera over the composer: a sheet as all others, so back, a pull down and a tap on the thread close it. The camera is
 * asked for only while it is open. [done] is called once, when the camera is already free. [folder]: where it writes.
 *
 * After T3 Code (MIT): apps/mobile/src/features/threads/ComposerCamera.tsx and components/ui/CameraPanel.tsx at 79b50ac5c.
 */
fun Overlays.openCamera(context: Context, folder: File, mostVideoBytes: Long, done: (Shot) -> Unit): SheetState {
    val files = ShotFiles(folder)
    // Set before the sheet has composed anything; it may be closed before that too.
    var shooting: Shooting? = null
    var isOver = false
    lateinit var sheet: SheetState
    fun end(shot: Shot) {
        if (isOver) return
        isOver = true
        sheet.close()
        done(shot)
    }
    sheet = openSheet("Camera", onClosed = { shooting?.close() ?: end(Shot.Closed) }) {
        CameraBody(theme, this, context.applicationContext, files, mostVideoBytes, { shooting = it }, sheet::close, ::end)
    }
    return sheet
}

@Composable
private fun CameraBody(theme: Theme, overlays: Overlays, app: Context, files: ShotFiles, most: Long, made: (Shooting) -> Unit, close: () -> Unit, done: (Shot) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current
    val lens = remember { PhoneLens(app, owner, most) }
    val shooting = remember {
        // Of its own: a file still has to go when the panel has gone.
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val delete: (File) -> Unit = { file -> scope.launch(Dispatchers.IO) { file.delete() } }
        Shooting(lens, scope, files::next, delete, done) { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }.also {
            if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) it.mic = Mic.Allowed
            lens.opened = it::opened
            lens.failed = it::failed
            made(it)
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        shooting.micAnswered(ok)
        overlays.toast(if (ok) "Hold again to record" else "No microphone: videos have no sound")
    }
    SideEffect { shooting.askMic = { ask.launch(Manifest.permission.RECORD_AUDIO) } }
    DisposableEffect(owner) {
        val stops = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && shooting.phase != Phase.AskingMic) shooting.close() }
        owner.lifecycle.addObserver(stops)
        onDispose {
            owner.lifecycle.removeObserver(stops)
            shooting.close()
        }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val turned = LocalConfiguration.current
    LaunchedEffect(size, turned) {
        if (size == IntSize.Zero) return@LaunchedEffect
        // The sheet's first frames have the main thread for themselves.
        withFrameNanos { }
        withFrameNanos { }
        withContext(Dispatchers.IO) { files.ready() }
        lens.open(size, view.display?.rotation ?: 0)
    }
    Column(Modifier.fillMaxWidth().sheetBottom(8.dp)) {
        Box(
            Modifier
                .padding(horizontal = 8.dp)
                .fillMaxWidth()
                .heightIn(min = 240.dp)
                .fillMaxHeight(PART)
                .clip(RoundedCornerShape(Radius.card))
                .background(Color.Black)
                .onSizeChanged { size = it },
        ) {
            // Embedded: it moves and is cut with the sheet, which a surface of its own is not.
            lens.surface?.let { CameraXViewfinder(it, Modifier.fillMaxSize(), implementationMode = ImplementationMode.EMBEDDED) }
            Controls(theme, shooting, lens, close)
        }
    }
}

@Composable
private fun BoxScope.Controls(theme: Theme, shooting: Shooting, lens: PhoneLens, close: () -> Unit) {
    IconButton(theme, Icons.Close, "Close camera", Modifier.align(Alignment.TopEnd).padding(4.dp).shade(), color = Color.White, onClick = close)
    Shutter(shooting, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
    if (lens.canFlip && !shooting.phase.films) {
        IconButton(theme, Icons.Refresh, "Flip camera", Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 32.dp).shade(), color = Color.White) {
            if (shooting.phase == Phase.Ready) {
                shooting.reopens()
                lens.flip()
            }
        }
    }
}

/** A dark disc under a control, readable over any picture. */
private fun Modifier.shade() = drawBehind { drawCircle(SHADE, 20.dp.toPx()) }

/** T3's: a white ring of 80 around a disc of 64, which is red while it films. */
@Composable
private fun Shutter(shooting: Shooting, modifier: Modifier) {
    val now by rememberUpdatedState(shooting)
    val phase = shooting.phase
    val isOn = phase == Phase.Ready || phase == Phase.Pressed || phase.films
    Box(
        modifier
            .size(80.dp)
            .semantics {
                role = Role.Button
                contentDescription = if (phase == Phase.Filming) "Recording video" else "Tap for a photo or hold to record video with sound"
                if (!isOn) disabled()
                onClick(if (phase.films) "Stop recording video" else "Take photo") {
                    if (now.phase.films) now.letGo() else now.shoot()
                    true
                }
                if (phase == Phase.Ready) customActions = listOf(CustomAccessibilityAction("Record video") { now.hold(); true })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    // Every move is taken: the sheet must not follow a finger that films.
                    val finger = awaitFirstDown().also { it.consume() }.id
                    now.press()
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull { it.id == finger } ?: return@awaitEachGesture now.lost()
                        if (!change.pressed) {
                            // One that comes consumed was not lifted but taken away.
                            if (change.isConsumed) now.lost() else now.letGo()
                            change.consume()
                            break
                        }
                        change.consume()
                        val slop = viewConfiguration.touchSlop
                        val at = change.position
                        if (at.x < -slop || at.y < -slop || at.x >= size.width + slop || at.y >= size.height + slop) now.leave()
                    }
                }
            }
            .drawBehind {
                val alpha = if (!isOn) 0.5f else if (phase == Phase.Pressed) 0.7f else 1f
                val ring = 4.dp.toPx()
                drawCircle(SHADE, size.minDimension / 2)
                drawCircle(Color.White, (size.minDimension - ring) / 2, alpha = alpha, style = Stroke(ring))
                drawCircle(if (phase == Phase.Filming) RED else Color.White, 32.dp.toPx(), alpha = alpha)
            },
    )
}

private val SHADE = Color(0x40000000)
private val RED = Color(0xFFEF4444)

/** Of the screen, as T3's panel. */
private const val PART = 0.47f
