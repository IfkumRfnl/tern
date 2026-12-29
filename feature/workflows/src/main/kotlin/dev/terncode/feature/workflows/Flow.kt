// The run's flow and a step's sheet, after T3 Code apps/mobile/src/features/workflows/WorkflowTimeline.tsx,
// WorkflowStepSheet.tsx and WorkflowStepCard.tsx (BeatCard) at 678a906e. MIT, see NOTICE.
package dev.terncode.feature.workflows

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.prose.Prose
import dev.terncode.feature.prose.ProseText

private enum class Tone { Working, Input, Quiet, Done, Failed, Ended }

private val RowHeight = 36.dp
private val SubHeight = 32.dp
private val RailX = 30.dp

/**
 * The run as it went, one line per step that took time or involved someone. A tap opens the step's sheet; a question
 * is answered right under the step that asks it, and [loose] ones (no step asks them yet) come after.
 */
internal fun LazyListScope.flow(
    theme: Theme, rows: List<FlowRow>, run: Run, list: WorkflowsModel, overlays: Overlays, host: WorkflowHost, environmentId: String, asks: List<Ask>,
) {
    val ended = run.isOver
    fun askOf(b: Beat) = if (b.running) asks.firstOrNull { it.name == b.name } else null
    fun asking(b: Beat) = b.running && (b.kind == "ask" || askOf(b) != null)
    fun tone(b: Beat) = when {
        b.status == "failed" -> Tone.Failed
        asking(b) -> Tone.Input
        b.running -> if (b.quiet) Tone.Quiet else Tone.Working
        else -> Tone.Done
    }
    fun verb(b: Beat): String? = when {
        !b.running -> null
        asking(b) -> if (askOf(b) == null) null else "Needs you"
        b.kind == "agent" -> "working"
        b.kind == "sleep" -> "sleeping"
        b.kind == "wait" -> "waiting"
        b.kind == "queue" -> if (b.ahead == null || b.ahead == 0) "queued, next in line" else "queued, ${b.ahead} ahead"
        else -> "under way"
    }
    fun aside(b: Beat): String? = when {
        b.status == "failed" -> oneLine(b.detail.ifEmpty { "failed" })
        b.running -> null
        b.kind == "agent" -> summaryOf(b).said?.let(::oneLine)
        b.kind == "ask" -> answerOf(b.result)?.let { a ->
            if (a.by == "user") "You answered ${a.choice}" else if (a.by.isEmpty()) "Answered ${a.choice}" else "${a.by} answered ${a.choice}"
        } ?: withdrawalOf(b.result)?.let { "withdrawn by ${it.first}" } ?: "nobody answered"
        b.kind == "run" -> b.child?.let { c -> (list.find(c.environmentId, c.id) ?: c).phase }
        b.kind == "step" -> lines(b.result, 1).firstOrNull()
        else -> null
    }
    fun time(b: Beat) = if (b.running) null else stepTime(b.endMs - b.startMs)
    fun open(name: String) = openStep(theme, overlays, rows, name, list, host, environmentId)

    val count = rows.size + asks.count { a -> rows.none { r -> r.beats().any { it.name == a.name && it.running } } } + (if (ended && run.status != "completed") 1 else 0)
    var index = 0
    fun railOf(): Rail {
        val i = index++
        return Rail(first = i == 0, last = i == count - 1 && ended)
    }
    for (r in rows) {
        val rail = railOf()
        when (r) {
            is QuickSteps -> item("q" + r.steps.first().name) {
                val names = r.steps.map { it.name }
                FlowLine(theme, Tone.Done, if (names.size <= 2) names.joinToString(" · ") else names.take(2).joinToString(" · ") + " and ${names.size - 2} more", null, false, null, Tone.Done, stepTime(maxOf(0, r.endMs - r.startMs)), rail) { open(names.first()) }
            }
            is Together -> item("t" + r.beats.first().name) {
                val running = r.beats.count { it.running }
                val working = r.beats.any { it.running && !it.quiet }
                val tone = when {
                    r.beats.any(::asking) -> Tone.Input
                    working -> Tone.Working
                    running > 0 -> Tone.Quiet
                    r.beats.any { it.status == "failed" } -> Tone.Failed
                    else -> Tone.Done
                }
                Column {
                    FlowLine(theme, tone, "${r.beats.size} in parallel", null, false, if (working) "$running running" else null, Tone.Working, if (running > 0) null else stepTime(r.beats.maxOf { it.endMs } - r.beats.minOf { it.startMs }), rail.copy(last = false), onClick = null)
                    for (b in r.beats) {
                        FlowLine(theme, tone(b), b.child?.title ?: b.name, aside(b), b.status == "failed", verb(b), if (asking(b)) Tone.Input else if (b.quiet) Tone.Quiet else Tone.Working, time(b), rail.copy(first = false, last = rail.last && b === r.beats.last()), sub = true) { open(b.name) }
                        askOf(b)?.let { AskUnder(theme, list, overlays, host, it, run) }
                    }
                }
            }
            is Beat -> item("b" + r.name) {
                Column {
                    FlowLine(theme, tone(r), r.child?.title ?: r.name, aside(r), r.status == "failed", verb(r), if (asking(r)) Tone.Input else if (r.quiet) Tone.Quiet else Tone.Working, time(r), rail) { open(r.name) }
                    askOf(r)?.let { AskUnder(theme, list, overlays, host, it, run) }
                }
            }
        }
    }
    for (a in asks) if (rows.none { r -> r.beats().any { it.name == a.name && it.running } }) {
        val rail = railOf()
        item("l" + a.key) {
            Column {
                FlowLine(theme, Tone.Input, a.name, null, false, "Needs you", Tone.Input, null, rail, onClick = null)
                AskUnder(theme, list, overlays, host, a, run)
            }
        }
    }
    if (ended && run.status != "completed") {
        val rail = railOf()
        item("end") { FlowLine(theme, Tone.Ended, run.words, run.detail.ifEmpty { null }, false, null, Tone.Quiet, null, rail, onClick = null) }
    }
}

