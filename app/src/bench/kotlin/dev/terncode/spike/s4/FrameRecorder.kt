package dev.terncode.spike.s4

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.FrameMetrics
import android.view.Window
import org.json.JSONObject

/**
 * Copies the numbers of every frame into arrays allocated up front. Nothing is allocated, boxed, formatted or logged
 * per frame; filtering by time window and sorting happen after the run.
 */
internal class FrameRecorder(private val window: Window) : Window.OnFrameMetricsAvailableListener {
    private val thread = HandlerThread("s4-frames", Process.THREAD_PRIORITY_DEFAULT)
    private val vsync = LongArray(CAPACITY)
    private val total = LongArray(CAPACITY)
    private val ui = LongArray(CAPACITY)
    private val render = LongArray(CAPACITY)
    private val gpu = LongArray(CAPACITY)
    private val deadline = LongArray(CAPACITY)
    /** From the intended vsync to the start of work on the UI thread. */
    private val wait = LongArray(CAPACITY)
    @Volatile var hint: PerfHint? = null
    private val modern = Build.VERSION.SDK_INT >= 31
    @Volatile private var n = 0
    /** Reports the system threw away because this thread was late. Must be 0 for a run to count. */
    @Volatile var dropped = 0
        private set
    @Volatile var duplicates = 0
        private set
    @Volatile var overflow = false
        private set

    fun start() {
        thread.start()
        window.addOnFrameMetricsAvailableListener(this, Handler(thread.looper))
    }

    fun stop() {
        window.removeOnFrameMetricsAvailableListener(this)
        thread.quitSafely()
    }

    override fun onFrameMetricsAvailable(w: Window, m: FrameMetrics, dropCount: Int) {
        dropped += dropCount
        val i = n
        if (i == CAPACITY) {
            overflow = true
            return
        }
        // HyperOS reports every frame twice (same vsync). Keep one report per vsync, the slower one.
        val v = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        if (i > 0 && v == vsync[i - 1]) {
            duplicates++
            if (m.getMetric(FrameMetrics.TOTAL_DURATION) > total[i - 1]) write(i - 1, m)
            return
        }
        vsync[i] = v
        write(i, m)
        hint?.report(ui[i] + render[i])
        n = i + 1
    }

    private fun write(i: Int, m: FrameMetrics) {
        total[i] = m.getMetric(FrameMetrics.TOTAL_DURATION)
        wait[i] = m.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION)
        ui[i] = m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + m.getMetric(FrameMetrics.ANIMATION_DURATION) +
            m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + m.getMetric(FrameMetrics.DRAW_DURATION)
        render[i] = m.getMetric(FrameMetrics.SYNC_DURATION) + m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) +
            m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)
        if (modern) {
            gpu[i] = m.getMetric(FrameMetrics.GPU_DURATION)
            deadline[i] = m.getMetric(FrameMetrics.DEADLINE)
        }
    }

    /** Frames whose intended vsync lies in [from, to). [continuous] runs also count vsyncs that got no frame. */
    fun stats(from: Long, to: Long, continuous: Boolean, vararg more: LongRange): FrameStats {
        val pick = IntArray(n)
        var k = 0
        for (i in 0 until n) {
            val v = vsync[i]
            if ((v in from until to) || more.any { v in it }) pick[k++] = i
        }
        fun take(a: LongArray) = LongArray(k) { a[pick[it]] }
        val late = if (modern) (0 until k).count { deadline[pick[it]] > 0 && total[pick[it]] > deadline[pick[it]] } else -1
        val cpu = LongArray(k) { ui[pick[it]] + render[pick[it]] }
        // The stages overlap between frames, so the slowest one alone limits the frame rate.
        val stage = LongArray(k) { pick[it].let { i -> maxOf(ui[i], render[i], gpu[i]) } }
        return FrameStats(
            take(vsync), take(total), cpu, take(ui), take(render), take(gpu), late, continuous,
            stage, take(wait), take(deadline),
        )
    }

    private companion object {
        /** More than six minutes at 120 Hz. */
        const val CAPACITY = 48_000
    }
}

/** All times in nanoseconds until [json]. Arrays other than [vsync] are sorted in place. */
internal class FrameStats(
    private val vsync: LongArray,
    private val total: LongArray,
    private val cpu: LongArray,
    private val ui: LongArray,
    private val render: LongArray,
    private val gpu: LongArray,
    private val late: Int,
    private val continuous: Boolean,
    private val stage: LongArray,
    private val wait: LongArray,
    private val deadline: LongArray,
) {
    val frames get() = total.size

    init {
        for (a in arrayOf(total, cpu, ui, render, gpu, stage, wait, deadline)) a.sort()
        vsync.sort()
    }

    fun json(): JSONObject {
        val o = JSONObject()
        o.put("frames", frames)
        if (frames == 0) return o
        o.put("total", percentiles(total))
        o.put("cpu", percentiles(cpu))
        o.put("ui", percentiles(ui))
        o.put("render", percentiles(render))
        if (gpu.last() > 0) o.put("gpu", percentiles(gpu))
        o.put("stage", percentiles(stage))
        o.put("wait", percentiles(wait))
        if (deadline.last() > 0) o.put("deadline", percentiles(deadline))
        o.put("over833Pct", share(total, BUDGET))
        o.put("over1667Pct", share(total, 2 * BUDGET))
        o.put("overWindowPct", share(total, WINDOW))
        o.put("stageOver833Pct", share(stage, BUDGET))
        o.put("frozen", total.count { it > FROZEN })
        o.put("cpuOver833Pct", share(cpu, BUDGET))
        o.put("cpuOver1667Pct", share(cpu, 2 * BUDGET))
        if (late >= 0) o.put("overDeadlinePct", round2(late * 100.0 / frames))
        if (continuous) cadence(o)
        return o
    }

    /** Vsyncs without a frame, from the gaps between frames. Gaps over 100 ms are pauses, not jank. */
    private fun cadence(o: JSONObject) {
        if (frames < 3) return
        val gaps = LongArray(frames - 1) { vsync[it + 1] - vsync[it] }
        gaps.sort()
        val period = gaps[gaps.size / 2].coerceAtLeast(1)
        var missed = 0L
        var counted = 0
        for (g in gaps) {
            if (g > PAUSE) break
            missed += (g + period / 2) / period - 1
            counted++
        }
        o.put("vsyncPeriodMs", ms(period))
        o.put("missedVsync", missed)
        o.put("missedVsyncPct", round2(missed * 100.0 / (missed + counted).coerceAtLeast(1)))
    }

    private fun share(a: LongArray, limit: Long) = round2(a.count { it > limit } * 100.0 / a.size)

    companion object {
        const val BUDGET = 8_333_333L
        /** What the system gives a frame on this phone at 120 Hz, from intended vsync to ready for the display. */
        private const val WINDOW = 20_000_000L
        private const val FROZEN = 700_000_000L
        private const val PAUSE = 100_000_000L

        /** [sorted] ascending, nearest-rank. */
        fun percentiles(sorted: LongArray): JSONObject {
            val o = JSONObject()
            if (sorted.isEmpty()) return o
            for (p in intArrayOf(50, 90, 95, 99)) o.put("p$p", ms(rank(sorted, p)))
            return o.put("max", ms(sorted.last()))
        }

        private fun rank(a: LongArray, p: Int) = a[((a.size * p + 99) / 100 - 1).coerceIn(0, a.size - 1)]

        fun ms(ns: Long) = Math.round(ns / 10_000.0) / 100.0

        fun round2(v: Double) = Math.round(v * 100) / 100.0
    }
}
