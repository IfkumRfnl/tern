package dev.terncode.live

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.view.View
import android.widget.RemoteViews
import dev.terncode.R
import dev.terncode.feature.usage.LimitAccount

/** The limits of the accounts, as the app last knew them: the fullest first. */
class UsageWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, views(context, shown))
    }

    internal companion object {
        private class Line(val name: String, val used: Int)

        @Volatile
        private var shown: List<Line>? = null

        /** What was used instead of what is left, as Settings has it. */
        @Volatile
        private var isUsed = false
        private val ROWS = intArrayOf(R.id.usage_row1, R.id.usage_row2, R.id.usage_row3, R.id.usage_row4)
        private val NAMES = intArrayOf(R.id.usage_name1, R.id.usage_name2, R.id.usage_name3, R.id.usage_name4)
        private val PARTS = intArrayOf(R.id.usage_part1, R.id.usage_part2, R.id.usage_part3, R.id.usage_part4)
        private val BARS = intArrayOf(R.id.usage_bar1, R.id.usage_bar2, R.id.usage_bar3, R.id.usage_bar4)

        /** Any thread. */
        fun show(context: Context, accounts: List<LimitAccount>) {
            val lines = accounts.flatMap { a -> a.windows.map { Line("${a.title} · ${it.label}", it.used) } }.sortedByDescending { it.used }.take(ROWS.size)
            if (lines.map { it.name to it.used } == shown?.map { it.name to it.used }) return
            shown = lines
            redraw(context)
        }

        /** Any thread. */
        fun count(context: Context, used: Boolean) {
            if (used == isUsed) return
            isUsed = used
            redraw(context)
        }

        private fun redraw(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            for (id in manager.getAppWidgetIds(ComponentName(context, UsageWidget::class.java))) manager.updateAppWidget(id, views(context, shown))
        }

        private fun views(context: Context, lines: List<Line>?): RemoteViews = RemoteViews(context.packageName, R.layout.widget_usage).apply {
            setOnClickPendingIntent(R.id.usage_root, PendingIntent.getActivity(context, 10, Shortcuts.open(context, Arrivals.USAGE), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            setViewVisibility(R.id.usage_none, if (lines.isNullOrEmpty()) View.VISIBLE else View.GONE)
            setTextViewText(R.id.usage_none, context.getString(if (lines == null) R.string.widget_unknown else R.string.widget_none))
            for (i in ROWS.indices) {
                val line = lines?.getOrNull(i)
                setViewVisibility(ROWS[i], if (line == null) View.GONE else View.VISIBLE)
                if (line == null) continue
                setTextViewText(NAMES[i], line.name)
                val part = if (isUsed) line.used else (100 - line.used).coerceAtLeast(0)
                setTextViewText(PARTS[i], "$part%")
                setContentDescription(PARTS[i], "$part percent ${if (isUsed) "used" else "left"}")
                setProgressBar(BARS[i], 100, part, false)
            }
        }
    }
}
