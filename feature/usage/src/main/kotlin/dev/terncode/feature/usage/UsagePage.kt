// The totals and the parts follow T3 Code apps/mobile/src/features/usage/UsageRouteScreen.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.usage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.tabular
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private val Tabs = listOf(Segment("Limits"), Segment("Cost"), Segment("Tokens"))
private val Ranges = listOf(1 to "24 h", 7 to "7 days", 30 to "30 days", 90 to "90 days")
private val RangeSegments = Ranges.map { Segment(it.second) }

/**
 * Limits first: that is what matters while working. The switches are at the thumb. [showUsed]: limits fill up
 * as they are used, else they show what is left (T3 `usageLimitsShowUsed`).
 */
@Composable
fun UsagePage(theme: Theme, model: UsageModel, overlays: Overlays, onBack: () -> Unit, showUsed: Boolean = false) {
    LaunchedEffect(model) { model.shown() }
    Page(
        theme, "Usage", onBack, busy = model.busy,
        end = {
            if (model.choices.size > 1 || model.tab != UsageTab.Limits) IconButton(theme, Icons.Funnel, if (model.isFiltered) "Filters, some are set" else "Filters", color = if (model.isFiltered) theme.accent.text else theme.text.secondary) { overlays.usageFilters(model) }
            IconButton(theme, Icons.Refresh, "Refresh") { model.refresh() }
        },
        foot = {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
                if (model.tab != UsageTab.Limits) Segmented(theme, RangeSegments, Ranges.indexOfFirst { it.first == model.days }, "Range") { model.range(Ranges[it].first) }
                Segmented(theme, Tabs, model.tab.ordinal, "Metric") { model.show(UsageTab.entries[it]) }
            }
        },
    ) {
        usageTop(theme, model, overlays)
        if (model.tab == UsageTab.Limits) limits(theme, model, overlays, showUsed) else used(theme, model)
    }
}

private fun LazyListScope.used(theme: Theme, model: UsageModel) {
    val u = model.usage
    if (u == null) {
        item("none") { PageWords(theme, model.words.ifEmpty { if (model.selected?.isEmpty() == true) "Choose a machine to see usage." else "Reading what the agents have used…" }) }
        return
    }
    val tokens = model.tab == UsageTab.Tokens
    if (u.providers.isEmpty()) item("nothing") { PageWords(theme, if (model.isFiltered) "No activity matches these filters." else "Nothing was used in this time.") }
    else {
        item("chart") {
            CardGroup(theme, Modifier.padding(top = 12.dp)) {
                Column {
                    Chart(theme, u, tokens)
                    Rows(theme, u.providers, tokens)
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        item("totals") { Totals(theme, u) }
        val kinds = u.kinds
        val types = if (tokens) kinds.byTokens else kinds.byType
        if (types.isNotEmpty() && (tokens || u.cost > 0)) item("types") { Parts(theme, "By type", types, tokens) }
        if (!tokens && kinds.hasSpeed) item("speeds") { Parts(theme, "By speed · ${UsageWords.money(kinds.premium)} premium", kinds.bySpeed, false) }
        if (u.models.isNotEmpty()) item("models") {
            SectionHeader(theme, "By model", place = HeaderPlace.Group)
            CardGroup(theme) { Column(Modifier.padding(vertical = 4.dp)) { Rows(theme, u.models, tokens, MOST_MODELS) } }
        }
    }
    item("more") {
        Column {
            for (n in u.notes) PageWords(theme, n)
            if (model.words.isNotEmpty()) PageWords(theme, model.words, bad = true)
        }
    }
}

private const val MOST_MODELS = 20

private val Big = Type.ui(19f, 26f, 600).tabular()

/** T3's "Totals", two in a row. */
@Composable
private fun Totals(theme: Theme, u: Usage) {
    val t = u.totals
    val input = t.input + t.cacheRead
    val cells = listOf(
        Triple("Processed tokens", UsageWords.tokens(u.tokens), "${UsageWords.tokens(if (t.active == 0) 0 else u.tokens / t.active)} per active ${if (u.days == 1) "hour" else "day"}"),
        Triple(
            "Cache savings", if (t.savings == SavingsKnown.None) "Unavailable" else UsageWords.money(u.saved) + if (t.savings == SavingsKnown.Some) " (partial)" else "",
            if (t.savings == SavingsKnown.All && u.cost > 0) "${String.format(Locale.ENGLISH, "%.1f", u.saved / u.cost)}x the raw cost" else "vs full input rates",
        ),
        Triple("Cached input", UsageWords.tokens(t.cacheRead), "${if (input == 0L) 0 else (t.cacheRead * 100.0 / input).roundToInt()}% of observed input"),
        Triple("Uncached input", UsageWords.tokens(t.input), "${UsageWords.tokens(t.cacheWrite)} written to cache"),
        Triple("Output", UsageWords.tokens(t.output), if (t.thinking > 0) "incl. ${UsageWords.tokens(t.thinking)} reasoning" else ""),
        Triple("Unpriced", "${(t.unpriced * 100).roundToInt()}%", "of records, excluded from cost"),
    )
    SectionHeader(theme, "Totals", place = HeaderPlace.Group)
    CardGroup(theme) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), Arrangement.spacedBy(16.dp)) {
            for (two in cells.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((name, value, about) in two) Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
                    Text(name, Type.labelM, theme.text.secondary, maxLines = 1)
                    Text(value, Big, theme.text.primary, maxLines = 1)
                    if (about.isNotEmpty()) Text(about, Type.labelM, theme.text.tertiary, maxLines = 2)
                }
            }
        }
    }
}

