package dev.terncode.feature.terminal

import android.content.ClipboardManager
import android.graphics.Typeface
import android.view.KeyEvent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.delay

/** Lines of the terminal [id], which the user knows as [label]. */
class TerminalQuote(val id: String, val label: String, val text: String)

/** What the page needs of the app. [textSize]: in sp, kept. */
interface TerminalHost {
    val fonts: Pair<Typeface, Typeface>
    var textSize: Float
    fun copy(text: String)

    /** Puts what a terminal shows into the thread's message, and says why not; null where there is no thread. */
    val quote: ((TerminalQuote) -> String?)?

    /** The project's scripts (T3 `resolveProjectScripts`), and its own folder for their environment. */
    val scripts: List<ScriptRun>
    val root: String
}

@Composable
fun TerminalPage(theme: Theme, model: TerminalModel, overlays: Overlays, host: TerminalHost, onBack: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var sp by remember { mutableFloatStateOf(host.textSize) }
    var view by remember { mutableStateOf<TerminalView?>(null) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var selects by remember { mutableStateOf(false) }
    val colors = remember(theme) { colorsOf(theme) }
    val session = model.session
    fun size(to: Float) {
        val next = to.coerceIn(6f, 28f)
        // A pinch says so many sizes a second; each lays all out anew.
        if (kotlin.math.abs(next - sp) >= 0.4f) sp = next
    }
    // T3 `useTerminalExitNavigation`: a shell that ended with no other running leaves the page, when it is in front.
    LaunchedEffect(model.gone) { if (model.gone) onBack() }
    LaunchedEffect(sp) {
        delay(700)
        if (host.textSize != sp) host.textSize = sp
    }
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, session?.title?.ifEmpty { null } ?: session?.let { s -> model.all.firstOrNull { it.id == s.id }?.label } ?: "Terminal", onBack = onBack, end = {
            if (session?.watching != true) IconButton(theme, Icons.Plus, "New terminal") { model.openNew() }
            IconButton(theme, Icons.More, "More") { menu(model, overlays, host, sp, ::size, view, onBack) }
        })
        HairlineProgress(theme, session == null || session.phase == Phase.Opening)
        val all = model.all
        if (all.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
            for (t in all) Chip(theme, t.label, tone = if (t.id == session?.id) ChipTone.Accent else ChipTone.Plain, icon = Icons.Terminal) { model.open(t.id) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { TerminalView(it, host.fonts.first, host.fonts.second).also { v -> view = v } },
                Modifier.fillMaxSize().padding(horizontal = 4.dp),
                onRelease = { it.session = null },
            ) { v ->
                v.colors = colors
                v.textSize = with(density) { sp.sp.toPx() }
                v.session = session
                v.onSize = { px -> size(with(density) { px.toSp().value }) }
                v.onSelection = { selects = it }
                v.onHeld = {
                    ctrl = v.ctrl
                    alt = v.alt
                }
            }
        }
        if (session != null && session.words.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(session.words, Type.bodyM, theme.text.secondary, Modifier.weight(1f))
            if (!session.watching && (session.phase == Phase.Ended || session.phase == Phase.Failed)) Button(theme, "Start again", kind = ButtonKind.Primary, small = true) { session.again() }
        }
        Column(Modifier.fillMaxWidth().surface(theme.bg.raised).windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))) {
            if (selects) Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                Chip(theme, "Copy", icon = Icons.Copy) {
                    view?.let { host.copy(it.selected()) }
                    view?.selectNothing()
                }
                if (host.quote != null) Chip(theme, "Into the message", icon = Icons.Compose) {
                    if (quote(model, overlays, host, view?.selected())) view?.selectNothing()
                }
            } else if (session?.watching != true) KeyRow(theme, ctrl, alt, {
                ctrl = !ctrl
                view?.ctrl = ctrl
            }, {
                alt = !alt
                view?.alt = alt
            }, { view?.key(it) }, { view?.type(it) }) {
                val clip = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                val s = session ?: return@KeyRow
                when {
                    clip.isEmpty() -> overlays.toast("Nothing to paste")
                    '\n' in clip.trimEnd('\n') -> overlays.confirm("Paste ${clip.trimEnd('\n').count { it == '\n' } + 1} lines?", clip.take(300), "Paste", danger = false) { s.paste(clip) }
                    else -> s.paste(clip)
                }
            }
        }
    }
}

/** Of the terminal that is open now. False: it stays selected. */
private fun quote(model: TerminalModel, overlays: Overlays, host: TerminalHost, text: String?): Boolean {
    val s = model.session ?: return false
    val to = host.quote ?: return false
    val trouble = to(TerminalQuote(s.id, model.all.firstOrNull { it.id == s.id }?.label.orEmpty().ifEmpty { "Terminal" }, text.orEmpty()))
    overlays.toast(trouble ?: "In the thread's message")
    return trouble == null
}

private sealed interface Pick {
    data object Smaller : Pick
    data object Larger : Pick
    data object Copy : Pick
    data object Quote : Pick
    data object Clear : Pick
    data object Close : Pick
    class Run(val script: ScriptRun) : Pick
    class Open(val id: String) : Pick
    data object New : Pick
}

