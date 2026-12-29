// Ported from T3 Code packages/client-runtime/src/state/threadShell.ts (continuationGoneAtom) and threadFamilies.ts at
// 4ce65c3f7 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.sync.shell.ShellState

/**
 * Whether the thread a copy moved to is archived or deleted where it went. A machine leaves old settled threads out of what
 * it lists, so one that is missing is asked for, once per snapshot of that machine. Of the lane.
 */
internal class MovedCopies {
    private class Known(val generation: Long) {
        /** False while it is asked, and when the machine did not say: the copy stays, so the conversation can be reached. */
        val gone = HashMap<String, Boolean>()
    }

    private val known = HashMap<String, Known>()

    /** [shell]: of the machine it moved to, which is there and up to date and does not list [threadId]. [ask] gives null for no answer. */
    fun isGone(environmentId: String, shell: ShellState, threadId: String, ask: (done: (Boolean?) -> Unit) -> Unit): Boolean {
        if (threadId in shell.removedAt) return true
        val now = known[environmentId]?.takeIf { it.generation == shell.generation } ?: Known(shell.generation).also { known[environmentId] = it }
        now.gone[threadId]?.let { return it }
        now.gone[threadId] = false
        ask { if (it == true) now.gone[threadId] = true }
        return now.gone[threadId] == true
    }

    companion object {
        /** From the answer to `orchestration.getThreadFamily`. */
        fun lacks(answer: Answer?, threadId: String): Boolean? = (answer as? Answer.Given)?.let { a -> a.value.list("threads").none { it.text("id") == threadId } }
    }
}
