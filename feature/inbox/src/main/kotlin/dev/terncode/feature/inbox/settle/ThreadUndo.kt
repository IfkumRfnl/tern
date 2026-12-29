// Ported from T3 packages/client-runtime/src/state/threadUndo.ts (claims) and apps/mobile/src/features/home/
// thread-undo-notice.ts (the notice) at 2fe9f9329. MIT, see NOTICE.
package dev.terncode.feature.inbox.settle

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.feature.inbox.model.ThreadKey

/**
 * The undo of the latest Settle, Snooze or Unpin: one notice at a time, for 5 s, a newer one in its place. A later action
 * on the same thread takes an older undo away (pin takes away settle and snooze, un-settle takes away settle, archive and
 * delete take away all), and its notice with it. Of the main thread.
 */
@Stable
class ThreadUndo(private val later: (Long, () -> Unit) -> () -> Unit) {
    /** The right to undo one action; gone once another action of the same kind, or one that voids it, comes. */
    class Claim internal constructor(private val owner: ThreadUndo, internal val slot: String) {
        val isCurrent: Boolean get() = owner.claims[slot] === this

        fun finish() {
            if (isCurrent) owner.drop(slot)
        }
    }

    /**
     * [words]: "Settled thread", "Snoozed thread" or "Unpinned thread", as T3 says them, or "Settled 3 threads" for a
     * selection. It stands while any of its [claims] holds; its undo gets those that still hold.
     */
    class Notice internal constructor(val words: String, internal val claims: List<Claim>, internal val undo: (List<Claim>) -> Unit) {
        internal val isCurrent: Boolean get() = claims.any { it.isCurrent }
    }

    private val claims = HashMap<String, Claim>()
    private var expiry: (() -> Unit)? = null

    /** What stands at the bottom of the inbox now. */
    var notice: Notice? by mutableStateOf(null)
        private set

    fun begin(kind: Kind, key: ThreadKey): Claim = Claim(this, slot(kind, key)).also {
        claims[it.slot] = it
        changed()
    }

    fun invalidate(key: ThreadKey, vararg kinds: Kind) {
        for (k in kinds) claims.remove(slot(k, key))
        changed()
    }

    /** Replaces any notice on screen. Nothing when [claim] is gone already. */
    fun show(words: String, claim: Claim, undo: () -> Unit) = showAll(words, listOf(claim)) { undo() }

    /** One notice for the threads of a selection (T3 `offerBulkUndo`); its undo takes back those whose claim still holds. */
    fun showAll(words: String, claims: List<Claim>, undo: (List<Claim>) -> Unit) {
        if (claims.none { it.isCurrent }) return
        dismiss()
        notice = Notice(words, claims, undo)
        expiry = later(SHOWN_MS) { dismiss() }
    }

    fun dismiss() {
        val was = notice ?: return
        notice = null
        expiry?.invoke()
        expiry = null
        for (c in was.claims) c.finish()
    }

    /** Its Undo: only while it is the notice on screen and its claim holds. */
    fun undo(of: Notice) {
        if (notice !== of) return
        val live = of.claims.filter { it.isCurrent }
        if (live.isEmpty()) return
        dismiss()
        of.undo(live)
    }

    private fun drop(slot: String) {
        claims.remove(slot)
        changed()
    }

    private fun changed() {
        val n = notice ?: return
        if (!n.isCurrent) dismiss()
    }

    private fun slot(kind: Kind, key: ThreadKey) = "${kind.name}\u0000${key.text}"

    enum class Kind { Settle, Snooze, Pin }

    companion object {
        /** T3's: 5 s. */
        const val SHOWN_MS = 5_000L

        /** The app's one: the list and the thread screen both offer their undo here. */
        val shared: ThreadUndo by lazy {
            val main = Handler(Looper.getMainLooper())
            ThreadUndo { ms, run ->
                val r = Runnable(run)
                main.postDelayed(r, ms)
                return@ThreadUndo { main.removeCallbacks(r) }
            }
        }
    }
}
