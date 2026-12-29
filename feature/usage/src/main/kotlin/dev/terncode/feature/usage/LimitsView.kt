// One card for each agent, whatever its accounts, as T3 Code apps/mobile/src/features/usage/UsageLimitsPooled.tsx shows them at
// bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.usage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.divider
import dev.terncode.design.icons.BrandIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.confirm
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.tabular
import java.time.Instant
import kotlin.math.max
import kotlinx.coroutines.delay

private val Number = Type.ui(15f, 22f, 500).tabular()
private val Quiet = Type.labelM.tabular()

internal fun LazyListScope.limits(theme: Theme, model: UsageModel, overlays: Overlays, showUsed: Boolean) {
    val all = model.limits
    if (all.isEmpty()) item("none") { PageWords(theme, if (model.selected?.isEmpty() == true) "Choose a machine to see limits." else if (model.busy) "Loading…" else "No machine reports limits.") }
    item("pools") {
        val now by produceState(Instant.now()) {
            while (true) {
                delay(60_000 - System.currentTimeMillis() % 60_000)
                value = Instant.now()
            }
        }
        val pools = remember(all, now) { LimitPools.of(all, now) }
        Column { for (pool in pools) Pool(theme, pool, now, showUsed) { overlays.limitAccount(model, it, showUsed) } }
    }
    // Quotas that belong to no agent, as a hub reports them.
    items(all.filter { it.driver.isEmpty() && it.windows.isNotEmpty() }, { "quota" + it.key + it.environmentId }) { a ->
        SectionHeader(theme, listOf(a.title, a.about).filter { it.isNotEmpty() }.joinToString(" · "), place = HeaderPlace.Group)
        CardGroup(theme) { Column { a.windows.forEachIndexed { i, w -> Line(theme, w.label, listOf(quota(100 - w.used, showUsed), w.resets).filter { it.isNotEmpty() }.joinToString(" · "), i > 0) } } }
    }
    val rest = all.filter { it.words.isNotEmpty() || it.link != null && it.windows.isEmpty() }
    if (rest.isNotEmpty()) item("rest") {
        SectionHeader(theme, "Without limits to show", place = HeaderPlace.Group)
        CardGroup(theme) {
            Column {
                rest.forEachIndexed { i, a ->
                    Row((if (i > 0) Modifier.divider(theme, 16.dp) else Modifier).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        if (a.driver.isNotEmpty()) BrandIcon(theme, Brands.of(a.driver), size = 20.dp)
                        Column(Modifier.weight(1f)) {
                            Text(a.title, Type.bodyM, theme.text.primary, maxLines = 1)
                            Text(a.about, Type.labelM, theme.text.tertiary, maxLines = 1)
                            if (a.words.isNotEmpty()) Text(a.words, Type.labelM, theme.text.secondary)
                        }
                        a.link?.let { Manage(theme, it) }
                    }
                }
            }
        }
    }
}

private fun quota(left: Int, showUsed: Boolean) = if (showUsed) "${100 - left}% used" else "$left% left"

@Composable
private fun Manage(theme: Theme, url: String) {
    val links = LocalUriHandler.current
    Button(theme, "Manage usage", small = true) { runCatching { links.openUri(url) } }
}

@Composable
private fun Line(theme: Theme, name: String, value: String, divided: Boolean) = Row((if (divided) Modifier.divider(theme, 16.dp) else Modifier).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
    Text(name, Type.bodyM, theme.text.primary, Modifier.weight(1f))
    Text(value, Quiet, theme.text.secondary)
}

/** The user's own name for it, else the letters of its address: which is whole on the account's own sheet. */
private fun nameOf(a: LimitAccount, kind: String): String = a.name.takeIf { it.isNotEmpty() && !it.equals(kind, true) && !it.equals(a.title, true) || a.email.isEmpty() && it.isNotEmpty() } ?: LimitPools.initials(a.email).ifEmpty { a.plan }

