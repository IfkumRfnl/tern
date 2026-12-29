// The fixed vocabulary of the widgets agents make follows T3 Code packages/contracts/src/homeWidget.ts, and which taps are
// still open apps/mobile-nitro/src/widgets/homeWidgets.ts (unsyncedHomeWidgetEdits), at bd8b92385 (MIT, see NOTICE).
package dev.terncode.widgets

import dev.terncode.calls.asText
import dev.terncode.calls.double
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.items
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.live.Arrivals
import java.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class WidgetTone { Primary, Secondary, Accent, Success, Warning, Danger }

internal enum class WidgetStyle { Title, Body, Caption, Metric }

/** What a button may do, and nothing else: a web page, words to the thread that made the widget, one of the user's scheduled tasks. */
internal sealed interface WidgetAct {
    data class Web(val url: String) : WidgetAct
    data class Prompt(val text: String) : WidgetAct
    data class RunTask(val id: String) : WidgetAct

    companion object {
        /** Null for whatever else an agent writes there: such a button is shown and does nothing. */
        fun of(o: JsonElement?): WidgetAct? = when (o.text("type")) {
            "url" -> o.text("url")?.takeIf { WEB.matches(it) }?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }?.let { Web(it.toString()) }
            "prompt" -> plain(o.words("text")).takeIf { it.isNotEmpty() }?.let { Prompt(it) }
            "runTask" -> o.text("scheduledTaskId")?.takeIf { it.isNotBlank() && it.length <= MOST_ID }?.let { RunTask(it) }
            else -> null
        }

        private val WEB = Regex("https://\\S{1,1990}")
    }
}

/** One of a widget's elements. */
internal sealed interface WidgetPart {
    class Words(val text: String, val style: WidgetStyle, val tone: WidgetTone) : WidgetPart
    class Gauge(val label: String, val value: Float, val said: String, val tone: WidgetTone) : WidgetPart
    class Button(val label: String, val act: WidgetAct?, val tone: WidgetTone) : WidgetPart

    /** [at]: which element of the widget it is, by which a tap is told to the machine. */
    class Checks(val at: Int, val items: List<Item>, val toggles: Boolean) : WidgetPart

    /** [name] is the text as the machine has it. */
    class Item(val at: Int, val name: String, val detail: String, val done: Boolean?) {
        val text = plain(name)
    }

    class Counter(val at: Int, val name: String, val value: Long, val step: Long, val tone: WidgetTone) : WidgetPart {
        val label = plain(name)
    }

    class Side(val cells: List<WidgetPart>) : WidgetPart
}

/** A widget that an agent made, as its machine says it. What it says is data: whatever it is, reading it never fails. */
internal class HomeWidget private constructor(val environmentId: String, val machine: String, val id: String, val title: String, val threadId: String?, val updatedAt: String, val parts: List<WidgetPart>, val raw: JsonObject) {
    val key: String get() = keyOf(environmentId, id)

    /** One line of what it shows. */
    val summary: String get() = parts.joinToString(" · ", transform = ::said).take(MOST_TEXT)

    private fun said(p: WidgetPart): String = when (p) {
        is WidgetPart.Words -> p.text
        is WidgetPart.Gauge -> p.label
        is WidgetPart.Button -> p.label
        is WidgetPart.Counter -> "${p.label} ${p.value}"
        is WidgetPart.Checks -> p.items.joinToString(", ") { it.text }
        is WidgetPart.Side -> p.cells.joinToString(" · ", transform = ::said)
    }

