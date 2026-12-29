package dev.terncode.spike.s4

import androidx.compose.foundation.MutatePriority
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.exp

private const val SECOND = 1_000_000_000L
/** A thumb flicks again before the list stops. */
private const val FLICK_MS = 600L
private const val SETTLE_MS = 800L
/** Per second; after one flick interval 40% of the speed is left. */
private const val DECAY = 1.5f

/**
 * Runs warm-up and passes, in that order, with a quiet gap between them, and reports each one. Warm-up frames are
 * never part of a result: passes are cut out by time, after everything has been recorded.
 */
internal class Driver(private val args: SpikeArgs, private val recorder: FrameRecorder, private val report: Report) {
    val go = CompletableDeferred<Unit>()

    suspend fun drive(s: SceneHandle) {
        s.window?.fill(0)
        repeat(3) { withFrameNanos { } }
        delay(1500)
        report.ready(s, recorder)
        if (args.drive == "none") return
        if (args.hold) go.await()
        val start = System.nanoTime()
        if (args.warmup > 0) warmup(s)
        val passes = ArrayList<LongRange>()
        for (p in 1..args.passes) {
            prepare(s, p)
            val gc = GcSample()
            val from = System.nanoTime()
            s.env.syncBuilds = 0
            s.env.unrecorded = 0
            measured(s)
            val to = System.nanoTime()
            gc.stop()
            delay(SETTLE_MS) // the last frame reports arrive late
            passes += from until to
            report.pass(p, s, recorder, from until to, gc)
        }
        report.summary(s, recorder, passes, start)
    }

    private suspend fun warmup(s: SceneHandle) {
        if (s.stream != null) {
            val bytes = (args.bytes.toLong() * args.warmup / args.seconds).toInt().coerceAtMost(args.bytes)
            s.stream.run(bytes, args.warmup.toFloat(), args.hz, record = false)
        } else if (args.drive == "self") {
            s.list.scrollToItem(s.items / 2)
            flingFor(s, args.warmup * SECOND)
        } else {
            delay(args.warmup * 1000L)
        }
    }

    /** Each pass starts on content that has not been on screen yet, where the scene is long enough for that. */
    private suspend fun prepare(s: SceneHandle, pass: Int) {
        if (s.stream != null) {
            s.stream.reset()
            delay(SETTLE_MS)
            s.cells?.clear()
        } else if (args.drive == "self") {
            // Warm-up used the second half; passes share the first half.
            val at = if (args.scene == "code") 0 else s.items / 2 * (pass - 1) / args.passes.coerceAtLeast(1)
            s.window?.fill(at)
            s.list.scrollToItem(at)
        } // else: swipes from outside are in progress, a jump would fight them
        Runtime.getRuntime().gc()
        delay(SETTLE_MS)
    }

    private suspend fun measured(s: SceneHandle) {
        when {
            s.stream != null -> {
                s.stream.run(args.bytes, args.seconds.toFloat(), args.hz, record = true)
                delay(100)
            }
            args.drive == "self" -> flingFor(s, args.seconds * SECOND)
            else -> delay(args.seconds * 1000L)
        }
    }

    /**
     * Repeated flicks in one direction, turning round only at the ends of the list. Drawn by hand instead of by
     * [SceneHandle.fling], because starting a fling spends one vsync without moving and would count as missed.
     */
    private suspend fun flingFor(s: SceneHandle, ns: Long) {
        val v0 = args.velocity * s.env.dims.dp(1000f) / 1000f
        s.list.scroll(MutatePriority.UserInput) {
            var last = withFrameNanos { it }
            val end = last + ns
            var flick = last
            var v = v0
            while (last < end) {
                val now = withFrameNanos { it }
                val dt = (now - last) / 1e9f
                last = now
                if (now - flick > FLICK_MS * 1_000_000) {
                    flick = now
                    v = if (v < 0) -v0 else v0
                }
                val want = v * dt
                val got = scrollBy(want)
                v = if (abs(got) < abs(want) - 1f) -v else v * exp(-DECAY * dt)
            }
        }
    }
}
