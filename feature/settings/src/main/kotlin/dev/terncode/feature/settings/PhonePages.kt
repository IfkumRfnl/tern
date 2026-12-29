package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.Text
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.AccentChoice
import dev.terncode.design.tokens.PhoneAccent
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** How large everything is drawn, beside the phone's own setting. */
enum class DisplaySize(val scale: Float) { Compact(0.9f), Default(1f), Large(1.1f) }

/** Only the words. */
enum class TextScale(val scale: Float) { Small(0.92f), Default(1f), Large(1.12f), Larger(1.25f) }

/** What the user set on this phone. */
@Immutable
data class Prefs(
    val theme: ThemeMode = ThemeMode.System,
    val display: DisplaySize = DisplaySize.Default,
    val text: TextScale = TextScale.Default,
    /** A message that is sent while the agent works goes into the turn; else it waits for its end. */
    val steers: Boolean = true,
    val lastProject: Boolean = true,
    /** The enter key of a hardware keyboard sends. */
    val enterSends: Boolean = true,
    val workLog: Boolean = true,
    val voice: String = "",
    val terminalText: Float = 12f,
    val voiceLanguage: String = "auto",
    val accent: AccentChoice = AccentChoice.Blue,
    val codeText: Float = 1f,
    val wraps: Boolean = false,
    val draws: Boolean = true,
    /** The name of a `ToolVisibility`. */
    val tools: String = "All",
    val compactRows: Boolean = false,
    /** Threads at work in a section of their own (T3 "Working section"). */
    val workingSection: Boolean = true,
    /** The thread rows as they were arranged, as T3 writes it (empty: the usual), and when (ISO). */
    val rowLayout: String = "",
    val rowLayoutSetAt: String = "",
    /** The two buttons of a swiped thread row, as the inbox names them. */
    val swipes: String = "",
    val groupTint: Boolean = false,
    /** Names of scopes that the command bar leaves out. */
    val hiddenScopes: Set<String> = emptySet(),
    /** Warnings that were put away. */
    val hiddenStrains: List<String> = emptyList(),
    /** The composer has a microphone (T3 `dictationEnabled`). */
    val dictates: Boolean = true,
    /** Bars of limits fill with what is used (T3 `usageLimitsShowUsed`). */
    val limitsUsed: Boolean = false,
    /** The words on top of Labs were put away (T3 `labsWarningAccepted`). */
    val labsSeen: Boolean = false,
    /** Saved filters of lists: `pulls` or `issues`, a name, the filter. */
    val views: List<Triple<String, String, String>> = emptyList(),
    /** Large pictures go up smaller (T3 `resizeImageAttachments`). */
    val resizesImages: Boolean = true,
    /** A thread opens at the user's last message (T3 `openThreadsAtLastUserMessage`). */
    val opensAtLast: Boolean = false,
    /** The phone ticks while a reply is written. */
    val streamTicks: Boolean = false,
    /** The order of microphones, and how replies are read aloud, as feature:voice writes them (empty: as T3 starts). */
    val microphones: String = "",
    val readAloud: String = "",
    /** Recordings go to models that hear (T3 `rawAudioEnabled`): `on`, `off`, or empty while the user was never told of it. */
    val rawAudio: String = "",
    /** Notifications while the app is away, and only those that need the user (T3 "Only when a thread needs you"). */
    val notifies: Boolean = false,
    val notifiesNeedsOnly: Boolean = false,
    /** The app looks for its own new versions, and the one whose notice was put away. */
    val updates: Boolean = true,
    val hiddenUpdate: String = "",
)

interface PrefsSource {
    val prefs: StateFlow<Prefs>
    fun change(f: (Prefs) -> Prefs)
}

@Composable
private fun Group(theme: Theme, title: String, rows: List<@Composable (divided: Boolean) -> Unit>) = Column {
    if (title.isNotEmpty()) SectionHeader(theme, title, place = HeaderPlace.Group)
    CardGroup(theme, if (title.isEmpty()) Modifier.padding(top = 12.dp) else Modifier) { Column { rows.forEachIndexed { i, row -> row(i > 0) } } }
}

@Composable
private fun <T> Segments(theme: Theme, title: String, all: List<T>, now: T, label: (T) -> String, onPick: (T) -> Unit) = Column(Modifier.padding(horizontal = 16.dp)) {
    Text(title, Type.labelS, theme.text.secondary, Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp))
    Segmented(theme, remember(all) { all.map { Segment(label(it)) } }, all.indexOf(now), title) { onPick(all[it]) }
}

