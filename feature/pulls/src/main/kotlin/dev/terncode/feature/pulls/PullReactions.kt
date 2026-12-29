// Reactions that show at once and are not taken back by an answer from before them, ported from T3 Code
// packages/client-runtime/src/pullRequestReactions.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf

/** What was tapped and is not in the host's answer yet, by what it is about ("" the pull request itself). Main thread. */
@Stable
class PendingReactions {
    /** Its identity tells a request apart from a later one of the same sign. [before]: what the host said when it was sent. */
    class Entry(val on: Boolean, val before: List<Reaction>, val saved: Boolean = false)

    private val all = mutableStateMapOf<String, Map<String, Entry>>()

    fun begin(subject: String, content: String, on: Boolean, before: List<Reaction>): Entry =
        Entry(on, before).also { all[subject] = all[subject].orEmpty() + (content to it) }

    /** The host took it or did not; a later tap on the same sign is left as it is. */
    fun end(subject: String, content: String, entry: Entry, saved: Boolean) {
        val now = all[subject] ?: return
        if (now[content] !== entry) return
        all[subject] = if (saved) now + (content to Entry(entry.on, entry.before, saved = true)) else now - content
    }

    /** The host's list came anew: what is saved and agrees with it is done. The report and the save come in either order. */
    fun reported(subject: String, reactions: List<Reaction>) {
        val now = all[subject] ?: return
        val mine = reactions.filter { it.mine }.map { it.content }.toSet()
        val left = now.filter { (content, e) -> !e.saved || e.before === reactions || (content in mine) != e.on }
        if (left.isEmpty()) all.remove(subject) else if (left.size != now.size) all[subject] = left
    }

    /** The host's list with what is pending laid over it, in the order the signs always have. */
    fun over(subject: String, reactions: List<Reaction>): List<Reaction> {
        val now = all[subject] ?: return reactions
        val by = reactions.associateByTo(LinkedHashMap()) { it.content }
        for ((content, e) in now) {
            val r = by[content] ?: Reaction(content, 0, false)
            if (r.mine != e.on) by[content] = Reaction(content, r.count + if (e.on) 1 else -1, e.on)
        }
        val order = Reactions.keys.toList()
        return by.values.filter { it.count > 0 }.sortedBy { r -> order.indexOf(r.content).let { if (it < 0) order.size else it } }
    }
}
