package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.model.Rendered
import dev.terncode.feature.thread.model.TailCodec
import dev.terncode.feature.thread.model.Timeline
import dev.terncode.feature.thread.text.Renderer
import dev.terncode.feature.thread.text.TextThread
import dev.terncode.feature.thread.view.ThreadSource
import dev.terncode.feature.thread.view.ThreadView
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.feature.thread.view.ViewPhase
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

/**
 * From the source to the screen: the tail of the last visit first, then every view, each with the blocks that will be on
 * screen already laid out and recorded. Conflated on both sides: views that come while one is being made are made as one,
 * and the main thread takes the latest, so a slow frame never builds a queue.
 */
internal class Engine(private val source: ThreadSource, private val renderer: Renderer, private val show: (Rendered) -> Unit) {
    private class Pending(val view: ThreadView, val changes: List<ViewChange>)

    private val pending = AtomicReference<Pending?>(null)
    private val ready = AtomicReference<Rendered?>(null)
    private var watch: AutoCloseable? = null

    // Text thread only.
    private val timeline = Timeline(ZoneId.systemDefault())
    private var last: Rendered? = null
    private var sequence = 0L

    @Volatile
    private var closed = false

    /** Main thread. */
    fun start() {
        TextThread.run { tail() }
        watch = source.watch { view, change -> changed(view, change) }
    }

    fun close() {
        if (closed) return
        keep()
        closed = true
        watch?.close()
    }

    /** Writes the tail, off the main thread. */
    fun keep() {
        if (closed) return
        TextThread.run {
            val r = last ?: return@run
            if (r.list.entries.isNotEmpty() && r.phase != ViewPhase.Deleted) source.tails.write(TailCodec.encode(r.list, sequence))
        }
    }

    /** Any thread. */
    private fun changed(view: ThreadView, change: ViewChange) {
        val before = pending.getAndUpdate { Pending(view, if (it == null) listOf(change) else it.changes + change) }
        if (before == null) TextThread.handler.post { render() }
    }

    /** The first frame: nothing is parsed, and only what it shows is laid out. */
    private fun tail() {
        // A view that is there already is better.
        if (pending.get() != null || closed) return
        val list = source.tails.read()?.let { TailCodec.decode(it) } ?: return
        timeline.startFrom(list)
        publish(Rendered(list, ViewPhase.Cached))
    }

    private fun render() {
        val p = pending.getAndSet(null) ?: return
        if (closed) return
        sequence = p.view.sequence
        publish(timeline.apply(p.view, p.changes, FIRST_TEXT))
        if (timeline.hasRest) TextThread.handler.post { rest() }
    }

    /** The older entries of a thread that was just opened, with room between for what is scrolled to meanwhile. */
    private fun rest() {
        if (closed || pending.get() != null) return
        val all = timeline.more(SLICE)
        if (all != null) publish(all) else if (timeline.hasRest) TextThread.handler.post { rest() }
    }

    private fun publish(next: Rendered) {
        val before = last
        last = next
        if (before == null || before.list.size == 0) renderer.prepareEnd(next.list) else prepareChanged(before.list, next.list)
        if (ready.getAndSet(next) == null) TextThread.main.post { ready.getAndSet(null)?.let { if (!closed) show(it) } }
    }

    /** New versions of blocks that are drawn now, and new blocks at the end, where the user most likely is. */
    private fun prepareChanged(old: RenderList, new: RenderList) {
        val first = maxOf(0, new.size - NEAR_END)
        for (i in first until new.size) renderer.prepare(new[i])
        // Entries come at the end or, as older pages, at the start.
        val shift = if (old.entries.firstOrNull()?.key == new.entries.firstOrNull()?.key) 0 else new.entries.size - old.entries.size
        for (i in old.entries.indices) {
            val a = old.entries[i]
            val b = new.entries.getOrNull(i + shift) ?: continue
            if (a !== b && a.key == b.key) prepareAsBefore(a, b)
        }
    }

    private fun prepareAsBefore(a: Entry, b: Entry) {
        val drawn = HashSet<BlockKey>()
        for (block in a.blocks) if (block.drawn != null) drawn += block.key
        for (block in b.blocks) if (block.drawn == null && block.key in drawn) renderer.prepare(block)
    }

    private companion object {
        /** Characters that are parsed before the first frame, and at a time after it. */
        const val FIRST_TEXT = 24_000
        const val SLICE = 96_000
        const val NEAR_END = 6
    }
}