@Composable
fun AppearancePage(theme: Theme, source: PrefsSource, scopes: List<String>, onBack: () -> Unit, onRows: (() -> Unit)? = null) {
    val p by source.prefs.collectAsState()
    Page(theme, "Appearance", onBack) {
        item { Segments(theme, "Theme", ThemeMode.entries, p.theme, { it.name }) { m -> source.change { it.copy(theme = m) } } }
        item { Segments(theme, "Display size", DisplaySize.entries, p.display, { it.name }) { d -> source.change { it.copy(display = d) } } }
        item { PageWords(theme, "Everything, not only words. Compact shows more at once.") }
        item { Segments(theme, "Text size", TextScale.entries, p.text, { it.name }) { t -> source.change { it.copy(text = t) } } }
        item { PageWords(theme, "On top of the phone's own text size.") }
        item { Accents(theme, p.accent) { a -> source.change { it.copy(accent = a) } } }
        // T3 has it here, as "Tool calls in chat".
        item { Segments(theme, "Work of the agent in a thread", Tools, p.tools, { t -> t }) { t -> source.change { it.copy(tools = t) } } }
        item { PageWords(theme, "Commands, edits and searches. Failed keeps those that failed; Answers leaves only the last words of each turn. Approvals, questions and errors always show. It counts from the next time a thread is opened.") }
        item {
            Group(theme, "Code", listOf(
                { d -> SettingRow(theme, "Size of code", "In threads", d) { for ((scale, label) in CodeSizes) Chip(theme, label, tone = if (p.codeText == scale) ChipTone.Accent else ChipTone.Plain) { source.change { it.copy(codeText = scale) } } } },
                { d -> SettingRow(theme, "Wrap long lines", "Else they are scrolled", d) { Toggle(theme, p.wraps, "Wrap long lines") { on -> source.change { it.copy(wraps = on) } } } },
                { d -> SettingRow(theme, "Draw diagrams and formulas", "Else their source stands there", d) { Toggle(theme, p.draws, "Draw diagrams and formulas") { on -> source.change { it.copy(draws = on) } } } },
            ))
        }
        item {
            Group(theme, "Usage", listOf({ d ->
                SettingRow(theme, "Show usage consumed", "Fill usage limit bars from 0% to 100% used instead of draining the remaining allowance.", d) { Toggle(theme, p.limitsUsed, "Show usage consumed") { on -> source.change { it.copy(limitsUsed = on) } } }
            }))
        }
        item {
            Group(theme, "Inbox", listOfNotNull<@Composable (Boolean) -> Unit>(
                onRows?.let { open -> { d -> SettingRow(theme, "Thread rows", "What they show, swipe actions and group colours", d, onClick = open) { androidx.compose.foundation.layout.Row { OpensEnd(theme) } } } },
                { d -> SettingRow(theme, "Compact rows", "More threads at once", d) { Toggle(theme, p.compactRows, "Compact rows") { on -> source.change { it.copy(compactRows = on) } } } },
            ) + scopes.map<String, @Composable (Boolean) -> Unit> { s -> { d -> SettingRow(theme, s, "In the command bar", d) { Toggle(theme, s !in p.hiddenScopes, s) { on -> source.change { it.copy(hiddenScopes = if (on) it.hiddenScopes - s else it.hiddenScopes + s) } } } } })
        }
    }
}

private val CodeSizes = listOf(0.85f to "S", 1f to "M", 1.15f to "L", 1.3f to "XL")
private val Tools = listOf("All", "Failed", "None", "Answers")

private val AccentChoice.label get() = if (this == AccentChoice.Phone) "Colours of the phone" else name

@Composable
private fun Accents(theme: Theme, now: AccentChoice, onPick: (AccentChoice) -> Unit) = Column(Modifier.padding(horizontal = 16.dp)) {
    Text("Accent", Type.labelS, theme.text.secondary, Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp))
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        // The phone's own colours only where Android makes them.
        for (a in AccentChoice.entries.filter { it != AccentChoice.Phone || PhoneAccent.isPossible }) {
            val color = (if (theme.dark) a.dark else a.light).accent.base
            val ring = theme.text.primary
            Box(
                Modifier.weight(1f).height(44.dp).tap(theme, label = a.label) { onPick(a) }.semantics {
                    contentDescription = a.label
                    selected = a == now
                }.drawBehind {
                    drawCircle(color, 13.dp.toPx())
                    if (a == now) drawCircle(ring, 18.dp.toPx(), style = Stroke(2.dp.toPx()))
                },
            )
        }
    }
}

