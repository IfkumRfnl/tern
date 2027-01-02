package dev.terncode.feature.thread.view

import dev.terncode.protocol.model.Captain
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.TimelineRow

/**
 * What the screen reads of a thread at one moment. Immutable: the lists and what is in them never change, and an element
 * that did not change is the same object in the next view. This is the whole of what is asked of the sync core; the
 * adapter over it is a few lines (src/sync), so that its changes stay out of this module.
 */
interface ThreadView {
    val threadId: String
    val rows: List<TimelineRow>
    val runs: List<Run>

    /** The helpers the agent started, for their cards: their model and where they run. */
    val subagents: List<Subagent> get() = emptyList()

    /** Whose decision an approval row shows. */
    val requests: List<RuntimeRequest>

    /** Only for the texts of queued messages. */
    val messages: List<Message>
    val phase: ViewPhase
    val earlier: Earlier

    /** Where in the stream this view is. Goes with the tail that is kept for the next visit. */
    val sequence: Long
    val error: String?

    /** What the provider of the active run does while it starts, as T3 words it ("Loading Claude plugins"); null once it answers. */
    val starting: String? get() = null

    /** A thread a provider's own subagent works in (T3's isProviderNativeSubagentThread): a workflow's opens with its script. */
    val isProviderSubagent: Boolean get() = false

    /** Set while the thread is a captain: its list is a conversation then ([dev.terncode.feature.thread.model.CaptainChat]). */
    val captain: Captain? get() = null
}

enum class ViewPhase { Empty, Cached, Synchronizing, Live, Deleted }

/** What there is above the first row. */
data class Earlier(val more: Boolean = false, val loading: Boolean = false, val error: String? = null)

/** [removed] rows went at [at] and [inserted] rows are there now; everything behind moved by the difference. */
data class RowsMoved(val at: Int, val removed: Int, val inserted: Int)

/**
 * What differs from the view told before: first [moved], one after the other, then [replaced] (places in the new list).
 * Every other row is the same object as before. [everything] stands for all of it. [requests]: a request record changed.
 */
class ViewChange(
    val everything: Boolean = false,
    val moved: List<RowsMoved> = emptyList(),
    val replaced: IntArray = NONE,
    val requests: Boolean = false,
    /** A record of a helper the agent started changed. */
    val agents: Boolean = false,
) {
    companion object {
        private val NONE = IntArray(0)
        val EVERYTHING = ViewChange(everything = true, requests = true, agents = true)
    }
}

/** Told on any thread, one call at a time and in order. The first call after it was added gives the view there is. */
fun interface ThreadWatcher {
    fun changed(view: ThreadView, change: ViewChange)
}
