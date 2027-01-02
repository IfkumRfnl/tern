// The order of the floating status follows T3 Code apps/mobile/src/features/threads/ThreadDetailScreen.tsx
// (floatingStatus) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

/**
 * What the composer's first row says: one status (a child that asks, or the goal); and the turn's agents with the cards
 * their sheet lists, at work first. The agents take no room there: a line of the feed tells of them ([TurnAgents.line]).
 */
data class ThreadBars(
    val child: ChildInputBar? = null,
    val goal: GoalBar? = null,
    val agents: AgentsPill? = null,
    val roster: List<AgentCard> = emptyList(),
    /** The thread's own request has the place of the status. */
    val asking: Boolean = false,
    /** Background work and the thread's snooze or settling, each with its action ([Lifecycle]). */
    val lines: List<StatusLine> = emptyList(),
    /** What the background lines count, as their sheet lists it. */
    val background: BackgroundList = BackgroundList(),
    /** Why the machine is not reached (T3 `connectionFloatingStatus`); a tap reconnects. Before every other status. */
    val connection: String? = null,
    /** A Pi extension's statuses (T3 `extensionStatus`), when nothing else has the place. */
    val extension: ExtensionBar? = null,
    /** The captain that runs this thread, when nothing else has the place. */
    val captain: CaptainBar? = null,
    /** The thread is a captain: its agents are threads, with a page of their own. */
    val isCaptain: Boolean = false,
) {
    val isEmpty: Boolean get() = child == null && goal == null && connection == null && extension == null && captain == null
}

/** [canLeave]: the user may take the thread back from it. */
data class CaptainBar(val environmentId: String, val threadId: String, val title: String, val canLeave: Boolean)

/** "Pi · a · b"; [whole] each status in a paragraph of its own, for the tap. */
data class ExtensionBar(val label: String, val whole: String) {
    companion object {
        fun of(texts: List<String>): ExtensionBar? = if (texts.isEmpty()) null else ExtensionBar("Pi · " + texts.joinToString(" · "), texts.joinToString("\n\n"))
    }
}

/** [words] as T3's pill says them; [orders] the buttons beside them. */
data class GoalBar(val words: GoalWords, val orders: List<GoalOrder>) {
    /** `${title}: ${objective}`. */
    val spoken: String get() = "${words.title}: ${words.objective}"
}

/** What the bars are made of; the app gathers it. */
class BarInputs(
    val goal: Goal?,
    /** The driver of the thread's provider, for what its goal allows. */
    val driver: String?,
    /** The thread runs: Resume waits. */
    val busy: Boolean,
    /** A Stop was asked for: the run strip says so, nothing else does. */
    val stopping: Boolean,
    /** The thread itself asks something: its card has the place. */
    val asking: Boolean,
    val children: List<AskingChild>,
    val agents: AgentsPill?,
    val roster: List<AgentCard>,
    val connection: String? = null,
    val extension: ExtensionBar? = null,
    val captain: CaptainBar? = null,
)

object Bars {
    /**
     * One status at most, as T3 chooses it: the connection, Stop, then the thread's own request, then a child that asks,
     * then the goal, then a Pi extension's, then the captain that runs the thread.
     */
    fun of(input: BarInputs): ThreadBars {
        if (input.connection != null) return ThreadBars(agents = input.agents, roster = input.roster, asking = input.asking, connection = input.connection)
        val quiet = input.stopping || input.asking
        val child = if (quiet) null else ChildInputs.bar(input.children)
        val goal = if (quiet || child != null) null else input.goal?.let { g ->
            val words = Goals.present(g, working = false)
            GoalBar(words, Goals.orders(words, input.driver, input.busy))
        }
        val extension = if (quiet || child != null || goal != null) null else input.extension
        val captain = if (quiet || child != null || goal != null || extension != null) null else input.captain
        return ThreadBars(child, goal, input.agents, input.roster, input.asking, extension = extension, captain = captain)
    }
}