@Composable
private fun Pool(theme: Theme, pool: LimitPool, now: Instant, showUsed: Boolean, onAccount: (LimitAccount) -> Unit) = CardGroup(theme, Modifier.padding(top = 12.dp)) {
    val kind = Limits.kind(pool.driver)
    val single = pool.accounts.singleOrNull()
    Column(Modifier.padding(bottom = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            BrandIcon(theme, Brands.of(pool.driver), size = 20.dp)
            Column(Modifier.weight(1f)) {
                Text(kind, Type.bodyM, theme.text.primary, maxLines = 1)
                val who = if (single == null) "${pool.accounts.size} accounts" else listOf(nameOf(single, kind), single.plan).filter { it.isNotEmpty() && it != kind }.distinct().joinToString(" · ")
                if (who.isNotEmpty()) Text(who, Type.labelM, theme.text.tertiary, maxLines = 1)
            }
            if (single != null) Credits(theme, single.credits)
        }
        for (w in pool.windows) Window(theme, w, kind, now, showUsed, onAccount)
    }
}

/** Banked resets. */
@Composable
private fun Credits(theme: Theme, n: Int) {
    if (n > 0) Row(Modifier.semantics(mergeDescendants = true) { contentDescription = if (n == 1) "1 reset banked" else "$n resets banked" }, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Icon(Icons.Refresh, theme.accent.text, size = 14.dp)
        Text("$n", Quiet, theme.text.primary)
    }
}

private fun colourOf(theme: Theme, a: LimitAccount): Color = a.accent.takeIf { Regex("#[0-9a-fA-F]{6}").matches(it) }?.let { Color(0xFF000000 or it.drop(1).toLong(16)) } ?: providerColour(theme, a.driver)

private fun resetIn(at: Instant?, now: Instant): String = if (at == null) "" else if (at <= now) "resets now" else if (at.toEpochMilli() - now.toEpochMilli() < 60_000) "Resets momentarily" else "resets in ${LimitPools.duration(now, at)}"

@Composable
private fun Window(theme: Theme, w: PoolWindow, kind: String, now: Instant, showUsed: Boolean, onAccount: (LimitAccount) -> Unit) {
    val one = w.single
    val said = quota(w.left, showUsed)
    val back = w.next?.let { "↻ +${it.percent}% in ${LimitPools.duration(now, it.at)}" } ?: resetIn(one?.resetsAt, now)
    val timeLeft = one?.timeLeft(now)
    val whole = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = listOfNotNull(kind, w.label, said, timeLeft?.let { "${(it * 100).toInt()}% of the window left" }, back.ifEmpty { null }, w.pace?.words).joinToString(", ") }
    Column((if (one == null) whole else whole.tap(theme) { onAccount(one.account) }).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(w.label, Type.bodyM, theme.text.primary, Modifier.weight(1f), maxLines = 1)
            Text(said, Number, theme.text.primary, maxLines = 1)
            if (one != null) Icon(Icons.ChevronRight, theme.text.tertiary, size = 14.dp)
        }
        if (w.about.isNotEmpty()) Text(w.about, Type.labelM, theme.text.tertiary)
        if (one != null) Spacer(Modifier.fillMaxWidth().height(10.dp).drawBehind { meter(theme, one, colourOf(theme, one.account), 0.85f, now, showUsed, 5.dp.toPx()) })
        if (back.isNotEmpty() || w.pace != null) Row {
            Text(back, Quiet, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
            w.pace?.let { Text(it.words, Quiet, if (it == Pace.Ahead) theme.status.warning else theme.text.tertiary, maxLines = 1) }
        }
    }
    if (one == null) Several(theme, w, kind, now, showUsed, onAccount)
}

