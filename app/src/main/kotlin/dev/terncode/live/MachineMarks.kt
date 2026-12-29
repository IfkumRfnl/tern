// Ported from T3 Code packages/client-runtime/src/platform/storageDocument.ts (`removedEnvironmentIds`,
// 6ae7dc614 #49797) and apps/mobile/src/connection/storage.ts (`pinnedEnvironmentIds`, 31eda1ce8 #49354) (MIT, see NOTICE).
package dev.terncode.live

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What only this phone keeps of its machines: those pinned to the top, and those the user took off, which T3 Connect does
 * not add back by itself. No secrets. Thread-safe; a change is written before the call returns.
 */
internal class MachineMarks(private val file: WholeFile) {
    private val lock = Any()
    private var isLoaded = false
    private var removed: Set<String> = emptySet()
    private val pinFlow = MutableStateFlow<Set<String>>(emptySet())

    /** Pinned machines, in no order. Empty until [load]. */
    val pins: StateFlow<Set<String>> get() = pinFlow

    /** Told after the pins changed, on the caller's thread. */
    @Volatile
    var pinsChanged: (Set<String>) -> Unit = {}

    /** Off the main thread. Once; later calls do nothing. */
    fun load() = synchronized(lock) { loaded() }

    /** Taken off this phone and not added by hand since. */
    fun removed(): Set<String> = synchronized(lock) {
        loaded()
        removed
    }

    /** The user took it off: T3 Connect does not add it back, and its pin goes with it. */
    fun remove(id: String) = change { r, p -> (r + id) to (p - id) }

    /** Added by hand (paired, or added from the account): it is the user's again. */
    fun added(id: String) = change { r, p -> (r - id) to p }

    /** Signed out: the next sign-in adds every machine of the account again, removed ones too. */
    fun forgetRemoved() = change { _, p -> emptySet<String>() to p }

    fun pin(id: String, on: Boolean) = change { r, p -> r to (if (on) p + id else p - id) }

    private fun change(next: (Set<String>, Set<String>) -> Pair<Set<String>, Set<String>>) {
        val pins = synchronized(lock) {
            loaded()
            val (r, p) = next(removed, pinFlow.value)
            if (r == removed && p == pinFlow.value) return
            removed = r
            val pinsMoved = p != pinFlow.value
            pinFlow.value = p
            write()
            p.takeIf { pinsMoved }
        }
        pins?.let { pinsChanged(it) }
    }

    private fun loaded() {
        if (isLoaded) return
        isLoaded = true
        file.read { data ->
            check(data.readInt() == VERSION)
            val r = List(data.readInt().also { check(it in 0..MOST) }) { data.text() }.toSet()
            val p = List(data.readInt().also { check(it in 0..MOST) }) { data.text() }.toSet()
            r to p
        }?.let { (r, p) ->
            removed = r
            pinFlow.value = p
        }
    }

    private fun write() {
        val r = removed
        val p = pinFlow.value
        file.write { out ->
            out.writeInt(VERSION)
            out.writeInt(r.size)
            r.forEach(out::text)
            out.writeInt(p.size)
            p.forEach(out::text)
        }
    }

    companion object {
        private const val VERSION = 1
        private const val MOST = 10_000

        /**
         * T3 `orderPinnedEnvironmentsFirst`: pinned ones ahead of the rest, each keeping its order. The same list when
         * nothing moves.
         */
        fun <T> pinnedFirst(items: List<T>, isPinned: (T) -> Boolean): List<T> {
            val (pinned, rest) = items.partition(isPinned)
            return if (pinned.isEmpty() || rest.isEmpty() || items.take(pinned.size).all(isPinned)) items else pinned + rest
        }
    }
}

/** The machines to pick from, pinned ones first, then by name (T3 #49354: Add project, archived threads). */
internal fun Backend.callsPinnedFirst(): List<dev.terncode.calls.MachineCalls> {
    val pins = marks.pins.value
    return MachineMarks.pinnedFirst(allCalls().sortedWith(compareBy({ it.name.lowercase() }, { it.environmentId }))) { it.environmentId in pins }
}
