package dev.terncode.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews
import dev.terncode.MainActivity
import dev.terncode.R
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.live.Arrivals
import dev.terncode.live.Shortcuts
import kotlin.math.ceil

/** A widget as the home screen draws it: only what fits is there, and whole. */
internal class HomeWidgetViews(private val context: Context, private val place: Int) {
    private val scale = context.resources.configuration.fontScale

    /** Upright and lying down: the home screen takes the one it needs. */
    fun views(widget: HomeWidget, taps: WidgetTaps, options: Bundle?): RemoteViews {
        fun size(name: String, usual: Int) = options?.getInt(name)?.takeIf { it > 0 } ?: usual
        val upright = one(widget, taps, size(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180), size(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 220))
        val lying = one(widget, taps, size(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 260), size(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110))
        return RemoteViews(lying, upright)
    }

    /** No widget to show: what to do about it. */
    fun words(text: Int, tap: Intent): RemoteViews = RemoteViews(context.packageName, R.layout.widget_home).apply {
        setTextViewText(R.id.home_title, context.getString(R.string.widget_home_name))
        setViewVisibility(R.id.home_time, View.GONE)
        setViewVisibility(R.id.home_none, View.VISIBLE)
        setTextViewText(R.id.home_none, context.getString(text))
        setOnClickPendingIntent(android.R.id.background, activity(tap))
    }

