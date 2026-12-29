package dev.terncode.spike.s4

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityManager
import org.json.JSONArray
import org.json.JSONObject

internal const val EVIDENCE = "TC_EVIDENCE"

/** Allocation and GC work between construction and [stop]. Read at the edges of a pass, never inside it. */
internal class GcSample {
    private val count0 = stat("art.gc.gc-count")
    private val bytes0 = stat("art.gc.bytes-allocated")
    private val block0 = stat("art.gc.blocking-gc-time")
    private var count = 0L
    private var bytes = 0L
    private var block = 0L

    fun stop() {
        count = stat("art.gc.gc-count") - count0
        bytes = stat("art.gc.bytes-allocated") - bytes0
        block = stat("art.gc.blocking-gc-time") - block0
    }

    fun json(): JSONObject =
        JSONObject().put("count", count).put("allocMb", FrameStats.round2(bytes / 1048576.0)).put("blockingMs", block)

    private fun stat(name: String) = Debug.getRuntimeStat(name)?.toLongOrNull() ?: 0L
}

/** Turns recordings into one JSON line each under [EVIDENCE]: ready, pass (one per pass), summary or error. */
internal class Report(private val activity: Activity, private val args: SpikeArgs) {
    /** When the scene was handed to Compose; frames just after it are the cost of opening. */
    var openedAt = 0L
    var prepareMs = 0L
    private val problems = LinkedHashSet<String>()

    fun problem(what: String) {
        problems += what
    }

    private fun line(kind: String) = JSONObject()
        .put("spike", "S4").put("kind", kind).put("run", args.run).put("scene", args.scene).put("variant", args.variant)
        .put("dark", args.dark).put("drive", args.drive)

    private fun log(o: JSONObject) {
        Log.i(EVIDENCE, o.toString())
    }

    fun ready(s: SceneHandle, r: FrameRecorder) {
        val open = r.stats(openedAt - 50_000_000L, openedAt + 1_400_000_000L, continuous = false)
        log(line("ready").put("items", s.items).put("prepareMs", prepareMs).put("open", open.json()))
    }

    fun pass(n: Int, s: SceneHandle, r: FrameRecorder, range: LongRange, gc: GcSample) {
        val o = line("pass").put("pass", n).put("seconds", FrameStats.round2((range.last - range.first) / 1e9))
        val stats = r.stats(range.first, range.last, s.stream == null)
        if (stats.frames == 0) problem("no frames")
        o.put("frames", stats.json()).put("gc", gc.json()).put("layoutMisses", s.env.syncBuilds)
            .put("unrecorded", s.env.unrecorded)
        s.stream?.let {
            val late = range.first + (range.last - range.first) * 4 / 5
            o.put("lastFifth", r.stats(late, range.last, false).json())
            o.put("applyMs", FrameStats.percentiles(it.applyTimes()))
            o.put("prepareMs", FrameStats.percentiles(it.prepareTimes())).put("ticks", it.ticks).put("lateTicks", it.lateTicks)
        }
        log(o)
    }

    fun summary(s: SceneHandle, r: FrameRecorder, passes: List<LongRange>, start: Long) {
        check(r)
        val all = r.stats(0, 0, s.stream == null, *passes.toTypedArray())
        val o = line("summary").put("passes", passes.size).put("frames", all.json())
        o.put("gate", gate(all)).put("memory", memory()).put("device", device()).put("args", params())
        o.put("took", FrameStats.round2((System.nanoTime() - start) / 1e9))
        o.put("droppedReports", r.dropped).put("problems", JSONArray(problems.toList())).put("valid", problems.isEmpty())
        log(o)
    }

    fun error(what: String) = log(line("error").put("what", what).put("valid", false))

    /**
     * PLAN.md 2.2 rows 16 and 20. Decided on cpu time (UI plus render thread, what `FrameTimingMetric` of 2.15 reports)
     * and on frames that outlasted the 20 ms the system gives each one, or vsyncs left without a frame. `total` is only
     * reported: it adds the wait for the vsync and the GPU, which overlap the next frame. See docs/spikes/S4.md.
     */
    private fun gate(all: FrameStats): JSONObject {
        val f = all.json()
        val cpu = f.optJSONObject("cpu") ?: return JSONObject().put("pass", false)
        val total = f.getJSONObject("total")
        val p95 = cpu.getDouble("p95") <= 8.33
        val p99 = cpu.getDouble("p99") <= 16.67
        val slow = f.getDouble("cpuOver833Pct") < 3.0
        val seen = maxOf(f.getDouble("overWindowPct"), f.optDouble("missedVsyncPct", 0.0)) < 3.0
        return JSONObject().put("cpuP95", p95).put("cpuP99", p99).put("slowUnder3Pct", slow).put("lateUnder3Pct", seen)
            .put("totalP95", total.getDouble("p95") <= 8.33).put("pass", p95 && p99 && slow && seen)
    }

    private fun check(r: FrameRecorder) {
        if (r.dropped > 0) problem("frame reports dropped")
        if (r.overflow) problem("recorder full")
        val info = activity.applicationInfo
        if (info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) problem("debuggable build")
        if (accessibility()) problem("accessibility service on")
        if (power().isPowerSaveMode) problem("power save on")
        if (power().currentThermalStatus > PowerManager.THERMAL_STATUS_LIGHT) problem("thermal throttling")
        if (refresh() < maxRefresh() - 1) problem("display below its highest rate")
        if (!activity.hasWindowFocus()) problem("window not focused")
    }

    private fun power() = activity.getSystemService(Context.POWER_SERVICE) as PowerManager

    private fun accessibility() =
        (activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager).isEnabled

    @Suppress("DEPRECATION")
    private fun display() = activity.windowManager.defaultDisplay

    private fun refresh() = display().refreshRate

    private fun maxRefresh() = display().supportedModes.maxOf { it.refreshRate }

    private fun device(): JSONObject {
        val battery = activity.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return JSONObject().put("model", Build.MODEL).put("sdk", Build.VERSION.SDK_INT)
            .put("refreshHz", FrameStats.round2(refresh().toDouble()))
            .put("maxHz", FrameStats.round2(maxRefresh().toDouble()))
            .put("battery", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("thermal", power().currentThermalStatus)
    }

    private fun memory(): JSONObject {
        val m = Debug.MemoryInfo()
        Debug.getMemoryInfo(m)
        val o = JSONObject().put("pssKb", m.totalPss)
        for (k in arrayOf("java-heap", "native-heap", "code", "graphics")) {
            o.put(k, m.getMemoryStat("summary.$k")?.toIntOrNull() ?: -1)
        }
        return o
    }

    private fun params() = JSONObject().put("seconds", args.seconds).put("warmup", args.warmup)
        .put("velocity", args.velocity).put("rows", args.rows).put("lines", args.lines).put("bytes", args.bytes)
        .put("hz", args.hz).put("seed", args.seed).put("chunk", args.chunk).put("hintUs", args.hintUs)
}
