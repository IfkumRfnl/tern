package dev.terncode.feature.composer.request

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import dev.terncode.feature.composer.model.GuardClock
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The 250 ms of a request, for the screen: [open] is what the buttons look like, [tap] decides by the time the finger
 * came down. Appearing and every move of the card start it again.
 */
@Stable
internal class Guard(private val clock: GuardClock = GuardClock(), private val now: () -> Long = SystemClock::uptimeMillis) {
    var open by mutableStateOf(false)
        private set
    var round by mutableIntStateOf(0)
        private set
    private var place = Float.NaN

    /** When the finger that is down landed. Null for a click without one (a key, a screen reader). */
    var downAt: Long? = null

    fun restart() {
        clock.close()
        open = false
        round++
    }

    /** [bottom] of the card in the window. */
    fun placed(bottom: Float) {
        val moved = !place.isNaN() && abs(bottom - place) > MOVE_PX
        if (place.isNaN() || moved) place = bottom
        if (moved) restart()
    }

    suspend fun run() {
        // Counted from the frame that shows it, not from the composition before.
        withFrameNanos { }
        clock.appeared(now())
        while (true) {
            val left = clock.remaining(now()) ?: return
            if (left == 0L) break
            delay(left)
        }
        open = true
    }

    fun tap(action: () -> Unit) {
        if (clock.accepts(downAt ?: now())) action()
    }

    private companion object {
        const val MOVE_PX = 2f
    }
}

/** A new guard for every [key]; a new [step] starts the same one again. */
@Composable
internal fun rememberGuard(key: Any, step: Any = Unit): Guard {
    val guard = remember(key) { Guard() }
    val seen = remember(key) { arrayOf(step) }
    if (seen[0] != step) {
        seen[0] = step
        guard.restart()
    }
    LaunchedEffect(guard, guard.round) { guard.run() }
    return guard
}

/** On the card: watches where it stands and when fingers land on it. Consumes nothing. */
internal fun Modifier.guarded(guard: Guard): Modifier = onGloballyPositioned {
    guard.placed(it.positionInRoot().y + it.size.height)
}.pointerInput(guard) {
    awaitPointerEventScope {
        while (true) {
            val first = awaitPointerEvent(PointerEventPass.Initial)
            first.changes.firstOrNull { it.changedToDownIgnoreConsumed() }?.let { guard.downAt = it.uptimeMillis }
            val last = awaitPointerEvent(PointerEventPass.Final)
            if (last.changes.none { it.pressed }) guard.downAt = null
        }
    }
}
