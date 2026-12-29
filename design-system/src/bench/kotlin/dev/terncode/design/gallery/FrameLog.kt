package dev.terncode.design.gallery

import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import org.json.JSONObject

/** Numbers of every frame in arrays allocated up front; sorted and printed only after a run. */
internal class FrameLog(private val window: Window) : Window.OnFrameMetricsAvailableListener {
    private val thread = HandlerThread("gallery-frames")
    private val vsync = LongArray(CAPACITY)
    private val total = LongArray(CAPACITY)
    private val ui = LongArray(CAPACITY)
    private val render = LongArray(CAPACITY)
    private val gpu = LongArray(CAPACITY)

    @Volatile
    private var n = 0

    @Volatile
    private var dropped = 0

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
        val v = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        val i = n
        // HyperOS reports every frame twice (docs/spikes/S4.md). Keep the slower report.
        if (i > 0 && v == vsync[i - 1]) {
            if (m.getMetric(FrameMetrics.TOTAL_DURATION) > total[i - 1]) write(i - 1, m)
            return
        }
        if (i == CAPACITY) return
        vsync[i] = v
        write(i, m)
        n = i + 1
    }

    private fun write(i: Int, m: FrameMetrics) {
        total[i] = m.getMetric(FrameMetrics.TOTAL_DURATION)
        ui[i] = m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + m.getMetric(FrameMetrics.ANIMATION_DURATION) +
            m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + m.getMetric(FrameMetrics.DRAW_DURATION)
        render[i] = m.getMetric(FrameMetrics.SYNC_DURATION) + m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) +
            m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)
        gpu[i] = m.getMetric(FrameMetrics.GPU_DURATION)
    }

    /** The frame that was being made at [time], which is a `System.nanoTime` taken inside it. */
    fun frameAt(time: Long): Int = (0 until n).lastOrNull { vsync[it] <= time } ?: -1

    fun vsyncOf(i: Int) = vsync[i]

    fun one(i: Int): JSONObject = JSONObject().put("ui", ms(ui[i])).put("render", ms(render[i])).put("gpu", ms(gpu[i]))
        .put("cpu", ms(ui[i] + render[i])).put("total", ms(total[i]))

    /** Frames with a vsync in any of [ranges]; gaps over 50 ms between two frames are pauses, not misses. */
    fun stats(ranges: List<LongRange>): JSONObject {
        val pick = (0 until n).filter { i -> ranges.any { vsync[i] in it } }
        val o = JSONObject().put("frames", pick.size).put("droppedReports", dropped)
        if (pick.isEmpty()) return o
        val cpu = LongArray(pick.size) { ui[pick[it]] + render[pick[it]] }
        o.put("ui", percentiles(ui, pick)).put("render", percentiles(render, pick)).put("gpu", percentiles(gpu, pick))
        o.put("cpu", percentiles(cpu)).put("total", percentiles(total, pick))
        o.put("cpuOver833Pct", cpu.count { it > BUDGET } * 100.0 / cpu.size)
        o.put("totalOver20Pct", pick.count { total[it] > WINDOW } * 100.0 / pick.size)
        return cadence(o, pick)
    }

    private fun cadence(o: JSONObject, pick: List<Int>): JSONObject {
        var missed = 0L
        var counted = 0L
        for (k in 1 until pick.size) {
            val gap = vsync[pick[k]] - vsync[pick[k - 1]]
            if (gap > PAUSE) continue
            missed += (gap + PERIOD / 2) / PERIOD - 1
            counted++
        }
        return o.put("missedVsync", missed).put("missedPct", if (counted == 0L) 0.0 else missed * 100.0 / (missed + counted))
    }

    private fun percentiles(a: LongArray, pick: List<Int>) = percentiles(LongArray(pick.size) { a[pick[it]] })

    companion object {
        private const val CAPACITY = 30_000
        private const val BUDGET = 8_333_333L
        private const val WINDOW = 20_000_000L
        private const val PAUSE = 50_000_000L
        private const val PERIOD = 8_410_000L

        fun percentiles(a: LongArray): JSONObject {
            a.sort()
            val o = JSONObject()
            if (a.isEmpty()) return o
            for (p in intArrayOf(50, 90, 95, 99)) o.put("p$p", ms(a[((a.size * p + 99) / 100 - 1).coerceIn(0, a.size - 1)]))
            return o.put("max", ms(a.last()))
        }

        fun ms(ns: Long) = Math.round(ns / 10_000.0) / 100.0
    }
}
