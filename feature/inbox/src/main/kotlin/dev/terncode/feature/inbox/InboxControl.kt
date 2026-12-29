package dev.terncode.feature.inbox

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.bar.BarHandler
import dev.terncode.feature.inbox.bar.SearchState
import dev.terncode.feature.inbox.bar.icon
import dev.terncode.feature.inbox.list.InboxListState
import dev.terncode.feature.inbox.list.ListHandler
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxSection
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.ListFilter
import dev.terncode.feature.inbox.model.ListFilters
import dev.terncode.feature.inbox.model.Scope
import dev.terncode.feature.inbox.row.Warm
import dev.terncode.feature.inbox.row.machineIcon
import dev.terncode.feature.inbox.search.ActionResult
import dev.terncode.feature.inbox.search.CommandResult
import dev.terncode.feature.inbox.search.LinkResult
import dev.terncode.feature.inbox.search.ProjectResult
import dev.terncode.feature.inbox.search.SearchCommand
import dev.terncode.feature.inbox.search.SearchResult
import dev.terncode.feature.inbox.search.ThreadResult
import dev.terncode.feature.inbox.select.SelectLead
import dev.terncode.feature.inbox.select.Selecting
import dev.terncode.feature.inbox.sheet.EnvironmentsSheet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What of the inbox outlives its screen: where the rows come from, the scroll position, the open folds, the scope. */
@Stable
class InboxModel(val source: InboxSource, val host: InboxHost, scroll: LazyListState = LazyListState()) {
    /** The machine and project the home list is narrowed to. */
    var filter by mutableStateOf(host.listFilter)
        internal set
    val list = InboxListState(
        ListFilters.listed(source.state.value, filter, dev.terncode.feature.inbox.row.RowChoices.workingSection), scroll,
        snoozedOpen = host.openFolds.first, settledOpen = host.openFolds.second, groupsToggled = host.toggledGroups,
    )
    internal val search = SearchState(list, source, host)
    internal var scope by mutableStateOf(Scope.Threads)

    /** The bench build hears when the results of a query are there. */
    fun onSearchResults(heard: (query: String) -> Unit) {
        search.onFound = heard
    }
}

/** Any thread but the main one: shapes the rows of the first screen while the activity starts, then parses its icons. */
fun warmInbox(context: Context, state: InboxState) {
    Warm.run(context, firstRows(state.sections))
    warmFirstIcons()
}

/** The rows the first frame can show: those that are not folded, and the ones at work, which may be. */
internal fun firstRows(sections: List<InboxSection>): List<InboxRow> =
    sections.filter { it.bucket < Bucket.Snoozed }.flatMap { it.rows }.take(FIRST_SCREEN)

/** More than a screen of them. */
private const val FIRST_SCREEN = 14

/** Parsing costs the main thread 1.7 to 4.9 ms for twelve icons (T-0201, phone). One that is not done in time is parsed there. */
private fun warmFirstIcons() {
    for (i in listOf(Icons.Gear, Icons.Threads, Icons.Search, Icons.Compose, Icons.Claude, Icons.Codex)) i.warm()
    for (i in listOf(Icons.PullRequest, Icons.Merged, Icons.Gemini, Icons.LocalModel, Icons.ChevronDown)) i.warm()
}

@Composable
internal fun rememberInboxControl(theme: Theme, model: InboxModel, overlays: Overlays): InboxControl {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val haptics = LocalHapticFeedback.current
    val control = remember(model, overlays, scope) {
        // T3's light impact on every list action.
        val tick = { haptics.performHapticFeedback(HapticFeedbackType.ContextClick) }
        val actions = RowActions(model.source, model.host, overlays, context, tick)
        InboxControl(model, overlays, actions, scope, theme, Selecting(model.list, actions.triage, overlays, actions::snoozeItems, tick)).also {
            actions.selecting = it.selecting
            actions.selectable = { !it.search.open }
        }
    }
    SideEffect {
        control.theme = theme
        control.density = density
    }
    return control
}

