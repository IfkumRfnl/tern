// Ported from T3 Code apps/mobile/src/features/threads/ThreadDetailScreen.tsx (the jump effect) and ThreadFeed.tsx (landJump,
// messageFoldRunId) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.Earlier

/** What a jump to a message does next. */
internal sealed interface JumpStep {
    /** The thread is not there yet, or a page is on its way. */
    data object Wait : JumpStep

    /** The message is older than what is loaded: load through it. */
    data class Load(val messageId: String) : JumpStep

    /** The message is behind the fold [key]: open it. */
    data class Open(val key: String) : JumpStep

    /** The message is entry [entry] of the list: the list goes there. */
    data class Land(val entry: Int) : JumpStep

    /** Over: landed, or the message is nowhere to be found. */
    data object Done : JumpStep
}

/**
 * A message search pick opens its thread at that message. The thread loads earlier history until the message is there, or
 * there is no more, or a page fails; a run that folds it away opens; then the list goes to it. Main thread.
 */
internal class MessageJump {
    var target: String? = null
        private set
    private var asks = 0

    fun start(messageId: String) {
        target = messageId
        asks = 0
    }

    fun finish() {
        target = null
    }

    /** [list] is what is drawn; [ready]: the thread is live. */
    fun next(list: RenderList, earlier: Earlier, ready: Boolean): JumpStep {
        val id = target ?: return JumpStep.Done
        if (!ready) return JumpStep.Wait
        val at = list.entries.indexOfFirst { it.text?.messageId == id }
        if (at >= 0) return JumpStep.Land(at).also { finish() }
        list.entries.firstOrNull { it.kind == EntryKind.Fold && it.inner.any { e -> e.text?.messageId == id } }?.let { return JumpStep.Open(it.key) }
        if (earlier.loading) return JumpStep.Wait
        // A jump that cannot be had lets go: T3's finishThreadMessageJump.
        if (!earlier.more || earlier.error != null || asks >= MOST_ASKS) return JumpStep.Done.also { finish() }
        asks++
        return JumpStep.Load(id)
    }

    private companion object {
        /** Each ask pages on until the message is there; this only stops one that keeps coming back empty. */
        const val MOST_ASKS = 8
    }
}

/**
 * The entry a jump landed on, lit for a moment in the accent's tint that fades in [MILLIS]. Each landing is its own, so
 * a second jump to the same message lights it again; the fade goes by the clock, so an item that comes back on the
 * screen takes it up where it is.
 */
internal class Landed(val entry: String, val at: Long) {
    /** 0 when it landed, 1 when the light is out. */
    fun progress(nanos: Long): Float = ((nanos - at) / NANOS_PER_MILLI / MILLIS).coerceIn(0f, 1f)

    companion object {
        const val MILLIS = 1500

        /** The tint at its strongest, of the accent. */
        const val MOST = 0.18f
        private const val NANOS_PER_MILLI = 1_000_000f

        /** Strong at first, out softly. */
        fun alpha(progress: Float): Float = MOST * (1f - progress) * (1f - progress)
    }
}