@Composable
fun ConversationPage(theme: Theme, source: PrefsSource, onBack: () -> Unit) {
    val p by source.prefs.collectAsState()
    Page(theme, "Chat", onBack) {
        item { Segments(theme, "While the agent works, a new message", listOf(true, false), p.steers, { if (it) "Goes into the turn" else "Waits for its end" }) { s -> source.change { it.copy(steers = s) } } }
        item { PageWords(theme, "A long press on the send button offers the other way once. Agents that cannot be steered always wait.") }
        item {
            Group(theme, "Opening threads", listOf({ d ->
                SettingRow(theme, "Open threads at your last message", "Show your last message at the top with the reply below it, instead of jumping to the end.", d) { Toggle(theme, p.opensAtLast, "Open threads at your last message") { on -> source.change { it.copy(opensAtLast = on) } } }
                SettingRow(theme, "Streaming haptics", "Vibrate while replies stream in.", d) { Toggle(theme, p.streamTicks, "Streaming haptics") { on -> source.change { it.copy(streamTicks = on) } } }
            }))
        }
        item {
            Group(theme, "Attachments", listOf({ d ->
                SettingRow(theme, "Resize images", "Large pictures are made smaller before they go up", d) { Toggle(theme, p.resizesImages, "Resize images") { on -> source.change { it.copy(resizesImages = on) } } }
            }))
        }
    }
}

@Composable
fun GeneralPage(theme: Theme, source: PrefsSource, onBack: () -> Unit) {
    val p by source.prefs.collectAsState()
    Page(theme, "General", onBack) {
        item {
            Group(theme, "New threads", listOf({ d ->
                SettingRow(theme, "Start in the last project", "The one you used last on this phone", d) { Toggle(theme, p.lastProject, "Start in the last project") { on -> source.change { it.copy(lastProject = on) } } }
            }))
        }
        item {
            Group(theme, "Inbox", listOf({ d ->
                SettingRow(theme, "Working section", "", d) { Toggle(theme, p.workingSection, "Working section") { on -> source.change { it.copy(workingSection = on) } } }
            }))
        }
        item {
            PageWords(theme, "Fold working and monitoring threads into a Working section. They return to the top of the list when they need you. Off, they stay in the list, ordered by time.")
        }
    }
}

@Composable
fun KeyboardPage(theme: Theme, source: PrefsSource, onBack: () -> Unit) {
    val p by source.prefs.collectAsState()
    Page(theme, "Keyboard", onBack) {
        item {
            Group(theme, "A keyboard with keys", listOf({ d ->
                SettingRow(theme, "Enter sends", if (p.enterSends) "Shift and Enter makes a new line" else "Ctrl and Enter sends", d) { Toggle(theme, p.enterSends, "Enter sends") { on -> source.change { it.copy(enterSends = on) } } }
            }))
        }
        item { SectionHeader(theme, "Shortcuts", place = HeaderPlace.Group) }
        item { CardGroup(theme) { Column { Shortcuts.forEachIndexed { i, (keys, what) -> SettingRow(theme, what, "", i > 0) { Text(keys, Type.codeS, theme.text.secondary) } } } } }
    }
}

/** What the window does with keys, and what the page says about it. */
val Shortcuts = listOf(
    "Ctrl K" to "Search and commands", "Ctrl N" to "New thread", "Ctrl ," to "Settings", "Ctrl [" to "Back", "Ctrl ." to "Stop the agent", "Ctrl 1…9" to "That thread of the list",
    "Ctrl Shift ]" to "Next thread", "Ctrl Shift [" to "Thread before", "Ctrl Shift E" to "Files", "Ctrl Shift T" to "Terminal", "Ctrl Shift D" to "Changes", "Ctrl Shift C" to "Copy the thread's link",
)

/** A part of what the app keeps. [clear] null: it cannot be cleared by itself. */
class StoredPart(val title: String, val about: String, val bytes: suspend () -> Long, val clear: (suspend () -> Unit)?)

@Composable
fun StoragePage(theme: Theme, parts: List<StoredPart>, onBack: () -> Unit) {
    var sizes by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    val scope = rememberCoroutineScope()
    suspend fun look() {
        sizes = parts.associate { it.title to it.bytes() }
    }
    LaunchedEffect(Unit) { look() }
    Page(theme, "Storage on this phone", onBack) {
        item {
            Group(theme, "", parts.map { part ->
                { d ->
                    SettingRow(theme, part.title, part.about, d) {
                        Text(sizes[part.title]?.let(::bytes).orEmpty(), Type.labelM, theme.text.secondary, maxLines = 1)
                        part.clear?.let { clear ->
                            Button(theme, "Clear", small = true, enabled = (sizes[part.title] ?: 0) > 0) {
                                scope.launch {
                                    clear()
                                    look()
                                }
                            }
                        }
                    }
                }
            })
        }
        item { PageWords(theme, "What is cleared comes again from your machines when it is needed. Drafts, sign-ins and messages that wait are not in here.") }
    }
}