private fun FlowRow.beats(): List<Beat> = when (this) {
    is Beat -> listOf(this)
    is Together -> beats
    is QuickSteps -> emptyList()
}

private data class Rail(val first: Boolean, val last: Boolean)

@Composable
private fun AskUnder(theme: Theme, list: WorkflowsModel, overlays: Overlays, host: WorkflowHost, a: Ask, run: Run) = Box(Modifier.padding(start = 32.dp)) { AskCard(theme, list, overlays, host, a, run) }

@Composable
private fun FlowLine(
    theme: Theme, tone: Tone, name: String, aside: String?, asideFailed: Boolean, verb: String?, verbTone: Tone, time: String?, rail: Rail,
    sub: Boolean = false, onClick: (() -> Unit)?,
) {
    val line = theme.stroke.subtle
    val height = if (sub) SubHeight else RowHeight
    val live = tone == Tone.Working || tone == Tone.Input
    Row(
        (if (onClick != null) Modifier.tap(theme, onClick = onClick) else Modifier).fillMaxWidth().height(height).drawBehind {
            val x = RailX.toPx()
            val mid = size.height / 2
            if (!(rail.first && rail.last)) drawLine(line, Offset(x, if (rail.first) mid else 0f), Offset(x, if (rail.last) mid else size.height), 2.dp.toPx())
            if (sub) drawLine(line, Offset(x + 9.dp.toPx(), 0f), Offset(x + 9.dp.toPx(), size.height), 2.dp.toPx())
        }.padding(start = 20.dp, end = 20.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        if (sub) Box(Modifier.padding(start = 24.dp).size(10.dp)) { Dot(theme, tone) } else Mark(theme, tone)
        Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(name, if (live) Type.labelL else Type.bodyM, if (live) theme.text.primary else theme.text.secondary, Modifier.weight(1f, fill = false).widthIn(max = 220.dp), maxLines = 1)
            if (aside != null) Text(aside, Type.labelM, if (asideFailed) theme.status.dangerText else theme.text.tertiary, Modifier.weight(1f, fill = false), maxLines = 1)
        }
        if (verb != null) Text(verb, Type.labelM, ink(theme, verbTone), maxLines = 1)
        Text(time.orEmpty(), Type.labelS, theme.text.tertiary, Modifier.widthIn(min = 32.dp))
    }
}

