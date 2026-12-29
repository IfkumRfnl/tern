package dev.terncode.feature.browser

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.yield
import kotlinx.serialization.json.put

/** Tabs of the machine's browser, servers that run there, and an address to open. */
@Composable
fun BrowserHome(theme: Theme, model: TabsModel, overlays: Overlays, onTab: (Tab) -> Unit, onLocal: (String) -> Unit, onBack: () -> Unit) {
    val field = rememberTextFieldState()
    fun go() {
        val typed = field.text.toString().trim()
        if (typed.isEmpty()) return
        overlays.choose(
            addressOf(typed),
            listOf(
                Choice(false, "On this phone", if (hostOf(addressOf(typed))?.let { Tunnel.isLocal(it) } == true) "${model.calls.name}'s own page, shown here" else "As any page", Icons.Phone),
                Choice(true, "In the machine's browser", "The agent sees it too", Icons.Laptop),
            ),
        ) { if (it) model.open(typed, onTab) else onLocal(addressOf(typed)) }
    }
    Page(
        theme, "Browser", onBack, busy = model.busy || !model.isKnown,
        foot = { Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) { TextField(theme, field, "Port or address", icon = Icons.Globe, onDone = ::go, keyboard = AddressKeys) } },
    ) {
        if (model.tabs.isNotEmpty()) item("tabs") { SectionHeader(theme, "Tabs on ${model.calls.name}") }
        items(model.tabs, { "t" + it.id }) { t ->
            ListRow(theme, t.shown, icon = Icons.Globe, sub = if (t.state == "LoadFailed") t.about.ifEmpty { "Did not load" } else t.url.ifEmpty { null }, onClick = { if (t.streams) onTab(t) else if (t.url.isNotEmpty()) onLocal(t.url) else overlays.toast("This tab is in the desktop app") }) {
                IconButton(theme, Icons.Close, "Close the tab", size = 18.dp) { model.close(t) }
            }
        }
        if (model.servers.isNotEmpty()) item("servers") { SectionHeader(theme, "Running on ${model.calls.name}") }
        items(model.servers, { "s" + it.url }) { s ->
            ListRow(theme, s.url.removePrefix("http://").removePrefix("https://").trimEnd('/'), icon = Icons.Server, sub = listOf(s.process, if (s.own) "of this thread" else "").filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null }, onClick = { onLocal(s.url) }) {
                if (s.pid != null) IconButton(theme, Icons.Stop, "Stop it", size = 18.dp) { overlays.confirm("Stop ${s.process.ifEmpty { "this server" }}?", "The program at port ${s.port} on ${model.calls.name} is ended.", "Stop it") { model.stop(s) } } else OpensEnd(theme)
            }
        }
        if (model.isKnown && model.tabs.isEmpty() && model.servers.isEmpty()) item("none") { PageWords(theme, "No tab is open, and nothing that serves pages was found on ${model.calls.name}.") }
    }
}

/** A tab of the machine's browser, live. */
@Composable
fun StreamPage(theme: Theme, model: StreamModel, tabs: TabsModel, overlays: Overlays, host: BrowserHost, onLocal: (String) -> Unit, front: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(model, front) { if (front) model.woken() else model.rest() }
    val tab = tabs.tabs.firstOrNull { it.id == model.tabId }
    var view by remember { mutableStateOf<StreamView?>(null) }
    val field = rememberTextFieldState(tab?.url.orEmpty())
    LaunchedEffect(tab?.url) { field.setTextAndPlaceCursorAtEnd(tab?.url.orEmpty()) }
    LaunchedEffect(model.isGone) { if (model.isGone) onBack() }
    LaunchedEffect(model) { model.clipboard = { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", it)) } }
    val dialog = model.dialog
    LaunchedEffect(dialog, model.control) { if (dialog != null && model.control == Control.You) show(model, dialog, overlays) }
    Transfers(model, overlays, host)
    val select = model.select
    LaunchedEffect(select) { if (select != null) overlays.choose("Choose", select.options.mapIndexed { i, (label, on) -> Choice(i, label, if (on) null else "Not available", selected = i == select.now) }) { i -> if (select.options[i].second) model.pick(select, i) } }
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, tab?.shown ?: "Browser", onBack = onBack, end = { IconButton(theme, Icons.More, "More") { menu(model, tabs, tab, overlays, host, onLocal, view) } })
        HairlineProgress(theme, model.status.isNotEmpty() && model.trouble.isEmpty())
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            AndroidView({ StreamView(it, model).also { v -> view = v } }, Modifier.fillMaxSize())
            if (model.trouble.isNotEmpty()) Column(Modifier.fillMaxSize().surface(theme.bg.base).padding(20.dp), Arrangement.spacedBy(12.dp)) {
                Text(model.trouble, Type.bodyM, theme.text.secondary)
                if (model.command.isNotEmpty()) {
                    Text(model.command, Type.codeBlock, theme.text.primary)
                    Button(theme, "Copy", icon = Icons.Copy) { host.copy(model.command) }
                }
                Button(theme, "Try again", Modifier.fillMaxWidth(), ButtonKind.Primary) { model.start() }
            } else if (model.status.isNotEmpty() && model.frame == null) Text(model.status, Type.bodyM, theme.text.secondary)
        }
        Column(Modifier.fillMaxWidth().surface(theme.bg.raised).windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))) {
            model.chooser?.takeIf { model.control == Control.You }?.let { c -> ChooserCard(theme, model, overlays, c) }
            tab?.takeIf { it.state == "Success" }?.let { pdfAsset(it.url) }?.let { PdfCard(theme, model, overlays, host, it) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
                if (model.control == Control.You) {
                    IconButton(theme, Icons.Back, "Back in the page", color = if (tab?.canGoBack == true) theme.text.primary else theme.text.tertiary) { if (tab?.canGoBack == true) model.history(-1) }
                    TextField(theme, field, "Address", Modifier.weight(1f), onDone = { model.navigate(field.text.toString()) }, keyboard = AddressKeys)
                    IconButton(theme, Icons.Refresh, "Load again") { model.reload(false) }
                } else {
                    Text(
                        when (model.control) {
                            Control.Agent -> "The agent has the page"
                            Control.Other -> "Somebody else has the page"
                            Control.ReadOnly -> "You can watch it only"
                            else -> "You are watching"
                        },
                        Type.bodyM, theme.text.secondary, Modifier.weight(1f).padding(start = 10.dp),
                    )
                    if (model.control != Control.ReadOnly) Button(theme, "Take over", kind = ButtonKind.Primary, small = true) { model.takeControl() }
                }
            }
        }
    }
}