    private fun one(widget: HomeWidget, taps: WidgetTaps, width: Int, height: Int): RemoteViews = RemoteViews(context.packageName, R.layout.widget_home).apply {
        setTextViewText(R.id.home_title, widget.title)
        // With its day: nothing draws the widget again when the day ends.
        val at = widget.written?.takeIf { width >= WIDE }
        setViewVisibility(R.id.home_time, if (at == null) View.GONE else View.VISIBLE)
        if (at != null) setTextViewText(R.id.home_time, DateUtils.formatDateTime(context, at.toEpochMilli(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL or DateUtils.FORMAT_NO_YEAR))
        setViewVisibility(R.id.home_none, View.GONE)
        setOnClickPendingIntent(android.R.id.background, activity(opens(context, widget)))
        val inner = width - PADDING
        var left = height - PADDING - text(15)
        for ((i, part) in widget.parts.withIndex()) {
            if (part is WidgetPart.Checks) {
                val lines = part.items.take((left / item()).toInt().coerceAtLeast(if (i == 0) 1 else 0))
                for (item in lines) addView(R.id.home_body, check(widget, part, item, taps))
                left -= lines.size * item()
                if (lines.size < part.items.size) break
            } else {
                left -= tall(part, inner)
                if (left < 0 && i > 0) break
                view(widget, part, taps)?.let { addView(R.id.home_body, it) }
            }
        }
    }

    private fun text(size: Int, lines: Int = 1) = ceil(size * scale * LINE) * lines

    private fun item() = maxOf(32f, text(14))

    /** About how much room it takes, in dp. */
    private fun tall(part: WidgetPart, width: Int): Float = when (part) {
        is WidgetPart.Words -> when (part.style) {
            WidgetStyle.Title -> wrapped(part.text, 15, 2, width)
            WidgetStyle.Body -> wrapped(part.text, 14, 3, width)
            WidgetStyle.Caption -> wrapped(part.text, 12, 2, width)
            WidgetStyle.Metric -> text(28)
        } + 6
        is WidgetPart.Gauge -> text(13) + 16
        is WidgetPart.Button -> 42f
        is WidgetPart.Counter -> maxOf(42f, text(17) + 6)
        is WidgetPart.Side -> part.cells.maxOf { tall(it, width / part.cells.size - 8) }
        is WidgetPart.Checks -> part.items.size * item()
    }

    private fun wrapped(words: String, size: Int, most: Int, width: Int) = text(size, ceil(words.length * size * scale * GLYPH / width.coerceAtLeast(20)).toInt().coerceIn(1, most))

    private fun layout(id: Int) = RemoteViews(context.packageName, id)

    private fun view(widget: HomeWidget, part: WidgetPart, taps: WidgetTaps): RemoteViews? = when (part) {
        is WidgetPart.Words -> layout(
            when (part.style) {
                WidgetStyle.Title -> R.layout.widget_home_title
                WidgetStyle.Body -> R.layout.widget_home_body
                WidgetStyle.Caption -> R.layout.widget_home_caption
                WidgetStyle.Metric -> R.layout.widget_home_metric
            },
        ).apply {
            setTextViewText(R.id.home_text, part.text)
            ink(R.id.home_text, part.tone)
        }
        is WidgetPart.Gauge -> layout(R.layout.widget_home_gauge).apply {
            setTextViewText(R.id.home_text, part.label)
            setTextViewText(R.id.home_said, part.said)
            setProgressBar(R.id.home_bar, 1000, (part.value * 1000).toInt(), false)
            // Before Android 12 a bar has one colour, and the words beside it say the tone.
            if (Build.VERSION.SDK_INT >= 31) setColorStateList(R.id.home_bar, "setProgressTintList", colour(part.tone))
            ink(R.id.home_said, part.tone)
        }
        is WidgetPart.Button -> layout(R.layout.widget_home_button).apply {
            setTextViewText(R.id.home_text, part.label)
            ink(R.id.home_text, if (part.act == null) WidgetTone.Secondary else part.tone)
            part.act?.let { setOnClickPendingIntent(R.id.home_text, act(widget, it)) }
        }
        is WidgetPart.Counter -> layout(R.layout.widget_home_counter).apply {
            val value = taps.value(part)
            setTextViewText(R.id.home_text, part.label)
            setTextViewText(R.id.home_said, "%,d".format(value))
            ink(R.id.home_said, part.tone)
            setContentDescription(R.id.home_less, context.getString(R.string.widget_home_less, part.label))
            setContentDescription(R.id.home_more, context.getString(R.string.widget_home_more, part.label))
            setOnClickPendingIntent(R.id.home_less, tap(HomeWidgetReceiver.count(context, widget.key, part, value, -part.step)))
            setOnClickPendingIntent(R.id.home_more, tap(HomeWidgetReceiver.count(context, widget.key, part, value, part.step)))
        }
        is WidgetPart.Side -> layout(R.layout.widget_home_row).apply {
            for (cell in part.cells) view(widget, cell, taps)?.let { inner -> addView(R.id.home_row, layout(R.layout.widget_home_cell).apply { addView(R.id.home_cell, inner) }) }
        }
        is WidgetPart.Checks -> null
    }

    private fun check(widget: HomeWidget, list: WidgetPart.Checks, item: WidgetPart.Item, taps: WidgetTaps): RemoteViews = layout(R.layout.widget_home_item).apply {
        val done = taps.done(list.at, item)
        setTextViewText(R.id.home_text, item.text)
        setTextViewText(R.id.home_said, item.detail)
        setViewVisibility(R.id.home_said, if (item.detail.isEmpty()) View.GONE else View.VISIBLE)
        ink(R.id.home_text, if (done == true) WidgetTone.Secondary else WidgetTone.Primary)
        setViewVisibility(R.id.home_mark, if (done == null && !list.toggles) View.GONE else View.VISIBLE)
        setImageViewResource(R.id.home_mark, if (done == true) R.drawable.widget_home_done else R.drawable.widget_home_open)
        setContentDescription(R.id.home_mark, context.getString(if (done == true) R.string.widget_home_done else R.string.widget_home_open))
        if (list.toggles) setOnClickPendingIntent(R.id.home_item, tap(HomeWidgetReceiver.check(context, widget.key, list.at, item, done != true)))
    }

    private fun RemoteViews.ink(view: Int, tone: WidgetTone) {
        if (Build.VERSION.SDK_INT >= 31) setColor(view, "setTextColor", colour(tone)) else setTextColor(view, context.getColor(colour(tone)))
    }

    private fun colour(tone: WidgetTone) = when (tone) {
        WidgetTone.Primary -> R.color.widget_text
        WidgetTone.Secondary -> R.color.widget_quiet
        WidgetTone.Accent -> R.color.widget_accent_text
        WidgetTone.Success -> R.color.widget_success
        WidgetTone.Warning -> R.color.widget_warning
        WidgetTone.Danger -> R.color.widget_danger
    }

    /** A page goes to the browser and nowhere else; the rest is done by the app, behind a door that is closed to others. */
    private fun act(widget: HomeWidget, act: WidgetAct): PendingIntent = activity(
        when (act) {
            is WidgetAct.Web -> Intent(Intent.ACTION_VIEW, Uri.parse(act.url)).addCategory(Intent.CATEGORY_BROWSABLE)
            is WidgetAct.Prompt -> HomeWidgetAct.intent(context, widget, act)
            is WidgetAct.RunTask -> HomeWidgetAct.intent(context, widget, act)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    private fun activity(intent: Intent) = PendingIntent.getActivity(context, place, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun tap(intent: Intent) = PendingIntent.getBroadcast(context, place, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    companion object {
        /** The thread that wrote it, else the app. */
        fun opens(context: Context, widget: HomeWidget): Intent = widget.threadId?.let { Shortcuts.open(context, Arrivals.thread(ThreadKey(widget.environmentId, it))) } ?: app(context)

        fun app(context: Context): Intent = Intent(Intent.ACTION_MAIN, null, context, MainActivity::class.java).addCategory(Intent.CATEGORY_LAUNCHER)

        /** For the launcher's question whether to add it. */
        fun preview(context: Context, widget: HomeWidget): RemoteViews = HomeWidgetViews(context, 0).one(widget, WidgetTaps.NONE, 260, 220)

        private const val PADDING = 28
        private const val WIDE = 200
        private const val LINE = 1.36f
        private const val GLYPH = 0.52f
    }
}
