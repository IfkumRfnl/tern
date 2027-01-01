package dev.terncode.feature.thread.ui

import android.animation.ValueAnimator
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.Glide
import dev.terncode.feature.thread.text.Drawn
import kotlin.math.abs
import kotlinx.coroutines.channels.Channel

/**
 * Where the words of a message stood in the composer's field when it was sent: the app says it, and the thread that shows
 * the message takes it, also one that is opened by that very tap. Main thread.
 */
object TakeOff {
    private var id: String? = null
    private var words = Offset.Zero
    private var at = 0L

    /** [words]: the top left of the first line, in the window. */
    fun from(messageId: String, words: Offset?) {
        id = messageId.takeIf { words != null }
        this.words = words ?: Offset.Zero
        at = System.nanoTime()
    }

    internal fun take(messageId: String): Offset? {
        if (id != messageId) return null
        id = null
        return words.takeIf { System.nanoTime() - at < LATE }
    }

    private const val LATE = 1_000_000_000L
}

/**
 * A message on its way from the composer to its place in the thread. Its words leave the field as they stand there, in the
 * same letters, and the bubble closes around them as they rise. They head for wherever the place is by now, so a keyboard
 * that closes or a list that moves on does not disturb them. Main thread.
 */
@Stable
internal class Flight(private val model: ThreadModel) {
    var entry: Entry? by mutableStateOf(null)
        private set
    private var from = Offset.Zero
    private val across = Glide(ACROSS)
    private val up = Glide(UP)

    /** How far it has to rise, and where its place was in the last frame. */
    private var way = 0f
    private var place: Offset? = null

    /** How much of the bubble is there; it only grows, also when the place moves on. */
    private var ground = 0f
    private var at = 0L
    private var since = 0L
    private var frame by mutableIntStateOf(0)
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Whether [key] is drawn by this, and not by its item of the list. */
    fun holds(key: String): Boolean = entry?.key == key

    /** False: it is shown in its place at once. Files are not carried. */
    fun start(e: Entry, from: Offset): Boolean {
        if (!ValueAnimator.areAnimatorsEnabled()) return false
        if (blocks(e).let { all -> all.isEmpty() || all.any { model.renderer.drawn(it) == null } }) return false
        land()
        this.from = from
        place = null
        ground = 0f
        across.end()
        up.end()
        at = System.nanoTime()
        since = at
        entry = e
        wake.trySend(Unit)
        return true
    }

    private fun blocks(e: Entry) = e.blocks.filter { it !is ActsBlock }

    private fun land() {
        val e = entry ?: return
        entry = null
        model.arrived(e)
    }

    suspend fun run() {
        for (x in wake) while (entry != null) withFrameNanos { now ->
            if (place != null) {
                val seconds = Glide.seconds(now - at)
                across.step(seconds)
                up.step(seconds)
            }
            at = now
            if (place != null && across.isOver && up.isOver && !model.lift.moves || now - since > LONGEST) land() else frame++
        }
    }

    fun draw(scope: DrawScope, root: LayoutCoordinates?) {
        frame
        val e = entry ?: return
        val all = blocks(e).map { model.renderer.drawn(it) ?: return }
        val first = all.first().selectable
        val words = Offset(first?.x ?: 0f, first?.y ?: 0f)
        val stands = model.standing(e.blocks.first().key)
        if (stands == null || root == null || !root.isAttached) return paint(scope, all, from - words, 0f)
        val to = root.localPositionOf(stands, Offset.Zero)
        val before = place
        if (before == null) {
            val off = from - words - to
            across.add(off.x)
            up.add(off.y)
            way = abs(off.y)
        } else {
            across.add(before.x - to.x)
            up.add(before.y - to.y)
        }
        place = to
        val risen = if (way < 1f) 1f else 1f - abs(up.left) / way
        // Whole soon also on a long way: it may cross the line that says what the agent does.
        ground = maxOf(ground, (risen * GROUND).coerceIn(0f, 1f), ((System.nanoTime() - since) / CLOSED).coerceIn(0f, 1f))
        // What stands above it is on its way up too: it goes with that, and not over it.
        val behind = (model.lift.y - up.left).coerceAtLeast(0f) * risen.coerceIn(0f, 1f)
        paint(scope, all, Offset(to.x + across.left, to.y + up.left + behind), ground)
    }

    private fun paint(scope: DrawScope, all: List<Drawn>, at: Offset, ground: Float) = with(scope) {
        translate(at.x, at.y) {
            var y = 0f
            for (d in all) {
                translate(0f, y) { d.drawOn(this, ground) }
                y += d.height
            }
        }
    }

    private companion object {
        /** It leaves the field upwards first and then goes to its side: a slight curve. */
        const val UP = 17f
        const val ACROSS = 13f

        /** The bubble is whole this much before its words are there. */
        const val GROUND = 1.7f
        const val CLOSED = 110_000_000f
        const val LONGEST = 1_500_000_000L
    }
}

/** Over the list and the dock. */
@Composable
internal fun FlightLayer(model: ThreadModel) {
    val flight = model.flight
    LaunchedEffect(flight) { flight.run() }
    if (flight.entry == null) return
    val root = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Spacer(Modifier.fillMaxSize().onPlaced { root[0] = it }.drawBehind { flight.draw(this, root[0]) })
}