/** A bar of one piece for each account, and under it who they are. */
@Composable
private fun Several(theme: Theme, w: PoolWindow, kind: String, now: Instant, showUsed: Boolean, onAccount: (LimitAccount) -> Unit) = Column(Modifier.padding(bottom = 4.dp)) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(4.dp)) {
        w.columns.forEachIndexed { i, m ->
            if (m == null) Spacer(Modifier.weight(1f).height(28.dp))
            else Box(Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(6.dp)).drawBehind { meter(theme, m, colourOf(theme, m.account), 0.35f, now, showUsed, 0f) }, Alignment.Center) { Text("${i + 1}", Quiet, theme.text.primary, maxLines = 1) }
        }
    }
    w.columns.forEachIndexed { i, m ->
        if (m != null) Row(Modifier.fillMaxWidth().tap(theme) { onAccount(m.account) }.defaultMinSize(minHeight = 48.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            val colour = colourOf(theme, m.account)
            Box(Modifier.size(20.dp).drawBehind { drawRoundRect(colour.copy(alpha = 0.35f), cornerRadius = CornerRadius(6.dp.toPx())) }, Alignment.Center) { Text("${i + 1}", Quiet, theme.text.primary, maxLines = 1) }
            Text(nameOf(m.account, kind).ifEmpty { "Account ${i + 1}" }, Type.bodyM, theme.text.primary, Modifier.weight(1f), maxLines = 1)
            Text("${if (showUsed) 100 - m.left else m.left}%", Number, theme.text.primary, maxLines = 1)
            if (m.resetsAt != null) Text(if (m.resetsAt <= now) "now" else LimitPools.duration(now, m.resetsAt), Quiet, theme.text.tertiary, maxLines = 1)
            Credits(theme, m.account.credits)
        }
    }
}

/** What is left (or used) in [colour], what comes back at the reset as stripes, and a tick where an even pace would stand. */
private fun DrawScope.meter(theme: Theme, m: PoolMember, colour: Color, strength: Float, now: Instant, showUsed: Boolean, radius: Float) {
    val r = CornerRadius(radius)
    drawRoundRect(theme.bg.track, cornerRadius = r)
    val left = m.left / 100f
    val fill = size.width * if (showUsed) 1 - left else left
    if (fill > 0) drawRoundRect(colour.copy(alpha = strength), size = Size(max(fill, radius * 2), size.height), cornerRadius = r)
    val back = if (m.resetsAt == null) 0f else minOf(1 - left, (m.refill / 100).toFloat())
    if (back > 0.01f && !showUsed) stripes(colour, fill + size.width * (1 - left - back).coerceAtLeast(0f), size.width - radius)
    m.timeLeft(now)?.let { t ->
        val x = (size.width * (if (showUsed) 1 - t else t).toFloat()).coerceIn(3.dp.toPx(), size.width - 3.dp.toPx())
        drawRect(theme.bg.raised, Offset(x - 3.dp.toPx(), 0f), Size(6.dp.toPx(), size.height))
        drawRoundRect(theme.text.primary, Offset(x - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height), CornerRadius(1.dp.toPx()))
    }
}

private fun DrawScope.stripes(colour: Color, from: Float, to: Float) = clipRect(from, 0f, to) {
    val step = 6.dp.toPx()
    var x = from - size.height
    while (x < to) {
        drawLine(colour.copy(alpha = 0.3f), Offset(x, size.height), Offset(x + size.height, 0f), 1.dp.toPx())
        x += step
    }
}

/** Everything about one account: its limits one by one, its banked resets, and where it is managed. */
private fun Overlays.limitAccount(model: UsageModel, a: LimitAccount, showUsed: Boolean) {
    openSheet(a.title) { sheet ->
        Column(Modifier.fillMaxWidth().sheetBottom(16.dp)) {
            SheetHeader(theme, a.title)
            if (a.about.isNotEmpty()) Text(a.about, Type.labelM, theme.text.secondary, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp))
            a.windows.forEachIndexed { i, w -> Line(theme, w.label, listOf(quota(100 - w.used, showUsed), w.resets).filter { it.isNotEmpty() }.joinToString(" · "), i > 0) }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                if (a.credits > 0 && a.instance.isNotEmpty()) Button(theme, if (a.credits == 1) "Use the banked reset" else "Use a banked reset (${a.credits})", Modifier.fillMaxWidth()) {
                    sheet.close()
                    confirm("Use a reset?", "It fills ${a.title} up again and cannot be taken back.", "Use it") { model.useCredit(a, ::toast) }
                }
                a.link?.let { Manage(theme, it) }
            }
        }
    }
}
