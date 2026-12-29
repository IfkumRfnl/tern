package dev.terncode.design.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.SegmentedSize
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.divider
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.Tern
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.ToastAction
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.design.tokens.Type

/** The top of the prototype's settings screen, for a side by side look. */
@Composable
internal fun SettingsPage(theme: Theme, mode: ThemeMode, onMode: (ThemeMode) -> Unit, onBack: () -> Unit) {
    val scroll = rememberScrollState()
    var follow by remember { mutableIntStateOf(0) }
    var text by remember { mutableIntStateOf(1) }
    var code by remember { mutableIntStateOf(1) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TopBar(theme, "Settings", line = { scroll.value > 4 }, onBack = onBack)
        Column(Modifier.verticalScroll(scroll).padding(bottom = 24.dp)) {
            Account(theme)
            SectionHeader(theme, "Appearance", place = HeaderPlace.Group)
            CardGroup(theme) {
                Inline(theme, "Theme", Icons.Sun, ModeSegments, ThemeMode.entries.indexOf(mode), Modifier) { onMode(ThemeMode.entries[it]) }
                Inline(theme, "Text size", Icons.TextSize, Sizes, text, Modifier.divider(theme, 48.dp)) { text = it }
                Inline(theme, "Code size", Icons.Terminal, CodeSizes, code, Modifier.divider(theme, 48.dp)) { code = it }
            }
            SectionHeader(theme, "Threads", place = HeaderPlace.Group)
            CardGroup(theme) {
                Column(Modifier.padding(start = 16.dp, top = 10.dp, end = 12.dp, bottom = 12.dp)) {
                    Row(Modifier.height(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Icon(Icons.Queue, theme.text.secondary)
                        Text("Sending during a run", Type.bodyM, theme.text.primary)
                    }
                    Spacer(Modifier.height(14.dp))
                    Segmented(theme, Follow, follow, "Sending during a run") { follow = it }
                }
                Switched(theme, "Notify when needed", Icons.Bell, Modifier.divider(theme, 48.dp))
            }
            SectionHeader(theme, "Inbox scopes", place = HeaderPlace.Group)
            CardGroup(theme) {
                Switched(theme, "Threads", Icons.Threads, Modifier, "Always on", false)
                Switched(theme, "Pull requests", Icons.PullRequest, Modifier.divider(theme, 48.dp))
                Switched(theme, "Issues", Icons.Issue, Modifier.divider(theme, 48.dp))
                Switched(theme, "Workflows", Icons.Workflow, Modifier.divider(theme, 48.dp))
            }
        }
    }
}

private val ModeSegments = listOf(Segment("System"), Segment("Dark"), Segment("Light"))
private val Sizes = listOf(Segment("Small"), Segment("Default"), Segment("Large"))
private val CodeSizes = listOf(Segment("12"), Segment("13"), Segment("14"))
private val Follow = listOf(Segment("Queue"), Segment("Steer"))
private val BigLetter = Type.ui(18f, 18f, 600, -0.2f)

@Composable
private fun Account(theme: Theme) {
    val c = theme.marks.avatar[5]
    Row(
        Modifier.padding(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 4.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).surface(c.fill, radius = Radius.menuItem), Alignment.Center) { Text("M", BigLetter, c.letter) }
        Column {
            Text("Mira Okafor", Type.titleM, theme.text.primary)
            Text("mira@example.com", Type.labelM, theme.text.secondary)
        }
    }
}

@Composable
private fun Inline(
    theme: Theme,
    title: String,
    icon: IconShape,
    options: List<Segment>,
    at: Int,
    modifier: Modifier,
    onPick: (Int) -> Unit,
) {
    Row(
        modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp).padding(start = 16.dp, top = 6.dp, end = 12.dp, bottom = 6.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Icon(icon, theme.text.secondary)
        Text(title, Type.bodyM, theme.text.primary)
        Spacer(Modifier.weight(1f))
        Segmented(theme, options, at, title, Modifier.width(212.dp), SegmentedSize.Small, onPick = onPick)
    }
}

@Composable
private fun Switched(theme: Theme, title: String, icon: IconShape, modifier: Modifier, sub: String? = null, enabled: Boolean = true) {
    var on by remember { mutableStateOf(true) }
    ListRow(theme, title, modifier, icon, sub) { Toggle(theme, on, title, enabled = enabled) { on = it } }
}

/** The form of the prototype's sign-in screen. Nothing typed here goes anywhere. */
@Composable
internal fun SignInPage(theme: Theme) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp)) {
        Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) { Tern(theme.accent.text, size = 96.dp) }
        Text("Sign in to Tern Code", Type.titleL, theme.text.primary)
        Text("Use your T3 account. Your machines appear on their own.", Type.bodyM, theme.text.secondary, Modifier.padding(top = 4.dp, bottom = 20.dp))
        TextField(theme, rememberTextFieldState(), "Email", icon = Icons.Mail)
        Spacer(Modifier.height(12.dp))
        Button(theme, "Email me a code", Modifier.fillMaxWidth(), ButtonKind.Primary) { }
        Spacer(Modifier.height(12.dp))
        Button(theme, "Use a password", Modifier.fillMaxWidth(), ButtonKind.Quiet) { }
        Spacer(Modifier.height(80.dp))
    }
}

/** A screen with the run settings sheet open over it. */
@Composable
internal fun RunPage(theme: Theme, overlays: Overlays, open: String) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TopBar(theme, "Tidy the build scripts", onBack = { })
        Box(Modifier.padding(16.dp).surface(theme.bg.raised, theme.stroke.subtle, Radius.card).padding(16.dp, 12.dp)) {
            Text("We have four build scripts that do nearly the same thing. Make it one.", Type.bodyL, theme.text.primary)
        }
        Button(theme, "Run settings", Modifier.padding(16.dp)) { overlays.openSheet("Run settings") { RunBody(theme, Modifier) } }
    }
    LaunchedEffect(open) {
        when (open) {
            "sheet" -> overlays.openSheet("Run settings") { RunBody(theme, Modifier) }
            "menu" -> overlays.openMenu(Rect(44f, 700f, 400f, 832f), sampleMenu(overlays))
            "toast" -> overlays.toast("Snoozed until tomorrow 9:00 AM", ToastAction("Undo") { })
        }
    }
}
