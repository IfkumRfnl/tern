package dev.terncode.spike.s4

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The finished lazy items of a scene; for a stream, the history above the growing message. */
internal class Content(val items: List<Item>, val streamText: String)

private const val HISTORY_ROWS = 40

/** Everything a variant can prepare ahead is prepared here, off the main thread, for all variants alike. */
internal suspend fun buildContent(args: SpikeArgs, env: RenderEnv): Content = withContext(Dispatchers.Default) {
    val synth = Synth(args.seed)
    when (args.scene) {
        "code" -> {
            val out = ArrayList<Block>()
            Splitter(if (args.variant == "compose-whole") Int.MAX_VALUE else args.chunk)
                .parse(synth.codeFile(args.lines), Mark.START, out)
            val items = out.mapIndexed { k, b -> Item(k.toLong(), b) }
            annotateAll(items, env)
            Content(items, "")
        }
        "stream" -> {
            val items = rows(synth, HISTORY_ROWS, args.chunk)
            for (i in items) env.prepare(i.block)
            Content(items, synth.streamText(args.bytes))
        }
        else -> {
            val items = rows(synth, args.rows, if (args.variant == "plain") 0 else args.chunk)
            annotateAll(items, env)
            Content(items, "")
        }
    }
}

private suspend fun rows(synth: Synth, count: Int, chunk: Int): List<Item> = coroutineScope {
    val step = 250
    (0 until count step step).map { from ->
        async { (from until minOf(from + step, count)).flatMap { itemsFor(synth.row(it), it, chunk) } }
    }.awaitAll().flatten()
}

/** Compose text inputs are cheap to keep for the whole list; platform layouts are not and go through [BoxWindow]. */
private fun annotateAll(items: List<Item>, env: RenderEnv) {
    for (i in items) if (!env.usesBox(i.block)) env.prepare(i.block)
}

/** One thread builds and records everything, so a block is never prepared twice at once. */
internal val textThread = Dispatchers.Default.limitedParallelism(1)

/**
 * Keeps platform layouts ready around the viewport, as the app would for parsed rows: built on a
 * background thread ahead of the scroll, dropped behind it. Misses are built on the main thread and counted.
 */
internal class BoxWindow(private val items: List<Item>, private val env: RenderEnv) {
    private val requests = Channel<Int>(Channel.CONFLATED)
    private var lo = 0
    private var hi = 0
    private var shownFrom = 0
    private var shownTo = -1

    /** Main thread, when the set of items on screen changes. Recordings of items that left are dropped here. */
    fun moveTo(first: Int, last: Int) {
        for (i in shownFrom..shownTo) if (i < first || i > last) items.getOrNull(i)?.block?.box?.node = null
        shownFrom = first
        shownTo = last
        requests.trySend(first)
    }

    /** Builds around [first] and returns when done; used before the first frame and after a jump. */
    suspend fun fill(first: Int) = withContext(textThread) { around(first) }

    fun launchIn(scope: CoroutineScope) = scope.launch(textThread) {
        for (first in requests) around(first)
    }

    /** Nearest first, so that a fast fling needs the far ones last. */
    private fun around(first: Int) {
        val from = maxOf(0, first - BEHIND)
        val to = minOf(items.size, first + AHEAD)
        for (i in first until to) ready(i)
        for (i in first - 1 downTo from) ready(i)
        for (i in lo until minOf(hi, from)) items[i].block.box = null
        for (i in maxOf(lo, to) until hi) items[i].block.box = null
        lo = from
        hi = to
    }

    private fun ready(i: Int) {
        val b = items[i].block
        if (env.usesBox(b)) env.prepare(b)
    }

    private companion object {
        /** About six screens of mixed blocks ahead and two behind. */
        const val AHEAD = 90
        const val BEHIND = 40
    }
}