private fun menu(model: StreamModel, tabs: TabsModel, tab: Tab?, overlays: Overlays, host: BrowserHost, onLocal: (String) -> Unit, view: StreamView?) {
    val all = buildList<Choice<() -> Unit>> {
        if (model.control == Control.You) {
            add(Choice({ view?.showKeyboard() }, "Keyboard", icon = Icons.TextSize))
            add(Choice({ host.clipboard()?.takeIf { it.isNotEmpty() }?.let { model.type(it) } ?: overlays.toast("Nothing to paste") }, "Paste", icon = Icons.Copy))
            add(Choice({ model.history(1) }, "Forward", icon = Icons.ChevronRight))
            add(Choice({ model.reload(true) }, "Load again, all of it", icon = Icons.Refresh))
            add(Choice({ model.release() }, "Give the page back", icon = Icons.Undo))
        }
        if (tab != null) {
            if (tab.url.isNotEmpty()) {
                add(Choice({ onLocal(tab.url) }, "Open on this phone", icon = Icons.Phone))
                add(Choice({ host.copy(tab.url) }, "Copy the address", icon = Icons.Copy))
                host.quote?.let { q -> add(Choice({ q("${tab.url} "); overlays.toast("In the thread's message") }, "Put the address into the message", icon = Icons.Compose)) }
            }
            add(Choice({ overlays.choose("Colours", listOf("system" to "As the machine", "light" to "Light", "dark" to "Dark").map { (v, t) -> Choice(v, t, selected = v == tab.scheme) }) { v -> tabs.adjust(tab) { put("colorScheme", v) } } }, "Colours", icon = Icons.Sun))
            add(Choice({ overlays.choose("Zoom", listOf(0.5, 0.75, 0.9, 1.0, 1.25, 1.5, 2.0).map { z -> Choice(z, "${(z * 100).toInt()}%", selected = z == tab.zoom) }) { z -> tabs.adjust(tab) { put("zoomFactor", z) } } }, "Zoom", icon = Icons.Search))
            add(Choice({ overlays.choose("Size of the page", listOf(Choice<PageSize?>(null, "As large as there is room", selected = tab.size.isEmpty())) + PageSize.entries.map { Choice<PageSize?>(it, it.label, selected = it.id == tab.size) }) { tabs.resize(tab, it) } }, "Size of the page", icon = Icons.Expand))
            add(Choice({ overlays.choose("Clear", listOf(Choice("cookies", "Cookies"), Choice("cache", "Cache"))) { v -> tabs.adjust(tab) { put("clear", v) } } }, "Clear site data", icon = Icons.Trash))
            add(Choice({ tabs.close(tab) }, "Close the tab", icon = Icons.Close))
        }
    }
    overlays.choose("Browser", all, find = false) { it() }
}

/**
 * The page waits for an answer: one that is put away is a no. A sheet says it was closed before it hands over what was
 * given, so the no waits a moment: an answer that comes with the closing wins.
 */
private fun show(model: StreamModel, d: PageDialog, overlays: Overlays) {
    var step = 0
    fun answered() {
        step = -1
    }
    fun closed() {
        val was = step
        overlays.launch {
            yield()
            if (step == was && model.dialog == d) {
                step = -1
                model.answer(d, false)
            }
        }
    }
    when {
        d.challenge != null -> overlays.ask("Sign in", "User name", "Next", about = d.message, closed = ::closed) { user ->
            // The password is a step of its own: putting it away is a no too.
            step = 1
            overlays.ask("Sign in", "Password", "Sign in", hidden = true, mayBeEmpty = true, closed = ::closed) {
                answered()
                model.answer(d, true, user = user, password = it)
            }
        }
        d.type == "prompt" -> overlays.ask("The page asks", "Answer", "OK", d.start, d.message, mayBeEmpty = true, closed = ::closed) {
            answered()
            model.answer(d, true, it)
        }
        else -> overlays.choose(d.message.ifEmpty { "The page asks" }, listOf(Choice(true, "OK", icon = Icons.Check)) + if (d.type == "alert") emptyList() else listOf(Choice(false, "Cancel", icon = Icons.Close)), closed = ::closed) {
            answered()
            model.answer(d, it)
        }
    }
}