private fun menu(model: TerminalModel, overlays: Overlays, host: TerminalHost, sp: Float, size: (Float) -> Unit, view: TerminalView?, onBack: () -> Unit) {
    val s = model.session ?: return
    val all = buildList<Choice<Pick>> {
        val works = !s.watching
        if (works) for (script in host.scripts) add(Choice(Pick.Run(script), "Run ${script.name}", script.command, script.shape))
        for (t in model.all) add(Choice(Pick.Open(t.id), t.label, t.line, Icons.Terminal, selected = t.id == s.id))
        if (works) add(Choice(Pick.New, "Open new terminal", folderName(model.place.folder).takeIf { it.isNotEmpty() }?.let { "Start another shell in $it" } ?: "Start another shell in this workspace", Icons.Plus))
        add(Choice(Pick.Copy, "Copy what is shown", null, Icons.Copy))
        if (host.quote != null) add(Choice(Pick.Quote, "Put what is shown into the message", null, Icons.Compose))
        add(Choice(Pick.Larger, "Larger text", null, Icons.TextSize))
        add(Choice(Pick.Smaller, "Smaller text", null, Icons.TextSize))
        if (works) add(Choice(Pick.Clear, "Clear", null, Icons.Trash))
        if (works) add(Choice(Pick.Close, "Close this terminal", "Stops what runs in it", Icons.Close, danger = true))
    }
    overlays.choose("Terminal", all, find = false) { p ->
        when (p) {
            Pick.Smaller -> size(sp - 1)
            Pick.Larger -> size(sp + 1)
            Pick.Copy -> view?.let { host.copy(it.visible()) }
            Pick.Quote -> quote(model, overlays, host, view?.visible()).let { }
            Pick.Clear -> s.clear()
            Pick.Close -> overlays.confirm("Close this terminal?", "What runs in it is stopped, and its history is deleted.", "Close") { model.close(s, onBack) }
            is Pick.Run -> model.run(p.script, host.root)
            is Pick.Open -> model.open(p.id)
            Pick.New -> model.openNew()
        }
    }
}

@Composable
private fun KeyRow(theme: Theme, ctrl: Boolean, alt: Boolean, onCtrl: () -> Unit, onAlt: () -> Unit, onKey: (Int) -> Unit, onType: (String) -> Unit, onPaste: () -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Key(theme, "Esc", "Escape") { onKey(KeyEvent.KEYCODE_ESCAPE) }
        Key(theme, "Tab", "Tab") { onKey(KeyEvent.KEYCODE_TAB) }
        Key(theme, "Ctrl", "Control", ctrl, onCtrl)
        Key(theme, "Alt", "Alt", alt, onAlt)
        Key(theme, "↑", "Up") { onKey(KeyEvent.KEYCODE_DPAD_UP) }
        Key(theme, "↓", "Down") { onKey(KeyEvent.KEYCODE_DPAD_DOWN) }
        Key(theme, "←", "Left") { onKey(KeyEvent.KEYCODE_DPAD_LEFT) }
        Key(theme, "→", "Right") { onKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
        for (c in listOf("|", "/", "-", "~", "`", "$", "&", ";", "*")) Key(theme, c, c) { onType(c) }
        Key(theme, "Paste", "Paste", onClick = onPaste)
        Key(theme, "Home", "Home") { onKey(KeyEvent.KEYCODE_MOVE_HOME) }
        Key(theme, "End", "End") { onKey(KeyEvent.KEYCODE_MOVE_END) }
        Key(theme, "PgUp", "Page up") { onKey(KeyEvent.KEYCODE_PAGE_UP) }
        Key(theme, "PgDn", "Page down") { onKey(KeyEvent.KEYCODE_PAGE_DOWN) }
    }
}

@Composable
private fun Key(theme: Theme, text: String, label: String, on: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.tap(theme, label = label, onClick = onClick).defaultMinSize(minWidth = 44.dp, minHeight = 48.dp).padding(horizontal = 8.dp), Alignment.Center) {
        Text(text, Type.labelL, if (on) theme.accent.text else theme.text.primary)
    }
}

private fun colorsOf(theme: Theme): TerminalColors {
    val ansi = if (theme.bg.base.luminance() < 0.5f) intArrayOf(
        0xFF3A3A40.toInt(), 0xFFF2777A.toInt(), 0xFF7FCB8A.toInt(), 0xFFE5B95C.toInt(), 0xFF6C9DFF.toInt(), 0xFFC594F5.toInt(), 0xFF5BC8C8.toInt(), 0xFFD2D2D8.toInt(),
        0xFF6B6B73.toInt(), 0xFFFF9B9E.toInt(), 0xFFA3E3AC.toInt(), 0xFFF7D488.toInt(), 0xFF98BBFF.toInt(), 0xFFDCB8FF.toInt(), 0xFF8AE3E3.toInt(), 0xFFFFFFFF.toInt(),
    ) else intArrayOf(
        0xFF2B2B30.toInt(), 0xFFC43B3F.toInt(), 0xFF2B7F3B.toInt(), 0xFF966A00.toInt(), 0xFF2A5BD7.toInt(), 0xFF8A3FC4.toInt(), 0xFF0F7C7C.toInt(), 0xFF74747C.toInt(),
        0xFF5C5C64.toInt(), 0xFFA82428.toInt(), 0xFF1C662B.toInt(), 0xFF7A5500.toInt(), 0xFF1B46B5.toInt(), 0xFF7029A8.toInt(), 0xFF086464.toInt(), 0xFF3A3A40.toInt(),
    )
    return TerminalColors(theme.text.primary.toArgb(), theme.bg.base.toArgb(), theme.accent.fill.toArgb(), theme.accent.fill.copy(alpha = 0.35f).toArgb(), ansi)
}