    companion object {
        fun keyOf(environmentId: String, id: String) = "$environmentId/$id"

        /** Null when it is none, or larger than the contract lets one be. */
        fun of(environmentId: String, machine: String, e: JsonElement): HomeWidget? {
            val o = e as? JsonObject ?: return null
            val id = o.text("id")?.takeIf { it.isNotBlank() && it.length <= MOST_ID && '/' !in it } ?: return null
            val title = plain(o.words("title")).ifEmpty { return null }
            if (o.toString().length > MOST_RAW) return null
            val parts = o.list("elements").take(MOST_PARTS).mapIndexedNotNull { i, p -> partOf(p, i) }
            return HomeWidget(environmentId, machine, id, title, o.text("threadId")?.takeIf { it.isNotBlank() && it.length <= MOST_ID }, o.words("updatedAt").take(64), parts, o)
        }

        /** T3 `HomeWidgetListResult`; what cannot be read is left out. */
        fun all(environmentId: String, machine: String, widgets: List<JsonElement>): List<HomeWidget> = widgets.take(MOST_WIDGETS).mapNotNull { of(environmentId, machine, it) }.distinctBy { it.id }

        private fun partOf(e: JsonElement, at: Int): WidgetPart? = when (e.text("type")) {
            "list" -> WidgetPart.Checks(at, e.list("items").take(MOST_ITEMS).mapIndexedNotNull { i, item -> itemOf(item, i) }, e.flag("toggleable")).takeIf { it.items.isNotEmpty() }
            "row" -> WidgetPart.Side(e.list("items").take(MOST_CELLS).mapNotNull(::leafOf)).takeIf { it.cells.isNotEmpty() }
            "counter" -> WidgetPart.Counter(at, e.words("label").take(MOST_NAME), (e.long("value") ?: 0).coerceIn(-SAFE, SAFE), (e.long("step") ?: 1).coerceIn(1, SAFE), tone(e, WidgetTone.Primary))
            else -> leafOf(e)
        }

        private fun itemOf(e: JsonElement, at: Int): WidgetPart.Item? = e.text("text")?.take(MOST_NAME)?.let { WidgetPart.Item(at, it, plain(e.words("detail")), e.maybe("done")) }?.takeIf { it.text.isNotEmpty() }

        private fun leafOf(e: JsonElement): WidgetPart? = when (e.text("type")) {
            "text" -> plain(e.words("text")).takeIf { it.isNotEmpty() }?.let { words ->
                val style = when (e.text("style")) {
                    "title" -> WidgetStyle.Title
                    "caption" -> WidgetStyle.Caption
                    "metric" -> WidgetStyle.Metric
                    else -> WidgetStyle.Body
                }
                WidgetPart.Words(words, style, tone(e, if (style == WidgetStyle.Caption) WidgetTone.Secondary else WidgetTone.Primary))
            }
            "gauge" -> {
                val value = (e.double("value") ?: 0.0).let { if (it.isNaN()) 0.0 else it.coerceIn(0.0, 1.0) }.toFloat()
                WidgetPart.Gauge(plain(e.words("label")), value, plain(e.words("valueText")).ifEmpty { "${Math.round(value * 100)}%" }, tone(e, WidgetTone.Accent))
            }
            "button" -> plain(e.words("label")).takeIf { it.isNotEmpty() }?.let { WidgetPart.Button(it, WidgetAct.of(e["action"]), tone(e, WidgetTone.Accent)) }
            else -> null
        }

        private fun tone(e: JsonElement, usual: WidgetTone): WidgetTone = WidgetTone.entries.firstOrNull { it.name.lowercase() == e["tone"].asText } ?: usual

        /** T3 keeps 50 at most. */
        private const val MOST_WIDGETS = 100
        private const val MOST_PARTS = 12
        private const val MOST_ITEMS = 8
        private const val MOST_CELLS = 4
        private const val MOST_NAME = 1_000
        private const val MOST_RAW = 200_000

        /** What JavaScript counts exactly: the machine keeps a counter within it. */
        const val SAFE = 9_007_199_254_740_991L
    }
}

private const val MOST_ID = 256
private const val MOST_TEXT = 200

/** On one line, without what is not seen, and never longer than T3 lets it be. */
private fun plain(raw: String): String {
    val shown = Arrivals.visible(raw.take(MOST_TEXT * 5)).first.replace('\n', ' ').replace('\t', ' ')
    return if (shown.length <= MOST_TEXT) shown else shown.take(MOST_TEXT).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
}

/** When it was written; null when that is not said. */
internal val HomeWidget.written: Instant? get() = runCatching { Instant.parse(updatedAt) }.getOrNull()

/** Taps on one widget that its machine does not show yet. [rev] grows with every tap, so that one made meanwhile is not dropped. */
internal class WidgetTaps(val rev: Long, val items: List<Item> = emptyList(), val counters: List<Count> = emptyList()) {
    /** Absolute values, with the words they were tapped on: on others they count for nothing. */
    data class Item(val element: Int, val item: Int, val text: String, val done: Boolean)
    data class Count(val element: Int, val label: String, val value: Long)

    val isEmpty: Boolean get() = items.isEmpty() && counters.isEmpty()

    fun done(at: Int, item: WidgetPart.Item): Boolean? = items.firstOrNull { it.element == at && it.item == item.at && it.text == item.name }?.done ?: item.done

    fun value(c: WidgetPart.Counter): Long = counters.firstOrNull { it.element == c.at && it.label == c.name }?.value ?: c.value

    /** A second tap before the widget is drawn again brings the same [done]: what waits is turned instead. */
    fun toggled(element: Int, item: Int, text: String, done: Boolean): WidgetTaps {
        val now = items.firstOrNull { it.element == element && it.item == item && it.text == text }?.let { !it.done } ?: done
        return WidgetTaps(rev + 1, items.filter { it.element != element || it.item != item } + Item(element, item, text, now), counters)
    }

    /** From the value that waits, not the drawn one, so that quick taps add up. */
    fun counted(element: Int, label: String, drawn: Long, by: Long): WidgetTaps {
        val from = counters.firstOrNull { it.element == element && it.label == label }?.value ?: drawn
        val next = (from.coerceIn(-HomeWidget.SAFE, HomeWidget.SAFE) + by.coerceIn(-HomeWidget.SAFE, HomeWidget.SAFE)).coerceIn(-HomeWidget.SAFE, HomeWidget.SAFE)
        return WidgetTaps(rev + 1, items, counters.filter { it.element != element } + Count(element, label, next))
    }

    /** Those the machine would still take: not on what an agent has moved or renamed, nor, with [exceptShown], what [widget] shows already. */
    fun open(widget: HomeWidget, exceptShown: Boolean): WidgetTaps = WidgetTaps(
        rev,
        items.filter { t ->
            val item = widget.parts.firstNotNullOfOrNull { p -> (p as? WidgetPart.Checks)?.takeIf { it.at == t.element && it.toggles } }?.items?.firstOrNull { it.at == t.item }
            item?.name == t.text && !(exceptShown && (item.done == true) == t.done)
        },
        counters.filter { t ->
            val c = widget.parts.firstNotNullOfOrNull { p -> (p as? WidgetPart.Counter)?.takeIf { it.at == t.element } }
            c?.name == t.label && !(exceptShown && c.value == t.value)
        },
    )

    companion object {
        val NONE = WidgetTaps(0)
    }
}
