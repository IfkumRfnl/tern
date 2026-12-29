package dev.terncode.feature.inbox.rows

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import dev.terncode.design.page.paneWidth
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.PullState
import dev.terncode.feature.inbox.model.RowAnswer
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowMarks
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowPull
import dev.terncode.feature.inbox.model.RowStatus
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.row.BadgeKind
import dev.terncode.feature.inbox.row.Machine
import dev.terncode.feature.inbox.row.RowChoices
import dev.terncode.feature.inbox.row.RowContext
import dev.terncode.feature.inbox.row.RowHandler
import dev.terncode.feature.inbox.row.RowPainter
import dev.terncode.feature.inbox.row.RowShapes
import dev.terncode.feature.inbox.row.RowStyle
import dev.terncode.feature.inbox.row.ThreadRowBody
import dev.terncode.feature.inbox.row.Ticker
import kotlin.random.Random

/** Made-up threads, drawn by the list's own rows as they are set now. Nothing on them can be tapped. */
@Composable
internal fun RowsPreview(theme: Theme, seed: Int?) {
    val density = LocalDensity.current
    val res = LocalResources.current
    val width = paneWidth()
    val compact = RowChoices.compact
    val layout = RowChoices.layout
    val style = remember(density, width, res, compact, layout) { RowStyle(res, density, width, compact, false, layout) }
    val still = remember { mutableStateOf(false) }
    val rows = remember(seed) { System.currentTimeMillis().let { if (seed == null) samples(it) else mixed(it, Random(seed)) } }
    val ctx = remember(theme, style) { RowContext(RowPainter(theme, style), RowShapes(style), Ticker(), Untouched, SampleMachines, still) }
    Column(Modifier.clearAndSetSemantics { contentDescription = "Sample threads" }) {
        rows.forEachIndexed { i, row -> ThreadRowBody(row, ctx, 0f, line = i > 0) }
    }
}

private object Untouched : RowHandler {
    override fun open(row: InboxRow) = Unit
    override fun menu(row: InboxRow, at: Rect) = Unit
    override fun allow(row: InboxRow) = Unit
    override fun deny(row: InboxRow) = Unit
    override fun badge(row: InboxRow, kind: BadgeKind) = Unit
    override fun primary(row: InboxRow) = Unit
    override fun snoozeMenu(row: InboxRow, at: Rect) = Unit
    override fun answer(row: InboxRow) = RowAnswer()
}

private val SampleMachines = mapOf("a" to Machine("Workstation", 0, online = true, live = true, MachineKind.Desktop), "b" to Machine("Studio", 1, online = true, live = true, MachineKind.Laptop))

private fun samples(now: Long): List<InboxRow> {
    val shop = RowProject("a", "shop", "Shop", "S", 1)
    val notes = RowProject("b", "notes", "Notes", "N", 4)
    fun row(id: String, project: RowProject, title: String, ago: Long, marks: RowMarks, status: RowStatus? = null, unread: Boolean = false) = InboxRow(
        ThreadKey(project.environmentId, id), project, title, RowPlace(Bucket.Recent, now - ago, unread = unread), RowTime(now - ago), RowLine(LineKind.Plain, ""), marks, null, status,
    )
    return listOf(
        row("1", shop, "Add workflows to the phone app", 3 * MINUTE, RowMarks(ProviderMark.Claude, branch = "workflows", subagents = 2), RowStatus(RowStatusKind.Working, now - 3 * MINUTE)),
        row("2", notes, "Fix the search box losing its words when the list is narrowed", 18 * MINUTE, RowMarks(ProviderMark.Codex, RowPull(412, PullState.Open), "search-words", issue = "#41"), unread = true),
        row("3", shop, "Tidy up the release notes", 26 * 60 * MINUTE, RowMarks(ProviderMark.Claude, RowPull(398, PullState.Merged), "notes")),
    )
}

/** T3 `randomSpecs` (threadRowPreviewThreads.ts at bd8b92385, MIT, see NOTICE): threads a layout was not tuned for. */
private fun mixed(now: Long, random: Random): List<InboxRow> {
    val projects = listOf(RowProject("a", "shop", "Shop", "S", 1), RowProject("b", "notes", "Notes", "N", 4))
    return TITLES.shuffled(random).take(MIXED).mapIndexed { i, title ->
        val project = projects[if (random.nextFloat() < 0.6f) 0 else 1]
        val status = STATUSES.random(random)
        val runs = status == RowStatusKind.Working || status == RowStatusKind.Approval || status == RowStatusKind.Input
        // A run in progress began minutes ago; anything else may be days old.
        val at = now - (if (runs) 1 + random.nextInt(45) else 2 + random.nextInt(4000)) * MINUTE
        val marks = RowMarks(
            if (random.nextBoolean()) ProviderMark.Claude else ProviderMark.Codex,
            if (random.nextBoolean()) RowPull(100 + random.nextInt(900), PULLS.random(random)) else null,
            if (random.nextFloat() < 0.7f) BRANCHES.random(random) else null,
            if (random.nextFloat() < 0.4f) "#${41 + random.nextInt(9)}" else null,
            if (status == RowStatusKind.Working) random.nextInt(4) else 0,
        )
        InboxRow(ThreadKey(project.environmentId, "mixed$i"), project, title, RowPlace(Bucket.Recent, at, unread = random.nextFloat() < 0.3f), RowTime(at), RowLine(LineKind.Plain, ""), marks, null, status?.let { RowStatus(it, at) })
    }
}

private const val MIXED = 5
private val TITLES = listOf(
    "Add workflows to the phone app", "Quick question about the sidebar", "Fix the flaky deploy check", "Rename the settings sections", "Speed up the build cache",
    "Review the onboarding copy", "Upgrade the editor to the new API", "Find out why the sidebar jumps when the window is resized in split view",
)
private val BRANCHES = listOf("workflows", "fix/deploy-check", "settings-rename", "build-cache", "fix/sidebar-jumps-when-the-window-is-resized-in-split-view")
private val PULLS = listOf(PullState.Open, PullState.Open, PullState.Draft, PullState.Merged, PullState.Closed)
private val STATUSES = listOf(RowStatusKind.Working, RowStatusKind.Approval, RowStatusKind.Input, null, null, null)

private const val MINUTE = 60_000L
