package dev.terncode.feature.composer.lab

import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.FrameMetrics
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import org.json.JSONArray
import org.json.JSONObject

/**
 * What follows each tap and each key: how long until the frame that answers it, what that frame and the next ones cost,
 * and which refreshes after it got no frame. Arrays are allocated up front, sums are done in [report]. Bench only; what
 * the display made of it comes from a trace.
 */
internal class TapProbe(private val window: Window) : Window.OnFrameMetricsAvailableListener {
    private class Mark(val what: String, val at: Long)

    private val thread = HandlerThread("composer-frames")
    private val vsync = LongArray(CAPACITY)
    private val ui = LongArray(CAPACITY)
    private val render = LongArray(CAPACITY)
    private val total = LongArray(CAPACITY)
    private val marks = ArrayList<Mark>()
    private var downY = 0f
    private var downX = 0f
    private var moved = false

    @Volatile
    private var n = 0

    fun start() {
        thread.start()
        window.addOnFrameMetricsAvailableListener(this, Handler(thread.looper))
    }

    fun stop() {
        window.removeOnFrameMetricsAvailableListener(this)
        thread.quitSafely()
    }

    /** HyperOS reports each frame twice (docs/spikes/S4.md): the slower report is kept. */
    override fun onFrameMetricsAvailable(w: Window, m: FrameMetrics, dropped: Int) {
        val v = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        var i = n
        val again = i > 0 && vsync[i - 1] == v
        if (again && m.getMetric(FrameMetrics.TOTAL_DURATION) <= total[i - 1]) return
        if (again) i-- else if (i == CAPACITY) return
        vsync[i] = v
        total[i] = m.getMetric(FrameMetrics.TOTAL_DURATION)
        ui[i] = m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + m.getMetric(FrameMetrics.ANIMATION_DURATION) +
            m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + m.getMetric(FrameMetrics.DRAW_DURATION)
        render[i] = m.getMetric(FrameMetrics.SYNC_DURATION) + m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) +
            m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)
        if (!again) n = i + 1
    }

    fun touch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                moved = false
            }
            MotionEvent.ACTION_MOVE -> moved = moved || Math.abs(e.y - downY) + Math.abs(e.x - downX) > SLOP
            MotionEvent.ACTION_UP -> if (!moved) marks += Mark("tap ${e.x.toInt()},${e.y.toInt()}", nanos(e))
        }
    }

    fun key(e: KeyEvent) {
        if (e.action == KeyEvent.ACTION_DOWN) marks += Mark("key", e.eventTime * MS)
    }

    private fun nanos(e: MotionEvent) = if (Build.VERSION.SDK_INT >= 34) e.eventTimeNanos else e.eventTime * MS

    /** One line with every mark since the last report. */
    fun report(label: String) {
        val count = n
        val list = JSONArray()
        for (m in marks) list.put(after(m, count))
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        Log.i(
            "TC_EVIDENCE",
            JSONObject().put("task", "T-0401").put("kind", "taps").put("label", label).put("frames", count).put("pssMb", info.totalPss / 1024)
                .put("marks", list).toString(),
        )
        marks.clear()
        n = 0
    }

    /** The frame that answers is the first whose vsync comes after the event: both are on the same clock. */
    private fun after(m: Mark, count: Int): JSONObject {
        val o = JSONObject().put("what", m.what)
        val first = (0 until count).firstOrNull { vsync[it] > m.at } ?: return o
        val end = (first until count).lastOrNull { vsync[it] < m.at + WINDOW } ?: first
        o.put("toVsync", ms(vsync[first] - m.at)).put("toDone", ms(vsync[first] + total[first] - m.at))
        o.put("ui", JSONArray((first..minOf(first + 2, end)).map { ms(ui[it]) }))
        o.put("cpu", JSONArray((first..minOf(first + 2, end)).map { ms(ui[it] + render[it]) }))
        o.put("maxCpu", ms((first..end).maxOf { ui[it] + render[it] })).put("frames", end - first + 1)
        var missed = 0L
        for (i in first + 1..end) {
            val gap = vsync[i] - vsync[i - 1]
            if (gap < PAUSE) missed += (gap + PERIOD / 2) / PERIOD - 1
        }
        return o.put("missed", missed)
    }

    private fun ms(ns: Long) = Math.round(ns / 10_000.0) / 100.0

    private companion object {
        const val CAPACITY = 30_000
        const val SLOP = 24f
        const val MS = 1_000_000L
        const val WINDOW = 400 * MS
        const val PAUSE = 50 * MS
        const val PERIOD = 8_410_000L
    }
}
