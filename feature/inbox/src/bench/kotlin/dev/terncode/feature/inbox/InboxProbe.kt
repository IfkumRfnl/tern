package dev.terncode.feature.inbox

import android.app.Activity
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.KeyEvent
import android.view.Window
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "TC_EVIDENCE"

/**
 * Counts frames and the time from a key to the frame with its results, and says which lazy features were loaded when
 * the first frames were out. Bench build only. The display's own view of late frames comes from a trace, not from here.
 */
internal class InboxProbe(private val activity: Activity, private val loaded: () -> List<String>) :
    Window.OnFrameMetricsAvailableListener {
    private val thread = HandlerThread("inbox-frames")
    private val vsync = LongArray(CAPACITY)
    private val total = LongArray(CAPACITY)
    private val ui = LongArray(CAPACITY)
    private val render = LongArray(CAPACITY)

    @Volatile
    private var n = 0

    private val keyToResults = ArrayList<Long>()
    private val keyToFrame = ArrayList<Long>()
    private var keyAt = 0L

    fun start(atFirst: List<String>) {
        thread.start()
        activity.window.addOnFrameMetricsAvailableListener(this, Handler(thread.looper))
        watchKeys(activity.window)
        ledger("first-frame", atFirst)
        Handler(activity.mainLooper).postDelayed({ ledger("after-start", loaded()) }, 1500)
    }

    private fun ledger(at: String, names: List<String>) = log(
        JSONObject().put("task", "T-0202").put("kind", "ledger").put("at", at).put("loaded", JSONArray(names)),
    )

    /** HyperOS reports each frame twice: the same vsync is counted once. */
    override fun onFrameMetricsAvailable(window: Window, m: FrameMetrics, dropped: Int) {
        val i = n
        if (i == CAPACITY) return
        val v = m.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
        if (i > 0 && vsync[i - 1] == v) return
        vsync[i] = v
        total[i] = m.getMetric(FrameMetrics.TOTAL_DURATION)
        ui[i] = m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + m.getMetric(FrameMetrics.ANIMATION_DURATION) +
            m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + m.getMetric(FrameMetrics.DRAW_DURATION)
        render[i] = m.getMetric(FrameMetrics.SYNC_DURATION) + m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION)
        n = i + 1
    }

    private fun watchKeys(window: Window) {
        val next = window.callback
        window.callback = object : Window.Callback by next {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && event.isPrintingKey) keyAt = event.eventTimeNanos
                return next.dispatchKeyEvent(event)
            }
        }
    }

    /** The results are set; the frame that shows them is the next one. */
    fun found(query: String) {
        val at = keyAt
        if (query.isBlank() || at == 0L) return
        keyAt = 0L
        keyToResults += System.nanoTime() - at
        Choreographer.getInstance().postFrameCallback { keyToFrame += it - at }
    }

    fun report(label: String) {
        val count = n
        n = 0
        val out = JSONObject().put("task", "T-0202").put("kind", "frames").put("label", label).put("frames", count)
        out.put("cpu", spread(LongArray(count) { ui[it] + render[it] }))
        out.put("ui", spread(ui.copyOf(count)))
        out.put("total", spread(total.copyOf(count)))
        out.put("keyToResults", spread(keyToResults.toLongArray()))
        out.put("keyToVsync", spread(keyToFrame.toLongArray()))
        keyToResults.clear()
        keyToFrame.clear()
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        out.put("pssMb", info.totalPss / 1024).put("loaded", JSONArray(loaded()))
        log(out)
    }

    private fun spread(v: LongArray): JSONObject {
        v.sort()
        fun at(q: Double) = if (v.isEmpty()) 0.0 else v[((v.size - 1) * q).toInt()] / 10_000 / 100.0
        return JSONObject().put("n", v.size).put("p50", at(0.5)).put("p95", at(0.95)).put("p99", at(0.99)).put("max", at(1.0))
    }

    private fun log(line: JSONObject) {
        Log.i(TAG, line.toString())
    }

    private companion object {
        const val CAPACITY = 20_000
    }
}

private val KeyEvent.eventTimeNanos: Long get() = eventTime * 1_000_000
