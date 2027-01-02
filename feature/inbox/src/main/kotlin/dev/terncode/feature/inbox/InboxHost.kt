package dev.terncode.feature.inbox

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.Scope
import dev.terncode.feature.inbox.model.SnoozeRule
import dev.terncode.feature.inbox.model.ThreadKey

/** Where the inbox can lead. The app shell knows what is behind each; the inbox depends on no other feature. */
sealed interface InboxTarget {
    /** [messageId]: a message search pick, which opens the thread at that message. */
    data class Thread(val key: ThreadKey, val messageId: String? = null) : InboxTarget
    data class NewThread(val project: RowProject?) : InboxTarget
    data object Usage : InboxTarget
    data object Settings : InboxTarget
    data object Appearance : InboxTarget
    data object HiddenModels : InboxTarget
    data object Archive : InboxTarget
    data object ScheduledTasks : InboxTarget
    data object Projects : InboxTarget
    data object AddProject : InboxTarget
    data object Triage : InboxTarget
    data object AddEnvironment : InboxTarget

    /** A link typed or pasted into the command bar, as the app recognised it ([InboxHost.pasted]). */
    data class Pasted(val text: String) : InboxTarget

    /** A tap on a row's pull request or issue: what it names, as T3's row opens it. */
    data class Badge(val key: ThreadKey, val kind: dev.terncode.feature.inbox.row.BadgeKind) : InboxTarget
}

/** A link the app knows what to do with: [title] says what, [kind] what it is. */
data class PastedLink(val title: String, val kind: String)

/** The app's part of a row's menu, each where T3 has it: [title] makes up a new one, [organize] moves it, [handOff] gives it away, [captain] makes it run others or go to one that does. */
class ThreadMenu(
    val rename: MenuItem? = null, val title: MenuItem? = null, val organize: List<MenuItem> = emptyList(),
    val handOff: List<MenuItem> = emptyList(), val autoSettle: MenuItem? = null, val captain: List<MenuItem> = emptyList(),
) {
    val all: List<MenuItem> get() = listOfNotNull(rename, title) + captain + organize + handOff + listOfNotNull(autoSettle)
}

/** The app shell, as the inbox sees it. */
@Stable
interface InboxHost {
    fun open(target: InboxTarget)

    /** Stands between the head and the list; nothing when there is nothing to say. */
    @Composable
    fun Notice(theme: Theme) = Unit

    /** A thread as a link that can be handed on. */
    fun linkOf(key: ThreadKey): String = ""

    /** What else the app can do with a thread from its row's menu (T3's row menu: rename, move, hand off…); [at]: where the menu was. */
    fun threadMenu(key: ThreadKey, at: Rect, context: android.content.Context): ThreadMenu = ThreadMenu()

    /** What the app makes of [text] when it is one link it knows (a pairing link, a thread); null for anything else. */
    fun pasted(text: String): PastedLink? = null

    /** The times the user has set for snoozing threads of a machine; empty for the usual ones. */
    fun snoozes(environmentId: String): List<SnoozeRule> = emptyList()

    /** The last searches of this phone, the newest first (T3 `threadSearchHistory`). */
    val recentSearches: List<String> get() = emptyList()

    /** Keeps [history] as the last searches. */
    fun keepSearches(history: List<String>) = Unit

    /** The machine and project the home list was last narrowed to (T3 `threadListFilters`). */
    val listFilter: dev.terncode.feature.inbox.model.ListFilter get() = dev.terncode.feature.inbox.model.ListFilter()

    /** Keeps [filter] for the next start. */
    fun keepFilter(filter: dev.terncode.feature.inbox.model.ListFilter) = Unit

    /** Whether Snoozed and Settled were left open. */
    val openFolds: Pair<Boolean, Boolean> get() = false to false

    fun keepFolds(snoozed: Boolean, settled: Boolean) = Unit

    /** Thread groups that were folded or opened (T3 `toggledThreadGroups`). */
    val toggledGroups: Set<String> get() = emptySet()

    fun keepGroups(toggled: Set<String>) = Unit

    /** Whether this phone may change threads of a machine; its groups cannot be edited else. */
    fun mayChange(environmentId: String): Boolean = true

    /** What the screen under the palette offers first, as T3's palette over a thread does; none for the inbox. */
    fun actions(): List<dev.terncode.feature.inbox.search.HostAction> = emptyList()

    /** The list of a scope other than threads. Loaded when it is first shown. */
    @Composable
    fun ScopeList(theme: Theme, scope: Scope)
}
