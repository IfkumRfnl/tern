// Follows T3 Code apps/mobile/src/features/diagnostics/SettingsDiagnosticsRouteScreen.tsx and crash-log-model.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.PageWords
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The app was taken down. [detail]: the kinds of what was thrown and where, with no words of a thread. */
@Immutable
data class AppCrash(val at: Instant, val isStartup: Boolean, val detail: String) {
    val what: String get() = detail.lineSequence().first()
    val frames: List<String> get() = detail.lineSequence().filter { it.startsWith("  at ") }.map { it.removePrefix("  at ") }.take(4).toList()
}

/** What the user hands on. [app]: its name, version and build. */
internal fun crashReport(app: String, all: List<AppCrash>): String =
    if (all.isEmpty()) "$app\nNo crashes recorded." else all.joinToString("\n", "$app\n") { "\n--- ${it.at} ${if (it.isStartup) "startup " else ""}---\n${it.detail}" }

private val When = DateTimeFormatter.ofPattern("MMM d, HH:mm:ss").withZone(ZoneId.systemDefault())

/** [all] null: they are being read. */
internal fun LazyListScope.crashes(theme: Theme, app: String, all: List<AppCrash>?) = item("crashes") {
    SectionHeader(theme, "Crashes", place = HeaderPlace.Group)
    CardGroup(theme) {
        when {
            all == null -> ListRow(theme, "Reading…") { }
            all.isEmpty() -> ListRow(theme, "No crashes", sub = "Nothing has taken the app down in the last 7 days.") { }
            else -> all.forEachIndexed { i, c -> Crash(theme, c, i > 0) }
        }
        if (!all.isNullOrEmpty()) Copy(theme, app, all)
    }
    if (!all.isNullOrEmpty()) PageWords(theme, "The report names the version and where the app stopped, and nothing of your threads.")
}

@Composable
private fun Crash(theme: Theme, c: AppCrash, divided: Boolean) = Column((if (divided) Modifier.divider(theme, 16.dp) else Modifier).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
    Text(remember(c) { When.format(c.at) } + if (c.isStartup) " · at startup" else "", Type.labelM, theme.text.tertiary)
    Text(c.what, Type.bodyM, theme.text.primary)
    for (f in remember(c) { c.frames }) Text(f, Type.codeS, theme.text.secondary)
}

@Composable
private fun Copy(theme: Theme, app: String, all: List<AppCrash>) {
    val clipboard = LocalClipboardManager.current
    var isCopied by remember(all) { mutableStateOf(false) }
    ListRow(theme, if (isCopied) "Copied" else "Copy crash report", Modifier.divider(theme, 48.dp), Icons.Copy, onClick = {
        clipboard.setText(AnnotatedString(crashReport(app, all)))
        isCopied = true
    }) { }
}