/** Shades of one grey, so that they are not taken for agents. */
private fun shade(theme: Theme, name: String): Color = when (name) {
    "Input" -> if (theme.dark) Color(0xFF939393) else Color(0xFF848484)
    "Cache read", "Standard" -> if (theme.dark) Color(0xFF646464) else Color(0xFFC0C0C0)
    "Cache write", "Fast" -> if (theme.dark) Color(0xFFB5B5B5) else Color(0xFF6D6D6D)
    "Output", "Other output", "Ultrafast" -> if (theme.dark) Color(0xFFE6E6E6) else Color(0xFF3C3C43)
    else -> if (theme.dark) Color(0xFF7A7A7A) else Color(0xFFA3A3A3)
}

private val Value = Type.ui(15f, 22f, 500).tabular()

/** One bar of all parts, and what each is. */
@Composable
private fun Parts(theme: Theme, title: String, all: List<Share>, tokens: Boolean) {
    val parts = remember(all, tokens) { all.map { it to if (tokens) it.tokens.toDouble() else it.cost }.filter { it.second > 0 } }
    val sum = parts.sumOf { it.second }
    if (sum <= 0) return
    SectionHeader(theme, title, place = HeaderPlace.Group)
    CardGroup(theme) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), Arrangement.spacedBy(8.dp)) {
            Spacer(
                Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).drawBehind {
                    val gap = 1.5.dp.toPx()
                    val room = size.width - gap * (parts.size - 1)
                    var x = 0f
                    for ((s, v) in parts) {
                        val w = (v / sum * room).toFloat()
                        drawRect(shade(theme, s.name), Offset(x, 0f), Size(w, size.height))
                        x += w + gap
                    }
                },
            )
            for ((s, v) in parts) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Spacer(Modifier.size(10.dp).drawBehind { drawRoundRect(shade(theme, s.name), cornerRadius = CornerRadius(3.dp.toPx())) })
                Text(s.name, Type.bodyM, theme.text.primary, Modifier.weight(1f), maxLines = 1)
                Text("${(v / sum * 100).roundToInt()}%", Type.labelM, theme.text.tertiary, maxLines = 1)
                Text(if (tokens) UsageWords.tokens(s.tokens) else UsageWords.money(s.cost), Value, theme.text.primary, maxLines = 1)
            }
        }
    }
}