/** Everything a tap in the inbox does, outside the rows. */
@Stable
internal class InboxControl(
    val model: InboxModel,
    private val overlays: Overlays,
    val actions: RowActions,
    private val coroutines: CoroutineScope,
    firstTheme: Theme,
    /** T3's selection of threads for one action on all of them (#49756). */
    val selecting: Selecting,
) : BarHandler, ListHandler {
    /** For the sheet, which is composed outside the screen. */
    var theme by mutableStateOf(firstTheme)
    var density = 1f
    val host: InboxHost get() = model.host
    val search: SearchState get() = model.search
    val scope: Scope get() = model.scope.takeIf { it in list.state.scopes } ?: Scope.Threads
    private val list: InboxListState get() = model.list

    /** Pixels, at rest. */
    var bandHeight = 0

    /** The bar's height with the command bar in it, and with the selection bar: the list makes room for the difference. */
    var bandRest by androidx.compose.runtime.mutableIntStateOf(0)
    var bandTall by androidx.compose.runtime.mutableIntStateOf(0)

    /** 0 to 1 after a switch; which way the new list comes in. */
    private val entered = Animatable(1f)
    private var side = 1f

    fun open(target: InboxTarget) = host.open(target)

    fun openEnvironments() {
        lateinit var close: () -> Unit
        val sheet = overlays.openSheet("Environments") {
            EnvironmentsSheet(theme, list, model.source) {
                close()
                open(InboxTarget.AddEnvironment)
            }
        }
        close = sheet::close
    }

    /** The list shows one machine or one project only. Read in composition. */
    fun filtered(): Boolean {
        val state = model.list.state
        val f = model.filter
        val machine = ListFilters.machine(state, f)
        return machine != null || ListFilters.projects(state, machine).any { it.key == f.projectKey }
    }

    override fun filter(at: Rect) = openFilter(at)

    /**
     * T3's home filter menu (`home-list-filter-menu.ts`): Select threads, then Environment and Project, each a menu of its
     * own with what is chosen under its name. Opens upwards from the bar's funnel.
     */
    fun openFilter(at: Rect) {
        val state = model.source.state.value
        val filter = model.filter
        val machine = ListFilters.machine(state, filter)
        val machines = ListFilters.machines(state)
        val projects = ListFilters.projects(state, machine)
        val project = filter.projectKey?.let { k -> projects.firstOrNull { it.key == k } }
        val items = buildList {
            if (!selecting.active && selecting.anyVisible) {
                add(MenuItem.Action("Select threads", lead = SelectLead) { selecting.start() })
                add(MenuItem.Line)
            }
            add(MenuItem.Action("Environment", machines.firstOrNull { it.id == machine }?.let { machineIcon(it.kind) } ?: Icons.Laptop, sub = machines.firstOrNull { it.id == machine }?.name ?: "All environments", selected = machine != null) {
                val choices = listOf(MenuItem.Action("All environments", sub = "Show threads from every environment", selected = machine == null) { setFilter(ListFilter(null, project?.key)) }) +
                    machines.map { m -> MenuItem.Action(m.name, machineIcon(m.kind), selected = m.id == machine) { setFilter(ListFilter(m.id, project?.key)) } }
                overlays.openMenu(at, choices, FilterPlace("Environment"))
            })
            if (projects.isNotEmpty()) add(MenuItem.Action("Project", Icons.Folder, sub = project?.name ?: "All projects", selected = project != null) {
                val choices = listOf(MenuItem.Action("All projects", sub = "Show threads from every project", selected = project == null) { setFilter(ListFilter(machine, null)) }) +
                    projects.map { p -> MenuItem.Action(p.name, selected = p.key == project?.key) { setFilter(ListFilter(machine, p.key)) } }
                overlays.openMenu(at, choices, FilterPlace("Project"))
            })
        }
        overlays.openMenu(at, items, FilterPlace(null))
    }

    @Suppress("FunctionName")
    private fun FilterPlace(head: String?) = MenuPlace(align = dev.terncode.design.overlay.MenuAlign.End, up = true, head = head)

    private fun setFilter(next: ListFilter) {
        if (next == model.filter) return
        // Another list: T3 ends the selection when the filter changes.
        selecting.cancel()
        model.filter = next
        host.keepFilter(next)
    }

    override fun nextScope() {
        val all = list.state.scopes
        if (all.size > 1) setScope(all[(all.indexOf(scope) + 1) % all.size])
    }

    override fun scopes(at: Rect) {
        val items = list.state.scopes.map { s -> MenuItem.Action(s.label, s.icon(), selected = s == scope) { setScope(s) } }
        overlays.openMenu(at, items, MenuPlace(up = true))
    }

    private fun setScope(next: Scope) {
        if (next == scope) return
        val all = list.state.scopes
        side = if (all.indexOf(next) > all.indexOf(scope)) 1f else -1f
        selecting.cancel()
        model.scope = next
        slideIn(side)
    }

    private fun slideIn(from: Float) {
        side = from
        coroutines.launch {
            entered.snapTo(0f)
            entered.animateTo(1f, tween(Motion.FADE_MS, easing = Motion.ease))
        }
    }

    /** A layer only while the list is coming in. */
    fun entering(): Modifier = Modifier.graphicsLayer {
        alpha = entered.value
        translationX = side * (1f - entered.value) * 20.dp.toPx()
    }

    override fun newThread() = open(InboxTarget.NewThread(null))

    override fun search() {
        selecting.cancel()
        search.start()
    }

    override fun closeSearch() {
        if (!search.open) return
        search.close()
        slideIn(0f)
    }

    override fun go() = search.go(::pick)

    fun pick(result: SearchResult) {
        search.close()
        when (result) {
            is ThreadResult -> open(InboxTarget.Thread(result.row.key, result.messageId.takeIf { result.fromMessages }))
            is ProjectResult -> open(InboxTarget.NewThread(result.project))
            is CommandResult -> command(result.command)
            is ActionResult -> result.action.run()
            is LinkResult -> open(InboxTarget.Pasted(result.text))
        }
    }

    private fun command(c: SearchCommand) = when (c) {
        SearchCommand.Usage -> open(InboxTarget.Usage)
        SearchCommand.Settings -> open(InboxTarget.Settings)
        SearchCommand.Appearance -> open(InboxTarget.Appearance)
        SearchCommand.HiddenModels -> open(InboxTarget.HiddenModels)
        SearchCommand.Projects -> open(InboxTarget.Projects)
        SearchCommand.AddProject -> open(InboxTarget.AddProject)
        SearchCommand.Triage -> open(InboxTarget.Triage)
        SearchCommand.Archive -> open(InboxTarget.Archive)
        SearchCommand.ScheduledTasks -> open(InboxTarget.ScheduledTasks)
        SearchCommand.NewThread -> open(InboxTarget.NewThread(null))
        SearchCommand.PullRequests -> setScope(Scope.PullRequests)
        SearchCommand.Environments -> openEnvironments()
    }

    /** An opened section comes up to 8 dp below the header. */
    override fun fold(bucket: Bucket) {
        val at = list.toggle(bucket)
        if (bucket == Bucket.Working) model.source.dispatch(InboxAction.FoldWorking(list.isOpen(bucket)))
        else host.keepFolds(list.isOpen(Bucket.Snoozed), list.isOpen(Bucket.Settled))
        if (at == null || bucket == Bucket.Working) return
        coroutines.launch { list.scroll.animateScrollToItem(at.index, ((at.gap - 8) * density).toInt()) }
    }

    override fun foldGroup(head: GroupHead) = host.keepGroups(list.toggleGroup(head))

    override fun addEnvironment() = open(InboxTarget.AddEnvironment)

    override fun loadOlder() {
        if (list.settledAll) model.source.dispatch(InboxAction.LoadOlderSettled)
        list.showMore()
    }
}
