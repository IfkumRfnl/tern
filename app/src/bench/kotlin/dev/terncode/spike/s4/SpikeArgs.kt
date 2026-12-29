package dev.terncode.spike.s4

import android.content.Intent

/** Intent extras. Everything has a default, so `am start -n <component>` alone already measures something. */
internal class SpikeArgs(i: Intent) {
    /** timeline, stream or code. */
    val scene: String = i.getStringExtra("scene") ?: "timeline"
    val variant: String = i.getStringExtra("variant") ?: when (scene) {
        "stream" -> "tail-block"
        "code" -> "canvas-chunks"
        else -> "canvas"
    }
    /** Appears in every log line of this run. */
    val run: String = i.getStringExtra("run") ?: "s4"
    /** self: programmatic flings. touch: frames are only recorded, something outside swipes. none: no measuring. */
    val drive: String = i.getStringExtra("drive") ?: "self"
    val dark = i.getBooleanExtra("dark", true)
    val passes = i.getIntExtra("passes", 3)
    val seconds = i.getIntExtra("seconds", if (scene == "stream") 25 else 10)
    val warmup = i.getIntExtra("warmup", 4)
    /** Fling start velocity in dp/s. */
    val velocity = i.getIntExtra("velocity", 4000)
    val rows = i.getIntExtra("rows", 5000)
    val lines = i.getIntExtra("lines", 2000)
    val bytes = i.getIntExtra("bytes", 50 * 1024)
    val hz = i.getIntExtra("hz", 20)
    val seed = i.getIntExtra("seed", 1)
    /** Wait for a second intent with go=true before starting (macrobenchmark). */
    val hold = i.getBooleanExtra("hold", false)
    val finish = i.getBooleanExtra("finish", true)

    val streamVariant get() = StreamVariant.entries.firstOrNull { it.id == variant }

    /** Lines per code item. */
    val chunk = i.getIntExtra("chunk", CHUNK_LINES)
    /** Ask the system for higher clocks through a performance hint session with this target, in microseconds. */
    val hintUs = i.getIntExtra("hintUs", 0)

    /** Code and prose of the list scenes; a stream uses one mode for both. */
    val modes: Pair<Mode, Mode>?
        get() = when (scene) {
            "timeline" -> when (variant) {
                "plain", "blocks", "blocks-bg" -> Mode.COMPOSE to Mode.COMPOSE
                "canvas" -> Mode.PRECOMPUTED to Mode.COMPOSE
                "canvas-all" -> Mode.PRECOMPUTED to Mode.PRECOMPUTED
                "runs" -> Mode.RUNS to Mode.COMPOSE
                "runs-all" -> Mode.RUNS to Mode.LAYOUT
                "rec" -> Mode.RECORDED to Mode.COMPOSE
                "rec-all" -> Mode.RECORDED to Mode.RECORDED
                else -> null
            }
            "code" -> when (variant) {
                "compose-whole", "compose-chunks" -> Mode.COMPOSE
                "canvas-chunks" -> Mode.PRECOMPUTED
                "layout-chunks" -> Mode.LAYOUT
                "runs-chunks" -> Mode.RUNS
                "rec-chunks" -> Mode.RECORDED
                else -> null
            }?.let { it to Mode.COMPOSE }
            "stream" -> streamVariant?.let { it.mode to it.mode }
            else -> null
        }

    val known get() = modes != null
}