private fun ink(theme: Theme, tone: Tone): Color = when (tone) {
    Tone.Working -> theme.accent.text
    Tone.Input -> theme.status.warning
    Tone.Failed -> theme.status.dangerText
    else -> theme.text.tertiary
}

/** A step's place on the rail: a ring, filled while it works, ticked when it is done. */
@Composable
private fun Mark(theme: Theme, tone: Tone) {
    val ring = ink(theme, tone)
    val back = theme.bg.base
    val muted = theme.text.tertiary
    Canvas(Modifier.size(20.dp)) {
        val c = Offset(size.width / 2, size.height / 2)
        val w = 1.6.dp.toPx()
        drawCircle(back, 8.2.dp.toPx(), c)
        drawCircle(
            ring.copy(alpha = if (tone == Tone.Done || tone == Tone.Quiet || tone == Tone.Ended) 0.5f else 1f), 8.2.dp.toPx(), c,
            style = Stroke(w, pathEffect = if (tone == Tone.Input) PathEffect.dashPathEffect(floatArrayOf(2.6.dp.toPx(), 2.2.dp.toPx())) else null),
        )
        val u = size.width / 20
        when (tone) {
            Tone.Working, Tone.Input, Tone.Quiet -> drawCircle(ring.copy(alpha = if (tone == Tone.Quiet) 0.6f else 1f), 3.4.dp.toPx(), c)
            Tone.Done -> {
                drawLine(muted, Offset(6.3f * u, 10.3f * u), Offset(8.8f * u, 12.7f * u), 1.8.dp.toPx(), StrokeCap.Round)
                drawLine(muted, Offset(8.8f * u, 12.7f * u), Offset(13.7f * u, 7.7f * u), 1.8.dp.toPx(), StrokeCap.Round)
            }
            Tone.Failed -> {
                drawLine(ring, Offset(10 * u, 6.2f * u), Offset(10 * u, 10.8f * u), 1.8.dp.toPx(), StrokeCap.Round)
                drawLine(ring, Offset(10 * u, 13.6f * u), Offset(10 * u, 13.7f * u), 1.8.dp.toPx(), StrokeCap.Round)
            }
            Tone.Ended -> drawLine(muted, Offset(6.6f * u, 10 * u), Offset(13.4f * u, 10 * u), 1.6.dp.toPx())
        }
    }
}

/** A parallel step: a small dot, filled while it works or once it is done. */
@Composable
private fun Dot(theme: Theme, tone: Tone) {
    val color = ink(theme, tone)
    val back = theme.bg.base
    Canvas(Modifier.size(10.dp)) {
        val c = Offset(size.width / 2, size.height / 2)
        if (tone == Tone.Quiet) {
            drawCircle(back, 4.dp.toPx(), c)
            drawCircle(color, 4.dp.toPx(), c, style = Stroke(2.dp.toPx()))
        } else drawCircle(color.copy(alpha = if (tone == Tone.Done) 0.45f else 1f), 4.dp.toPx(), c)
    }
}

