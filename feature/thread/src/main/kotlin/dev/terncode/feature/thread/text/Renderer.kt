package dev.terncode.feature.thread.text

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import dev.terncode.feature.thread.model.CodeBlock
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.model.RenderList
import java.util.concurrent.atomic.AtomicReference

/** The one thread that parses, shapes and records. Started at the first thread that is opened. */
internal object TextThread {
    private val thread by lazy { HandlerThread("tern-text", Process.THREAD_PRIORITY_DEFAULT + Process.THREAD_PRIORITY_MORE_FAVORABLE).apply { start() } }
    val handler: Handler by lazy { Handler(thread.looper) }
    val main: Handler by lazy { Handler(Looper.getMainLooper()) }

    fun run(work: () -> Unit) {
        if (Looper.myLooper() === handler.looper) work() else handler.post(work)
    }
}

/**
 * Keeps what is drawn ready around the viewport and drops it behind: laid out and recorded ahead of the scroll on the text
 * thread, its recordings forgotten when it leaves the screen, its layouts when it is far away. What is not ready when it
 * is needed is made on the main thread and counted; it is never blank.
 */
internal class Renderer {
    val code = CodeMaker()

    @Volatile
    private var maker: DrawnMaker? = null
    val look: Look? get() = maker?.look

    /** Blocks that had to be made, and recordings that were missing, on the main thread. */
    var made = 0
        private set
    var unrecorded = 0
        private set

    /** Main thread: what is drawn of [block] is another now, though the block is the same. */
    var onRefreshed: (RBlock) -> Unit = {}

    /** For the bench build: a block that was made (true) or drawn without its recording (false) on the main thread. */
    var onMiss: ((block: RBlock, isMade: Boolean) -> Unit)? = null

    private class Window(val list: RenderList, val first: Int, val last: Int)

    private val wanted = AtomicReference<Window?>(null)

    // Text thread only.
    private val ready = ArrayList<RBlock>()
    private val uncoloured = ArrayList<CodeBlock>()
    private var round = 1
    private var lastFirst = 0

    // Main thread only.
    private var shown: List<RBlock> = emptyList()

    fun setLook(look: Look) {
        maker = DrawnMaker(look, code)
    }

    /** Main thread. Null for blocks that are composables. */
    fun drawn(block: RBlock): Drawn? {
        val m = maker ?: return null
        val there = block.drawn as? Drawn
        if (there != null && there.look === m.look) return there
        return m.make(block)?.also {
            block.drawn = it
            made++
            onMiss?.invoke(block, true)
        }
    }

    /** Main thread. What was just drawn without its recording gets it for the frames that follow. */
    fun missedRecording(block: RBlock) {
        unrecorded++
        onMiss?.invoke(block, false)
        TextThread.handler.post { if (block.drawn != null) prepare(block) }
    }

    /** Main thread, when other items came on screen. */
    fun moveTo(list: RenderList, first: Int, last: Int) {
        val now = if (last < first) emptyList() else (first..minOf(last, list.size - 1)).map { list[it] }
        val stay = now.toHashSet()
        for (b in shown) if (b !in stay) (b.drawn as? Drawn)?.forget()
        shown = now
        if (wanted.getAndSet(Window(list, first, last)) == null) TextThread.handler.post { wanted.getAndSet(null)?.let { around(it) } }
    }

    private val record = Runnable {
        val now = shown
        for (b in now) (b.drawn as? Drawn)?.forget()
        TextThread.run { for (b in now) prepare(b) }
    }

    /**
     * The window has gone. The system throws away what it had recorded; made again now, the recordings are there for the
     * first frame when it is back.
     */
    fun stopped() {
        TextThread.main.postDelayed(record, GONE_MS)
    }

    fun started() {
        TextThread.main.removeCallbacks(record)
    }

    /** Text thread. The end of [list], a bit more than a screen of it, before it is shown for the first time: colours come later. */
    fun prepareEnd(list: RenderList) {
        val look = look ?: return
        var room = look.height * 5 / 4
        var i = list.size - 1
        while (i >= 0 && room > 0) {
            val block = list[i--]
            prepare(block, plain = true)
            room -= (block.drawn as? Drawn)?.height ?: look.px(40f)
        }
        TextThread.handler.post { colour() }
    }

    /** Text thread. Blocks that will be on screen with the next list. */
    fun prepare(block: RBlock, plain: Boolean = false) {
        val m = maker ?: return
        var d = block.drawn as? Drawn
        if (d == null || d.look !== m.look) {
            d = make(m, block, plain) ?: return
            block.drawn = d
        }
        // Also what the main thread had to make is given up when it is far away.
        if (block.wanted == 0) ready += block
        // It may be for a list that no window knows yet.
        if (block.wanted < round + GRACE) block.wanted = round + GRACE
        d.record()
    }

    private fun make(m: DrawnMaker, block: RBlock, plain: Boolean): Drawn? {
        if (!plain || block !is CodeBlock || !code.lacksColours(block)) return m.make(block)
        uncoloured += block
        return m.plain(block)
    }

    /** The second look at code that was shown without its colours. Same letters in the same places: nothing moves. */
    private fun colour() {
        val m = maker ?: return
        val blocks = ArrayList(uncoloured)
        uncoloured.clear()
        for (b in blocks) m.make(b)?.let {
            it.record()
            b.drawn = it
        }
        if (blocks.isNotEmpty()) TextThread.main.post { blocks.forEach(onRefreshed) }
    }

    /** Text thread: makes [block] anew after a choice of the user (wrapped lines), then shows it. */
    fun remake(block: RBlock) {
        val m = maker ?: return
        TextThread.run {
            m.make(block)?.let {
                it.record()
                block.drawn = it
                TextThread.main.post { onRefreshed(block) }
            }
        }
    }

    /** Nearest first and in the direction of the scroll first, so that a fast fling needs the far ones last. */
    private fun around(w: Window) {
        round++
        val up = w.first < lastFirst
        lastFirst = w.first
        val above = if (up) AHEAD else BEHIND
        val below = if (up) BEHIND else AHEAD
        for (i in w.first..w.last) want(w.list, i)
        for (i in 1..maxOf(above, below)) {
            if (i <= below) want(w.list, w.last + i)
            if (i <= above) want(w.list, w.first - i)
            // Another window is waiting: what is far from this one may be near nothing.
            if (i % PATIENCE == 0 && wanted.get() != null) return
        }
        sweep()
    }

    private fun want(list: RenderList, i: Int) {
        if (i < 0 || i >= list.size) return
        val b = list[i]
        prepare(b)
    }

    private fun sweep() {
        var kept = 0
        for (b in ready) {
            if (b.wanted > round) {
                ready[kept++] = b
            } else {
                b.wanted = 0
                b.drawn = null
            }
        }
        while (ready.size > kept) ready.removeAt(ready.size - 1)
    }

    /** What is held now, for the memory counts of the bench build. */
    fun held(): Int = ready.size

    private companion object {
        /** About six screens of mixed blocks ahead and two behind (S4). */
        const val AHEAD = 90
        const val BEHIND = 40
        const val PATIENCE = 8

        /** Rounds that a block is kept after it was wanted last. */
        const val GRACE = 3
        const val GONE_MS = 500L
    }
}
