package dev.terncode.design.overlay

import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One frame at 120 Hz: what a motion has already done in the first frame it is seen. */
internal const val LEAD_NS = 8_333_333L

/**
 * Calls a step once per frame with the time since the start, beginning one frame in. Compose's `animate` spends its
 * first frame at the start value, which costs a frame of latency on every tap. A new run replaces the old one.
 */
internal class Runner(private val scope: CoroutineScope) {
    private var job: Job? = null
    val still: Boolean get() = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f

    /** [step] returns false when there is nothing left to do. */
    fun run(step: (elapsedNs: Long) -> Boolean) {
        job?.cancel()
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var t0 = 0L
            var more = true
            while (more) {
                withFrameNanos { now ->
                    if (t0 == 0L) t0 = now - LEAD_NS
                    more = step(now - t0)
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

/** A value between 0 and 1 for fades, read in draw or layer blocks only. */
@Stable
internal class Fade(scope: CoroutineScope, initial: Float = 0f) {
    private val runner = Runner(scope)
    var value by mutableFloatStateOf(initial)
        private set

    fun to(target: Float, ms: Int, easing: Easing, done: () -> Unit = {}) {
        if (runner.still) {
            runner.stop()
            value = target
            done()
            return
        }
        val from = value
        fun at(ns: Long): Float {
            val t = (ns / (ms * 1e6f)).coerceIn(0f, 1f)
            return if (t >= 1f) target else from + (target - from) * easing.transform(t)
        }
        value = at(LEAD_NS)
        runner.run { ns ->
            value = at(ns)
            (value != target).also { if (!it) done() }
        }
    }

    fun stop() = runner.stop()
}
