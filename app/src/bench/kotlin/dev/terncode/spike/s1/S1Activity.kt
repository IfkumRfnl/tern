package dev.terncode.spike.s1

import android.app.Activity
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.WindowManager
import android.widget.TextView
import dev.terncode.protocol.decode.SealedUnionDecoder
import dev.terncode.protocol.decode.ThreadDecoder
import dev.terncode.protocol.decode.TypeFirstDecoder
import dev.terncode.protocol.model.ThreadStreamItem
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * Decode timings of the packaged synthetic fixtures (plan 2.7, gate: 1 MiB at or under 60 ms). One JSON line per
 * fixture and decoder under the tag TC_EVIDENCE, then a line with "done". Optional extras:
 *   --es decoder sealed|typeFirst   only that one, so its first decode is a cold one for the process
 *   --es fixture snapshot-1mib      only that one
 *   --ei iterations 100 --ei warmup 50
 * adb shell am start -S -n dev.terncode.android.bench/dev.terncode.spike.s1.S1Activity --es decoder typeFirst
 */
class S1Activity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val view = TextView(this).apply { text = "S1 decode: running"; textSize = 18f; setPadding(48, 160, 48, 48) }
        setContentView(view)
        val plan = Plan.of(this)
        thread(name = "tern-decode") {
            val lines = plan.run(this) { line -> Log.i(TAG, line) }
            runOnUiThread { view.text = lines.joinToString("\n\n", "S1 decode: done\n\n") }
        }
    }

    private class Plan(val fixtures: List<String>, val decoders: Map<String, ThreadDecoder>, val warmup: Int, val iterations: Int) {
        fun run(activity: Activity, log: (String) -> Unit): List<String> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            val out = ArrayList<String>()
            for (fixture in fixtures) {
                val bytes = activity.assets.open("s1/$fixture.json").use { it.readBytes() }
                val started = System.nanoTime()
                val text = bytes.decodeToString()
                val toText = System.nanoTime() - started
                for ((name, decoder) in decoders) {
                    val scale = if (bytes.size > LARGE) 10 else 1
                    val line = measure(fixture, name, decoder, text, warmup / scale, iterations / scale)
                        .put("bytes", bytes.size).put("utf8ToStringMs", ms(toText)).toString()
                    log(line)
                    out.add(line)
                }
            }
            log(JSONObject().put("spike", "s1").put("done", true).toString())
            return out
        }

        private fun measure(fixture: String, name: String, decoder: ThreadDecoder, text: String, warmup: Int, iterations: Int): JSONObject {
            var rows = 0
            val all = LongArray(warmup + iterations) {
                val start = System.nanoTime()
                val item = decoder.decode(text) as ThreadStreamItem.Snapshot
                val took = System.nanoTime() - start
                rows = item.snapshot.projection.visibleTurnItems.size
                took
            }
            val warm = all.copyOfRange(warmup, all.size).apply { sort() }
            return JSONObject().put("spike", "s1").put("fixture", fixture).put("decoder", name).put("rows", rows)
                .put("firstMs", ms(all[0])).put("warmup", warmup).put("warmupP50Ms", ms(all.copyOfRange(0, warmup).apply { sort() }[warmup / 2]))
                .put("iterations", iterations).put("p50Ms", ms(warm[warm.size / 2])).put("p90Ms", ms(warm[warm.size * 9 / 10])).put("maxMs", ms(warm.last()))
        }

        companion object {
            private const val LARGE = 4_000_000
            private val DECODERS = linkedMapOf("sealed" to SealedUnionDecoder, "typeFirst" to TypeFirstDecoder)

            fun of(activity: Activity): Plan {
                val intent = activity.intent
                val decoder = intent.getStringExtra("decoder")
                val fixture = intent.getStringExtra("fixture")
                return Plan(
                    listOf("snapshot-1mib", "longest-thread").filter { fixture == null || it == fixture },
                    DECODERS.filterKeys { decoder == null || it == decoder },
                    intent.getIntExtra("warmup", 50).coerceAtLeast(10),
                    intent.getIntExtra("iterations", 100).coerceAtLeast(10),
                )
            }
        }
    }

    private companion object {
        const val TAG = "TC_EVIDENCE"
        fun ms(nanos: Long) = Math.round(nanos / 10_000.0) / 100.0
    }
}
