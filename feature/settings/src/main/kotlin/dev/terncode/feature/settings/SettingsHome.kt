package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.TextField
import dev.terncode.design.components.divider
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.tokens.Theme

/** The pages of the settings. [words]: what else they are found by. */
enum class SettingsPage(val title: String, internal val icon: IconShape, internal val words: String) {
    Account("T3 account", Icons.User, "sign in out login connect clerk"),
    Machines("Machines", Icons.Laptop, "environments servers pair routes update version linked"),
    General("General", Icons.Gear, "last project new threads working section"),
    Appearance("Appearance", Icons.Sun, "color scheme colours theme dark light mode text font size display density code diffs math diagrams word wrap tool calls work log zen final answers usage limits show consumed used remaining quota percent bars compact rows"),
    Conversation("Chat", Icons.Thought, "follow-ups queue steer while the agent is running conversation attachments images resize downscale 2000px full resolution original size open threads at your last message opening position jump end"),
    Voice("Voice", Icons.Mic, "dictation microphone speech transcription model transcribe on this device bluetooth raw audio read aloud unload memory api key"),
    Notifications("Notifications", Icons.Bell, "push alerts background sound battery device notifications"),
    Keyboard("Keyboard", Icons.Keys, "enter return shortcuts hardware"),
    Storage("Storage on this phone", Icons.Box, "cache clear size"),
    Threads("Threads", Icons.Threads, "new worktree default permissions access response streaming auto-settle snooze usage limits auto-resume preview browser suggest next prompt tab complete autocomplete tools allowed"),
    SourceControl("Source control & issues", Icons.Branch, "github gitlab token pull merge clone issues tracker linear jira"),
    Worktrees("Worktrees", Icons.Fork, "submodules branch prefix naming start from remote branches"),
    Providers("Agents and accounts", Icons.Agents, "claude codex cursor opencode grok sign in login auth provider accounts install"),
    Maintenance("Maintenance", Icons.Server, "updates provider restart awake devices guest feedback reports"),
    Tools("Tools", Icons.Cube, "mcp servers sign in out oauth gateway connector"),
    Projects("Projects", Icons.Folder, "folder delete rename icon"),
    Tasks("Scheduled tasks", Icons.Calendar, "cron schedule recurring automations webhook"),
    Widgets("Home screen widgets", Icons.Phone, "agent widget launcher add"),
    Archive("Archive", Icons.Archive, "archived threads restore delete"),
    Linked("Linked machines", Icons.Link, "peer agents other"),
    Labs("Labs", Icons.Bolt, "beta experimental workflows thread groups fast worktree checkout clone cache background compaction delete old tool calls mcp gateway"),
    About("About", Icons.Info, "version licences unofficial notice"),
    Diagnostics("Diagnostics", Icons.Chart, "log startup crash report export"),
    Access("Who may come in", Icons.Shield, "approve devices preview tunnel phone"),
}

@Immutable
data class SettingsHomeState(val account: String, val machines: String)

/**
 * As T3's mobile app groups its settings (SettingsRouteScreen.tsx at a721f863). Storage and Diagnostics are under About,
 * Linked machines under Machines (2026-12-02, the user: too much was out in the open).
 */
private val Groups = listOf(
    "Connections" to listOf(SettingsPage.Account, SettingsPage.Machines),
    "" to listOf(SettingsPage.General, SettingsPage.Appearance, SettingsPage.Conversation, SettingsPage.Notifications, SettingsPage.Keyboard, SettingsPage.Voice),
    "Agents" to listOf(SettingsPage.Providers, SettingsPage.Threads, SettingsPage.Tools, SettingsPage.Tasks, SettingsPage.Widgets),
    "Code" to listOf(SettingsPage.Projects, SettingsPage.SourceControl, SettingsPage.Worktrees),
    " " to listOf(SettingsPage.Maintenance, SettingsPage.Labs, SettingsPage.About, SettingsPage.Archive),
)

@Composable
fun SettingsHome(theme: Theme, state: SettingsHomeState, hidden: Set<SettingsPage>, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    val query = rememberTextFieldState()
    val words = query.text.toString().trim().lowercase()
    val shown = remember(words, hidden) {
        // Pages that are not on the home page are found by their name too.
        val all = Groups + ("Found" to listOf(SettingsPage.Storage, SettingsPage.Diagnostics, SettingsPage.Linked, SettingsPage.Access))
        (if (words.isEmpty()) Groups else all).map { (title, pages) -> title to pages.filter { p -> p !in hidden && words.split(' ').all { it in p.title.lowercase() || it in p.words || it in title.lowercase() } } }.filter { it.second.isNotEmpty() }
    }
    Page(theme, "Settings", onBack) {
        item("find") { TextField(theme, query, "Find a setting", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Icons.Search) }
        if (shown.isEmpty()) item("none") { PageWords(theme, "No settings match “${query.text.toString().trim()}”.") }
        for ((title, pages) in shown) item(title) {
            Column {
                // A group without a name stands apart by room alone, as in T3's list.
                if (title.isNotBlank()) SectionHeader(theme, title, place = HeaderPlace.Group) else Spacer(Modifier.height(20.dp))
                CardGroup(theme) {
                    Column {
                        pages.forEachIndexed { i, p ->
                            val value = when (p) {
                                SettingsPage.Account -> state.account
                                SettingsPage.Machines -> state.machines
                                else -> null
                            }
                            ListRow(theme, p.title, if (i > 0) Modifier.divider(theme, 48.dp) else Modifier, p.icon, onClick = { onOpen(p) }) { OpensEnd(theme, value) }
                        }
                    }
                }
            }
        }
    }
}