fun bytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1 shl 20 -> "${n / 1024} KB"
    n < 10 shl 20 -> "%.1f MB".format(java.util.Locale.ENGLISH, n / 1048576.0)
    n < 1L shl 30 -> "${n shr 20} MB"
    else -> "%.1f GB".format(java.util.Locale.ENGLISH, n / 1073741824.0)
}

/** What the page About says of the app's own new versions. [source]: where they and the code are. */
class UpdateLine(val words: String, val action: String, val enabled: Boolean, val automatic: Boolean, val source: String, val onAction: () -> Unit, val onAutomatic: (Boolean) -> Unit)

/** [licences]: name and text, read when it is opened. */
@Composable
fun AboutPage(theme: Theme, version: String, update: UpdateLine?, onLicences: () -> Unit, onLink: (String) -> Unit, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) = Page(theme, "About", onBack) {
    item { PageWords(theme, "Tern Code $version. An unofficial client for T3 Code, made independently. It is not made, endorsed or supported by T3.") }
    if (update != null) item {
        Group(theme, "Updates", listOf(
            { d -> SettingRow(theme, "New versions", update.words, d) { Button(theme, update.action, small = true, enabled = update.enabled, onClick = update.onAction) } },
            { d -> SettingRow(theme, "Update by itself", "Looks for new versions, gets them on Wi-Fi and installs them while you are away", d) { Toggle(theme, update.automatic, "Update by itself", onChange = update.onAutomatic) } },
            { d -> ListRow(theme, "Source code", if (d) Modifier.divider(theme, 48.dp) else Modifier, Icons.Link, "On GitHub", onClick = { onLink(update.source) }) { OpensEnd(theme) } },
        ))
    }
    item {
        Group(theme, "", listOf(
            { d -> ListRow(theme, SettingsPage.Storage.title, if (d) Modifier.divider(theme, 48.dp) else Modifier, SettingsPage.Storage.icon, onClick = { onOpen(SettingsPage.Storage) }) { OpensEnd(theme) } },
            { d -> ListRow(theme, SettingsPage.Diagnostics.title, if (d) Modifier.divider(theme, 48.dp) else Modifier, SettingsPage.Diagnostics.icon, onClick = { onOpen(SettingsPage.Diagnostics) }) { OpensEnd(theme) } },
        ))
    }
    item {
        Group(theme, "", listOf(
            { d -> ListRow(theme, "Open-source licences", if (d) Modifier.divider(theme, 48.dp) else Modifier, Icons.File, onClick = onLicences) { OpensEnd(theme) } },
            { d -> ListRow(theme, "T3 Code", if (d) Modifier.divider(theme, 48.dp) else Modifier, Icons.Link, "The program on your machines", onClick = { onLink("https://t3.codes") }) { OpensEnd(theme) } },
            { d -> ListRow(theme, "T3's terms and privacy", if (d) Modifier.divider(theme, 48.dp) else Modifier, Icons.Link, "For T3's account and connections", onClick = { onLink("https://t3.codes/legal") }) { OpensEnd(theme) } },
        ))
    }
    item { PageWords(theme, "What the app sends goes to your own machines and, when you are signed in, to T3's account and connection services. ${if (update != null) "It asks GitHub for new versions of itself. " else ""}It has no analytics and reports nothing about you to anybody.") }
}

@Composable
fun LicencesPage(theme: Theme, text: String, onBack: () -> Unit) {
    val parts = remember(text) { text.split("\n\n").filter { it.isNotBlank() } }
    Page(theme, "Licences", onBack) {
        items(parts) { SelectionContainer { Text(it.trim(), Type.labelM, theme.text.secondary, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) } }
    }
}

/** What happened on this phone, by its kind: nothing of a thread is in it. */
@Composable
fun DiagnosticsPage(theme: Theme, lines: List<String>, app: String, crashes: List<AppCrash>?, onShare: (String) -> Unit, onBack: () -> Unit) = Page(theme, "Diagnostics", onBack) {
    item { PageWords(theme, "Kept on this phone only, until you share it yourself.") }
    crashes(theme, app, crashes)
    item { SectionHeader(theme, "What went wrong", place = HeaderPlace.Group) }
    item {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            Button(theme, "Share", icon = Icons.Share, small = true, enabled = lines.isNotEmpty()) { onShare(lines.joinToString("\n")) }
        }
    }
    if (lines.isEmpty()) item { PageWords(theme, "Nothing went wrong lately.") }
    items(lines.asReversed()) { Text(it, Type.codeS, theme.text.secondary, Modifier.padding(horizontal = 20.dp, vertical = 3.dp)) }
}