/** T3 `WorkflowStepSheet`: a beat's card, or a pill of quick steps opened by any of its names. */
private fun openStep(theme: Theme, overlays: Overlays, rows: List<FlowRow>, name: String, list: WorkflowsModel, host: WorkflowHost, environmentId: String) {
    val quick = rows.filterIsInstance<QuickSteps>().firstOrNull { q -> q.steps.any { it.name == name } }
    val beat = rows.flatMap { it.beats() }.firstOrNull { it.name == name }
    val title = quick?.steps?.takeIf { it.size > 1 }?.joinToString(" · ") { it.name } ?: name
    overlays.openSheet(title) { sheet ->
        Column(Modifier.fillMaxWidth().sheetBottom(16.dp)) {
            SectionHeader(theme, title, place = HeaderPlace.Sheet)
            when {
                quick != null -> QuickCard(theme, quick)
                beat != null -> BeatCard(theme, beat, list, host, environmentId) { sheet.close() }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Facts(theme: Theme, facts: List<Fact>) {
    if (facts.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (f in facts) Row(Modifier.surface(theme.bg.inset, radius = 6.dp).padding(horizontal = 8.dp, vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
            Text(f.label, Type.labelS, theme.text.tertiary, maxLines = 1)
            Text(f.value, Type.labelS, theme.text.primary, maxLines = 2)
        }
    }
}

@Composable
private fun Card(theme: Theme, content: @Composable () -> Unit) = Column(
    Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().surface(theme.bg.raised, theme.stroke.subtle, 16.dp).padding(16.dp), Arrangement.spacedBy(8.dp),
) { content() }

@Composable
private fun QuickCard(theme: Theme, q: QuickSteps) = Card(theme) {
    for (s in q.steps) Column(Modifier.padding(bottom = 4.dp), Arrangement.spacedBy(4.dp)) {
        Text(s.name, Type.labelL, theme.text.primary)
        val all = lines(s.result)
        Facts(theme, all.mapNotNull { l -> l.indexOf(": ").takeIf { it > 0 }?.let { Fact(l.substring(0, it), l.substring(it + 2)) } })
        for (l in all.filter { ": " !in it }) Text(l, Type.bodyM, theme.text.secondary)
    }
}

/** T3 `BeatCard`: all of one step — what it said, its facts, and where to read more. */
@Composable
private fun BeatCard(theme: Theme, b: Beat, list: WorkflowsModel, host: WorkflowHost, environmentId: String, close: () -> Unit) = Card(theme) {
    val summary = remember(b) { summaryOf(b) }
    val answer = if (b.kind == "ask") answerOf(b.result) else null
    val withdrawn = if (b.kind == "ask") withdrawalOf(b.result) else null
    Text(
        if (b.running) "Working" else if (b.status == "failed") (if (b.attempts > 1) "Failed after ${b.attempts}" else "Failed") else "Done",
        Type.labelM, if (b.status == "failed") theme.status.dangerText else theme.text.tertiary,
    )
    if (answer != null) Text("Answered ${answer.choice}" + if (answer.reason.isEmpty()) "" else ": ${answer.reason}", Type.bodyM, theme.text.primary)
    if (answer != null && answer.by.isNotEmpty()) Text(if (answer.by == "user") "by you" else "by ${answer.by}", Type.labelM, theme.text.tertiary)
    if (withdrawn != null) Text("Withdrawn by ${withdrawn.first}" + if (withdrawn.second.isEmpty()) "." else ": ${withdrawn.second}", Type.bodyM, theme.text.primary)
    b.child?.let { Text(it.title, Type.bodyM, theme.text.secondary, maxLines = 2) }
    summary.said?.let { s -> Prose(theme, remember(s) { ProseText.of(s) }, onLink = host::link) }
    if (b.status == "failed" && b.detail.isNotEmpty()) Text(b.detail, Type.bodyM, theme.status.dangerText)
    if (answer == null) Facts(theme, summary.facts)
    if (b.threadId != null || b.child != null) Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp)) {
        b.threadId?.let { id -> Button(theme, if (b.running) "Watch live" else "Transcript", small = true) { close(); host.thread(environmentId, id) } }
        b.child?.let { c -> Button(theme, "Open run", small = true) { close(); host.run(c.environmentId, c.id) } }
    }
}
