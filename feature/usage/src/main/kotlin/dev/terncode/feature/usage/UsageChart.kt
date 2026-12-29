// The card follows T3 Code apps/mobile/src/features/usage/UsageRouteScreen.tsx (ChartCard, UsageRows), the colours providerColors.ts
// and usageProviders.ts, at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.usage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.icons.BrandIcon
import dev.terncode.design.icons.Brands
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.hairline
import dev.terncode.design.tokens.tabular
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** An agent has its own colour wherever it is drawn. */
internal fun providerColour(theme: Theme, provider: String): Color = when (provider) {
    "claude", "claudeAgent" -> Color(0xFFD97757)
    "codex" -> if (theme.dark) Color(0xFFE6E6E6) else Color(0xFF3C3C43)
    "grok" -> if (theme.dark) Color(0xFFA1A1AA) else Color(0xFF52525B)
    "cursor" -> Color(0xFF8B8B8B)
    "opencode" -> Color(0xFF5B9BBD)
    "antigravity", "gemini" -> Color(0xFF8C7BD1)
    "pi" -> Color(0xFF4D9F8A)
    "muse" -> Color(0xFF0866FF)
    else -> theme.text.tertiary
}

private val Big = Type.ui(34f, 40f, 600, -0.6f).tabular()

/** A finger on a bar says what it is. */
@Composable
internal fun Chart(theme: Theme, u: Usage, tokens: Boolean) {
    val days = u.days
    var at by remember(u, tokens) { mutableIntStateOf(-1) }
    val values = remember(u, tokens) { u.bars.map { b -> if (tokens) b.tokens.map { it.toDouble() } else b.cost } }
    val most = remember(values) { nice(values.maxOfOrNull { it.sum() } ?: 0.0) }
    val say = { v: Double -> if (tokens) UsageWords.tokens(v.toLong()) else UsageWords.money(v) }
    val bar = u.bars.getOrNull(at)
    val colours = remember(u, theme) { u.providers.map { providerColour(theme, it.provider) } }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(bar?.let { (if (days > 45) "Week of " else "") + it.label } ?: if (days == 1) "Last 24 hours" else "Last $days days", Type.labelM, theme.text.secondary, Modifier.padding(top = 14.dp))
        Text(say(if (bar != null) values[at].sum() else if (tokens) u.tokens.toDouble() else u.cost), Big, theme.text.primary, maxLines = 1)
        Text(UsageWords.sessions(u.sessions) + if (tokens) "" else " · API estimate", Type.labelM, theme.text.secondary, Modifier.padding(bottom = 12.dp), maxLines = 1)
        val measurer = rememberTextMeasurer()
        val label = remember(theme) { Type.labelS.copy(color = theme.text.tertiary) }
        Canvas(
            Modifier.fillMaxWidth().height(196.dp).semantics { contentDescription = (if (tokens) "Tokens" else "Cost") + " over time, ${u.bars.size} bars" }
                .pointerInput(u) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val room = size.width - AXIS.toPx()
                        fun look(x: Float) {
                            at = if (u.bars.isEmpty()) -1 else floor(x / room * u.bars.size).toInt().takeIf { it in u.bars.indices } ?: -1
                        }
                        look(down.position.x)
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed || change.isConsumed) break
                            look(change.position.x)
                        }
                        at = -1
                    }
                },
        ) {
            val room = size.width - AXIS.toPx()
            val foot = size.height - 24.dp.toPx()
            val top = 14.dp.toPx()
            fun y(v: Double) = (foot - v / most * (foot - top)).toFloat()
            for (t in listOf(0.0, 0.5, 1.0)) {
                drawLine(theme.stroke.subtle, Offset(0f, y(most * t)), Offset(room, y(most * t)), hairline())
                val words = measurer.measure(say(most * t), label, maxLines = 1)
                drawText(words, topLeft = Offset(size.width - words.size.width, y(most * t) - words.size.height / 2f))
            }
            if (u.bars.isEmpty()) return@Canvas
            val step = room / u.bars.size
            val wide = max(3.dp.toPx(), min(18.dp.toPx(), step * 0.66f))
            values.forEachIndexed { i, parts ->
                var sum = 0.0
                parts.forEachIndexed { k, v ->
                    val from = y(sum)
                    sum += v
                    val gap = if (k < parts.lastIndex) 1.5.dp.toPx() else 0f
                    val h = from - y(sum) - gap
                    if (h > 0.4f) drawRoundRect(colours[k], Offset(i * step + (step - wide) / 2, y(sum)), Size(wide, h), CornerRadius(min(1.5.dp.toPx(), wide / 4)), alpha = if (at < 0 || at == i) 1f else 0.35f)
                }
            }
            for ((i, side) in listOf(0 to 0f, (u.bars.size - 1) / 2 to 0.5f, u.bars.lastIndex to 1f).distinctBy { it.first }) {
                val words = measurer.measure(u.bars[i].label, label, maxLines = 1)
                val x = if (side == 0f) 0f else if (side == 1f) room - words.size.width else i * step + step / 2 - words.size.width / 2
                drawText(words, topLeft = Offset(x, foot + 6.dp.toPx()))
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

private val AXIS = 48.dp

/** The next number that is easy to read. */
internal fun nice(most: Double): Double {
    if (most <= 0) return 1.0
    val p = 10.0.pow(floor(log10(most)))
    return listOf(1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0).map { it * p }.first { it >= most * 0.999 }
}

private val Value = Type.ui(15f, 22f, 500).tabular()
private val Small = Type.labelM.tabular()

/** Agents or models, the most first: its part of all, then what it cost and its tokens. */
@Composable
internal fun Rows(theme: Theme, all: List<Share>, tokens: Boolean, most: Int = Int.MAX_VALUE) {
    val sorted = remember(all, tokens) { (if (tokens) all.sortedWith(compareByDescending<Share> { it.tokens }.thenByDescending { it.cost }) else all.sortedWith(compareByDescending<Share> { it.cost }.thenByDescending { it.tokens })).take(most) }
    val sum = remember(all, tokens) { all.sumOf { if (tokens) it.tokens.toDouble() else it.cost } }
    for (s in sorted) {
        val isModel = s.provider != s.name && PROVIDERS[s.provider] != s.name
        val known = tokens || s.priced
        val part = if (sum > 0 && known) "${((if (tokens) s.tokens.toDouble() else s.cost) / sum * 100).roundToInt()}%" else ""
        val money = if (s.priced) UsageWords.money(s.cost) else "Unpriced"
        Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp).semantics(mergeDescendants = true) { }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            BrandIcon(theme, if (isModel) Brands.of(s.provider, s.name) else Brands.of(if (s.provider == "claude") "claudeAgent" else s.provider), size = 20.dp)
            Column(Modifier.weight(1f)) {
                Text(s.name, Type.bodyM, theme.text.primary, maxLines = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!isModel) Spacer(Modifier.size(8.dp).drawBehind { drawCircle(providerColour(theme, s.provider)) })
                    Text(listOf(part, if (isModel) PROVIDERS[s.provider] ?: s.provider else UsageWords.sessions(s.sessions)).filter { it.isNotEmpty() }.joinToString(" · "), Small, theme.text.tertiary, maxLines = 1)
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(if (tokens) UsageWords.tokens(s.tokens) else money, Value, theme.text.primary, maxLines = 1)
                Text(if (tokens) money else "${UsageWords.tokens(s.tokens)} tokens", Small, theme.text.tertiary, maxLines = 1)
            }
        }
    }
}
