package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

/** What the inbox shows and what it asks for. The wiring to the sync core comes in a later task. */
interface InboxSource {
    val state: StateFlow<InboxState>

    /** Main thread. Returns at once; the result shows up in [state]. */
    fun dispatch(action: InboxAction)
}

@Immutable
class InboxState(
    val environments: List<InboxEnvironment> = emptyList(),
    /** The fullest limit of each kind of agent, in the order the machines list them. */
    val usage: List<UsageChip> = emptyList(),
    /** In the order they are shown; a section without rows may be missing. Rows of hidden machines are left out. */
    val sections: List<InboxSection> = emptyList(),
    val projects: List<RowProject> = emptyList(),
    /** The app is behind a server: the hairline runs. */
    val syncing: Boolean = false,
    val scopes: List<Scope> = Scope.entries,
    val messageHits: MessageHits? = null,
    val workingOpen: Boolean = true,
    val strains: List<Strain> = emptyList(),
    /** A machine has sent its threads since the app started: an empty list is then really empty. */
    val loaded: Boolean = true,
    /** New threads that have not reached their machine, and the new thread's draft: the list leads with them (T3 "Unsent"). */
    val unsent: List<UnsentTask> = emptyList(),
    /** A machine that is there checks in and its rows may be out of date: the header says "Syncing threads..." (T3 #51161). */
    val syncingThreads: Boolean = false,
    /** Machines with T3's Thread groups beta on (`threadGroupsEnabled`): only their rows stand in groups. */
    val groupsOn: Set<String> = emptySet(),
    /** The groups a thread can join, by name. */
    val groups: List<RowGroup> = emptyList(),
) {
    fun with(
        environments: List<InboxEnvironment> = this.environments,
        sections: List<InboxSection> = this.sections,
        syncing: Boolean = this.syncing,
        messageHits: MessageHits? = this.messageHits,
    ) = InboxState(environments, usage, sections, projects, syncing, scopes, messageHits, workingOpen, strains, loaded, unsent, syncingThreads, groupsOn, groups)

    /** What stands in place of rows when there are none to show. */
    val empty: HomeEmpty get() = homeEmpty(environments, loaded, projects.size, sections.any { it.total > 0 } || unsent.isNotEmpty())
}

/**
 * [total] counts what the server holds too; it can be more than [rows] (settled threads). [outlines]: each row's part of
 * its thread group, null where no row is grouped ([ThreadGroups]).
 */
@Immutable
data class InboxSection(val bucket: Bucket, val rows: List<InboxRow>, val total: Int = rows.size, val outlines: List<GroupOutline?>? = null)

enum class MachineKind {
    Desktop, Laptop, Cloud, Server, Linux;

    companion object {
        /** T3 `resolveEnvironmentMachineKind`'s words; what it does not know, and nothing, is a server. */
        fun of(wire: String?): MachineKind = when (wire) {
            "desktop", "mac-mini", "mac-studio" -> Desktop
            "laptop" -> Laptop
            "cloud" -> Cloud
            "linux" -> Linux
            else -> Server
        }
    }
}

enum class LinkStatus { Online, Connecting, Offline }

/**
 * [route] is LAN, Tailnet or Tunnel; [pingMs] is 0 while it is not measured; [seen] says when an offline machine was last
 * there. [problem]: why it is not there, in a few words; while it connects, why the last attempt ended. [behind]: it is there, and its rows are not all here.
 */
@Immutable
data class MachineLink(val status: LinkStatus, val route: String = "", val pingMs: Int = 0, val seen: String = "", val problem: String = "", val behind: Boolean = false) {
    val online: Boolean get() = status == LinkStatus.Online

    /** What its rows show is what it says now. */
    val live: Boolean get() = online && !behind
}

/** [tint] is the index of a colour of the theme's environment dots. [shown]: its threads are in the list. [isOn]: it may connect; off, it is only listed in the sheet. */
@Immutable
data class InboxEnvironment(
    val id: String,
    val name: String,
    val kind: MachineKind,
    val tint: Int,
    val link: MachineLink,
    val shown: Boolean = true,
    /** Pinned to the top of machine pickers (T3 #49354). */
    val pinned: Boolean = false,
    val isOn: Boolean = true,
)

/** An agent that takes much of a strained machine. [threadId] is empty when it serves several. */
@Immutable
data class HeavyAgent(val threadId: String, val title: String, val usage: String)

