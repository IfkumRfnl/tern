package dev.terncode.feature.thread.lab

import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.Window
import dev.terncode.feature.thread.ThreadModel
import org.json.JSONObject

private const val TAG = "TC_EVIDENCE"

/**
 * Counts what the traces do not say: opening times, frames made on the main thread that should have been recorded, memory.
 * Late and missing frames come from a trace (docs/decisions/005), not from here. One line of JSON per report.
 */
internal class Probe(private val window: Window) : Window.OnFrameMetricsAvailableListener {
    private val thread = HandlerThread("thread-frames")
    private val vsync = LongArray(CAPACITY)
    private val cpu = LongArray(CAPACITY)
    private val total = LongArray(CAPACITY)

    @Volatile
    private var n = 0

    @Volatile
    private var lost = 0

    private var madeBefore = 0
    private var unrecordedBefore = 0

    /** What was missed since the last report: kind of block, how far from the end, whether it is new or drawn again. */
    private val misses = HashMap<String, Int>()

    fun start() {
        thread.start()
        window.addOnFrameMetricsAvailableListener(this, Handler(thread.looper))
    }

    fun stop() {
        window.removeOnFrameMetricsAvailableListener(this)
        thread.quitSafely()
    }

    /** HyperOS reports each frame twice: the same vsync is counted once. */
    override fun onFrameMetricsAvailable(window: Window, m: FrameMetrics, dropped: Int) {
        lost += dropped
        val i = n
        if (i == CAPACITY) return
        val v = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        if (i > 0 && vsync[i - 1] == v) return
        vsync[i] = v
        var ns = 0L
        for (stage in STAGES) ns += m.getMetric(stage)
        cpu[i] = ns
        total[i] = m.getMetric(FrameMetrics.TOTAL_DURATION)
        n = i + 1
    }

    /** From [since] (uptime) to the frame after the one that drew what was just given to the screen. */
    fun shown(what: String, thread: String, since: Long, entries: Int) {
        Choreographer.getInstance().postFrameCallback {
            Choreographer.getInstance().postFrameCallback {
                log(JSONObject().put("kind", "open").put("what", what).put("thread", thread).put("entries", entries).put("ms", SystemClock.uptimeMillis() - since))
            }
        }
    }

    /** Main thread, as soon as there is a model. Its counts begin with it. */
    fun watch(model: ThreadModel) {
        madeBefore = 0
        unrecordedBefore = 0
        misses.clear()
        model.renderer.onMiss = { block, isMade ->
            val at = model.indexOf(block.key)
            val place = when {
                at < 0 -> "gone"
                model.size - at <= NEAR_END -> "end"
                at < NEAR_END -> "start"
                else -> "middle"
            }
            misses.merge("${if (isMade) "made" else "unrecorded"} ${block.javaClass.simpleName} $place", 1, Int::plus)
        }
    }

    fun report(label: String, model: ThreadModel) {
        val count = n
        n = 0
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        val r = model.renderer
        log(
            JSONObject().put("kind", "frames").put("label", label).put("frames", count).put("reportsLost", lost)
                .put("cpu", spread(cpu.copyOf(count))).put("total", spread(total.copyOf(count)))
                .put("madeOnMain", r.made - madeBefore).put("unrecorded", r.unrecorded - unrecordedBefore)
                .put("misses", JSONObject(misses as Map<*, *>)).put("heldBlocks", r.held()).put("items", model.size)
                .put("pssMb", info.totalPss / 1024).put("javaMb", info.dalvikPss / 1024).put("nativeMb", info.nativePss / 1024)
                .put("graphicsMb", (info.getMemoryStat("summary.graphics")?.toIntOrNull() ?: 0) / 1024),
        )
        lost = 0
        madeBefore = r.made
        unrecordedBefore = r.unrecorded
        misses.clear()
    }

    private fun spread(v: LongArray): JSONObject {
        v.sort()
        fun at(q: Int) = if (v.isEmpty()) 0.0 else v[((v.size * q + 99) / 100 - 1).coerceIn(0, v.size - 1)] / 10_000 / 100.0
        return JSONObject().put("p50", at(50)).put("p95", at(95)).put("p99", at(99)).put("max", at(100))
    }

    private fun log(line: JSONObject) {
        Log.i(TAG, line.put("task", "T-0302").toString())
    }

    private companion object {
        const val CAPACITY = 40_000
        const val NEAR_END = 6
        val STAGES = intArrayOf(
            FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION, FrameMetrics.LAYOUT_MEASURE_DURATION,
            FrameMetrics.DRAW_DURATION, FrameMetrics.SYNC_DURATION, FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION,
        )
    }
}
