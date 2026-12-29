package dev.terncode.spike.s4

import android.os.Trace
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

internal enum class StreamVariant(val id: String, val full: Boolean, val whole: Boolean, val mode: Mode, val direct: Boolean) {
    FULL_WHOLE("full-whole", full = true, whole = true, Mode.COMPOSE, direct = false),
    TAIL_WHOLE("tail-whole", full = false, whole = true, Mode.COMPOSE, direct = false),
    FULL_BLOCK("full-block", full = true, whole = false, Mode.COMPOSE, direct = false),
    TAIL_BLOCK("tail-block", full = false, whole = false, Mode.COMPOSE, direct = false),
    TAIL_CANVAS("tail-canvas", full = false, whole = false, Mode.PRECOMPUTED, direct = false),
    TAIL_RUNS("tail-runs", full = false, whole = false, Mode.RUNS, direct = false),
    TAIL_REC("tail-rec", full = false, whole = false, Mode.RECORDED, direct = false),
    TAIL_DIRECT("tail-direct", full = false, whole = false, Mode.RECORDED, direct = true),
}

/** One published update. Either the block list or, for the whole-node variants, the finished string. */
internal class StreamFrame(val blocks: List<Block>, val whole: AnnotatedString?)

/**
 * One state cell per block, so an update that only grows the last block recomposes one item and does not touch the
 * lazy list itself; the list is told only when the number of blocks changes.
 */
@Stable
internal class StreamCells {
    private val cells = ArrayList<MutableState<Block>>()
    var count by mutableIntStateOf(0)
        private set
    var whole by mutableStateOf(AnnotatedString(""))
        private set

    fun cell(i: Int): MutableState<Block>? = cells.getOrNull(i)

    /** Main thread. True when blocks were added or removed. */
    fun apply(frame: StreamFrame): Boolean {
        frame.whole?.let { whole = it }
        val blocks = frame.blocks
        for (i in blocks.indices) {
            if (i < cells.size) cells[i].value = blocks[i]
            else cells += mutableStateOf(blocks[i], referentialEqualityPolicy())
        }
        val changed = count != blocks.size
        count = blocks.size
        return changed
    }

    fun clear() {
        count = 0
        cells.clear()
        whole = AnnotatedString("")
    }
}

/** Plays the server: the whole text so far, [hz] times a second, on a fixed schedule, parsed off the main thread. */
internal class StreamSource(
    private val env: RenderEnv,
    private val variant: StreamVariant,
    private val text: String,
    private val chunk: Int,
) {
    /** Conflated: a slow frame never builds a queue of renders. */
    val out = MutableStateFlow(StreamFrame(emptyList(), null))
    private val applyNs = LongArray(MAX_TICKS)
    /** Layout and recording of the changed blocks, after the parse. Off the main thread. */
    private val prepareNs = LongArray(MAX_TICKS)
    private var known: List<Block> = emptyList()
    var ticks = 0
        private set
    /** Ticks that started more than half a period late, a sign that the phone could not keep the schedule. */
    var lateTicks = 0
        private set

    /** Grows from 0 to [bytes] over [seconds]; with [record] the cost of each update is kept. */
    suspend fun run(bytes: Int, seconds: Float, hz: Int, record: Boolean) = withContext(textThread) {
        val parser = if (variant.full) FullParser(chunk) else TailParser(chunk)
        val n = (seconds * hz).toInt().coerceIn(1, MAX_TICKS)
        val period = 1_000_000_000L / hz
        val start = System.nanoTime()
        if (record) {
            ticks = n
            lateTicks = 0
        }
        for (k in 1..n) {
            val due = start + k * period
            val sleep = (due - System.nanoTime()) / 1_000_000
            if (sleep > 0) delay(sleep)
            if (System.nanoTime() - due > period / 2 && record) lateTicks++
            // A fresh string each time, as the decoder would hand over.
            val full = text.substring(0, (bytes.toLong() * k / n).toInt())
            val t0 = System.nanoTime()
            val blocks = parse(parser, full)
            val t1 = System.nanoTime()
            val frame = prepare(blocks)
            if (record) {
                applyNs[k - 1] = t1 - t0
                prepareNs[k - 1] = System.nanoTime() - t1
            }
            out.value = frame
        }
    }

    private fun parse(parser: StreamParser, full: String): List<Block> {
        Trace.beginSection("s4.apply")
        return parser.update(full).also { Trace.endSection() }
    }

    private fun prepare(blocks: List<Block>): StreamFrame {
        Trace.beginSection("s4.prepare")
        val frame = if (variant.whole) {
            StreamFrame(emptyList(), env.styles.annotate(assemble(blocks)))
        } else {
            for (i in blocks.indices) if (blocks[i] !== known.getOrNull(i)) env.prepare(blocks[i])
            known = blocks
            StreamFrame(blocks, null)
        }
        Trace.endSection()
        return frame
    }

    fun applyTimes(): LongArray = applyNs.copyOf(ticks).also { it.sort() }

    fun prepareTimes(): LongArray = prepareNs.copyOf(ticks).also { it.sort() }

    fun reset() {
        out.value = StreamFrame(emptyList(), null)
    }

    private companion object { const val MAX_TICKS = 12_000 }
}