/** A machine on which work stalls. [kinds]: `memory`, `disk`, `cpu`, `io`, the worst first. [since] of each, or -1 where it is not told. */
@Immutable
data class Strain(val environmentId: String, val name: String, val kinds: List<String>, val since: Map<String, Long>, val words: List<String>, val agents: List<HeavyAgent>)

/** The tightest limit: `5h 62%`. [spoken] is the window in words, for example `5 hour limit`. */
@Immutable
data class UsageChip(val window: String, val percent: Int, val spoken: String, val driver: String = "")

/** What the list of the home screen is about. The command bar switches between the enabled ones. */
enum class Scope(val label: String) {
    Threads("Threads"),
    PullRequests("Pull requests"),
    Issues("Issues"),
    Workflows("Workflows"),
}

/**
 * Threads whose messages hold [query], best first. They follow the local results and never move them. [pending]: a machine
 * asked has not answered yet; [failed]: every machine asked failed, so no match says nothing (T3 `threadSearch`).
 */
@Immutable
data class MessageHits(val query: String, val threads: List<MessageHit>, val pending: Boolean = false, val failed: Boolean = false)

/** [row] is there for a thread that is older than what the inbox has. [snippet] is of the message [messageId], if the server says. */
@Immutable
data class MessageHit(val key: ThreadKey, val snippet: String = "", val row: InboxRow? = null, val messageId: String? = null, val rank: HitRank = HitRank())

/** How well the messages match (T3 `OrchestrationThreadSearchMatch`): [quality] from 0.3, inside a word, to 1.25, the words as typed. */
@Immutable
data class HitRank(val quality: Double = 1.0, val hits: Int = 1, val byUser: Boolean = false, val sentAt: String = "")

sealed interface InboxAction {
    /** An action on one thread that [Undo] can take back. */
    sealed interface OnThread : InboxAction {
        val key: ThreadKey
    }

    /** [seen] is the request as it was on the row: an answer never goes to a newer one, nor to one that says something else by now. */
    data class Allow(override val key: ThreadKey, val seen: RowRequest, val tap: Long) : OnThread
    data class Deny(override val key: ThreadKey, val seen: RowRequest, val tap: Long) : OnThread
    data class Settle(override val key: ThreadKey) : OnThread
    data class MoveToRecent(override val key: ThreadKey) : OnThread
    data class Snooze(override val key: ThreadKey, val until: Long) : OnThread
    data class Pin(override val key: ThreadKey, val on: Boolean) : OnThread
    data class MarkUnread(override val key: ThreadKey, val on: Boolean) : OnThread
    data class Archive(override val key: ThreadKey) : OnThread
    data class Delete(override val key: ThreadKey) : OnThread

    /** Into a group, or out of any. [seen]: the group it was in when the user chose; the machine refuses if it is another by now. */
    data class SetGroup(override val key: ThreadKey, val group: RowGroup?, val seen: RowGroup?) : OnThread

    /** Every thread of the group [was], listed or not, on every machine: it becomes [next], or no group when null. */
    data class EditGroup(val was: RowGroup, val next: RowGroup?) : InboxAction

    /** Takes back the last [action] on that thread. */
    data class Undo(val action: OnThread) : InboxAction

    /** An undo as T3 sends it ([planUndo]): the [steps] in order, the first one shown on the row at once. */
    data class Restore(val key: ThreadKey, val steps: List<UndoStep>) : InboxAction

    /** T3 `thread.title.regenerate`: the machine makes up a new title. From a selection. */
    data class RegenerateTitle(val key: ThreadKey) : InboxAction

    data object LoadOlderSettled : InboxAction

    /** The threads at work are folded or not: so it stays after a restart. */
    data class FoldWorking(val open: Boolean) : InboxAction
    data class ShowEnvironment(val id: String, val on: Boolean) : InboxAction

    /** The machine connects and its threads are listed, or neither. */
    data class SwitchEnvironment(val id: String, val on: Boolean) : InboxAction
    data class Reconnect(val id: String) : InboxAction

    /** The user has seen the thread as it was at [at] without opening it: T3's "Dismiss Woke" (`thread.visit`). */
    data class Visit(val key: ThreadKey, val at: Long) : InboxAction

    /** After the user said yes: a queued new thread is taken out of the outbox, a draft is discarded. [key] is [UnsentTask.key]. */
    data class DiscardUnsent(val key: String) : InboxAction

    /** Ask the machines for threads whose messages hold [query]; the answer is [InboxState.messageHits]. */
    data class SearchMessages(val query: String) : InboxAction
}
