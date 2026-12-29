package dev.terncode.feature.thread.text

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PerformanceHintManager
import android.os.Process
import android.view.FrameMetrics
import android.view.Window
import androidx.annotation.RequiresApi
import java.io.File

/**
 * Tells the system that frames with a deadline are being made, while a visible message is being written (docs/decisions/005:
 * without it the processor is clocked so low that streaming misses its budget). Open only as long as updates keep coming.
 * Below API 31, and where the phone does not offer it, nothing happens: streaming works, with a thinner margin. Main thread.
 */
internal class StreamHint(private val context: Context) {
    private var session: Any? = null
    private val end = Runnable { close() }
    private val main = TextThread.main
    val isOpen: Boolean get() = session != null

    /** A visible message has been drawn anew. */
    fun updated() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (session == null) session = open()
        main.removeCallbacks(end)
        main.postDelayed(end, QUIET_MS)
    }

    fun close() {
        main.removeCallbacks(end)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) (session as? Session)?.close()
        session = null
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun open(): Session? {
        val window = activity(context)?.window ?: return null
        val manager = context.getSystemService(PerformanceHintManager::class.java) ?: return null
        val threads = intArrayOf(Process.myTid()) + renderThreads()
        return manager.createHintSession(threads, TARGET_NS)?.let { Session(it, window) }
    }

    private fun renderThreads(): IntArray = File("/proc/self/task").listFiles().orEmpty()
        .filter { runCatching { File(it, "comm").readText().trim() }.getOrNull() == "RenderThread" }
        .mapNotNull { it.name.toIntOrNull() }.toIntArray()

    private tailrec fun activity(c: Context): Activity? = when (c) {
        is Activity -> c
        is ContextWrapper -> activity(c.baseContext)
        else -> null
    }

    /** Reports what each frame took, from a thread of its own that lives as long as the session. */
    @RequiresApi(Build.VERSION_CODES.S)
    private class Session(private val hint: PerformanceHintManager.Session, private val window: Window) : Window.OnFrameMetricsAvailableListener {
        private val thread = HandlerThread("tern-hint").apply { start() }

        init {
            window.addOnFrameMetricsAvailableListener(this, Handler(thread.looper))
        }

        override fun onFrameMetricsAvailable(window: Window, m: FrameMetrics, dropped: Int) {
            var ns = 0L
            for (stage in STAGES) ns += m.getMetric(stage)
            if (ns > 0) hint.reportActualWorkDuration(ns)
        }

        fun close() {
            window.removeOnFrameMetricsAvailableListener(this)
            // After the last report.
            Handler(thread.looper).post {
                hint.close()
                thread.quitSafely()
            }
        }
    }

    private companion object {
        /** S4: 2 ms; less brings nothing more. */
        const val TARGET_NS = 2_000_000L

        /** Updates come every 50 ms. */
        const val QUIET_MS = 400L
        val STAGES = intArrayOf(
            FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION, FrameMetrics.LAYOUT_MEASURE_DURATION,
            FrameMetrics.DRAW_DURATION, FrameMetrics.SYNC_DURATION, FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION,
        )
    }
}
