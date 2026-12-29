package dev.terncode.design.gallery

import android.os.Build
import android.util.Log
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject

internal const val EVIDENCE = "TC_EVIDENCE"

internal fun evidence(o: JSONObject) {
    Log.i(EVIDENCE, o.put("task", "T-0201").toString())
}

/**
 * Follows taps that open a sheet and drags of a sheet. Times only; the sums are done in [report]. A drag is a touch
 * sequence that moved by more than 20 px.
 */
internal class Probe(private val frames: FrameLog) {
    private class Open(val name: String, val up: Long, val clicked: Long, var drawn: Long = 0, var composed: Long = 0)

    private val opens = ArrayList<Open>()
    private val drags = ArrayList<LongRange>()
    private val settles = ArrayList<LongRange>()
    private var upAt = 0L
    private var downAt = 0L
    private var downY = 0f
    private var moved = false

    fun touch(e: MotionEvent) {
        val at = if (Build.VERSION.SDK_INT >= 34) e.eventTimeNanos else e.eventTime * 1_000_000
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downAt = at
                downY = e.y
                moved = false
            }
            MotionEvent.ACTION_MOVE -> moved = moved || Math.abs(e.y - downY) > 20
            MotionEvent.ACTION_UP -> {
                upAt = at
                if (moved) {
                    drags += downAt..at
                    settles += at..at + 450_000_000
                }
            }
        }
    }

    fun clicked(name: String) {
        opens += Open(name, upAt, System.nanoTime())
    }

    fun composed() {
        opens.lastOrNull()?.let { if (it.composed == 0L) it.composed = System.nanoTime() }
    }

    /** From the draw block of the sheet's content. */
    fun drawn() {
        opens.lastOrNull()?.let { if (it.drawn == 0L) it.drawn = System.nanoTime() }
    }

    fun report(label: String) {
        val list = JSONArray()
        val late = LongArray(opens.size)
        val ui = LongArray(opens.size)
        val fromClick = LongArray(opens.size)
        val starts = ArrayList<Long>()
        val cpu = LongArray(opens.size)
        opens.forEachIndexed { k, o ->
            // By its composition, which is at the start of the frame. A draw can be so late that the next vsync has passed.
            val f = frames.frameAt(o.composed)
            if (f < 0) return@forEachIndexed
            val first = frames.one(f)
            late[k] = frames.vsyncOf(f) - o.up
            cpu[k] = (first.getDouble("cpu") * 1e6).toLong()
            ui[k] = (first.getDouble("ui") * 1e6).toLong()
            fromClick[k] = frames.vsyncOf(f) - o.clicked
            starts += frames.vsyncOf(f)
            list.put(
                JSONObject().put("name", o.name).put("upToFrameMs", FrameLog.ms(late[k]))
                    .put("upToClickMs", FrameLog.ms(o.clicked - o.up)).put("firstFrame", first)
                    .put("upToDrawnMs", FrameLog.ms(o.drawn - o.up)),
            )
        }
        // From the first frame of the sheet, so a frame missed right after it counts.
        val motions = starts.map { it..it + 350_000_000 }
        evidence(
            JSONObject().put("kind", "sheet").put("label", label).put("opens", opens.size)
                .put("upToFirstFrameVsync", FrameLog.percentiles(late)).put("clickToFirstFrameVsync", FrameLog.percentiles(fromClick))
                .put("firstFrameCpu", FrameLog.percentiles(cpu)).put("firstFrameUi", FrameLog.percentiles(ui))
                .put("opening", frames.stats(motions)).put("drags", drags.size).put("dragging", frames.stats(drags))
                .put("settling", frames.stats(settles)),
        )
        for (i in 0 until list.length()) evidence(JSONObject().put("kind", "sheet-open").put("label", label).put("n", i).put("open", list[i]))
        opens.clear()
        drags.clear()
        settles.clear()
    }
}
