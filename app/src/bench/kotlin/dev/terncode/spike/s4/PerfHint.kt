package dev.terncode.spike.s4

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.util.Log
import java.io.File

/** A performance hint session over the UI and render threads (API 31). Null where the phone does not support it. */
internal class PerfHint private constructor(private val session: PerformanceHintManager.Session) {
    fun report(ns: Long) {
        if (Build.VERSION.SDK_INT >= 31 && ns > 0) session.reportActualWorkDuration(ns)
    }

    companion object {
        fun open(context: Context, targetUs: Int): PerfHint? {
            if (Build.VERSION.SDK_INT < 31) return null
            val manager = context.getSystemService(PerformanceHintManager::class.java) ?: return null
            val tids = intArrayOf(Process.myTid()) + renderThreads()
            val session = manager.createHintSession(tids, targetUs * 1000L)
            Log.i(EVIDENCE, "{\"spike\":\"S4\",\"kind\":\"hint\",\"preferredNs\":${manager.preferredUpdateRateNanos}," +
                "\"threads\":${tids.size},\"session\":${session != null}}")
            return session?.let { PerfHint(it) }
        }

        private fun renderThreads(): IntArray = File("/proc/self/task").listFiles().orEmpty()
            .filter { runCatching { File(it, "comm").readText().trim() }.getOrNull() == "RenderThread" }
            .map { it.name.toInt() }.toIntArray()
    }
}
