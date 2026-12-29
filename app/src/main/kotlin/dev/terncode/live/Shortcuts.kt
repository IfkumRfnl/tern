package dev.terncode.live

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import dev.terncode.MainActivity
import dev.terncode.R
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.ThreadKey
import java.util.concurrent.Executor

/**
 * The last threads behind the app's icon. They are kept on the phone and read before they are first shown, so a start
 * never wipes them (T3 appShortcutsRuntime.ts at 678a906e). Main thread.
 */
internal class Shortcuts(private val context: Context, private val worker: Executor, private val keep: (List<Triple<String, String, String>>) -> Unit = {}) {
    private val last = ArrayDeque<Pair<ThreadKey, String>>()

    /** Until what was kept is read, nothing is written over it. */
    private var isRead = false

    /** What was kept, before the first [show]; a thread opened since stays first. */
    fun kept(saved: List<Triple<String, String, String>>) {
        if (isRead) return
        isRead = true
        val opened = last.size
        for ((machine, thread, title) in saved) {
            val key = ThreadKey(machine, thread)
            if (title.isNotBlank() && last.none { it.first == key } && last.size < MOST) last.addLast(key to title)
        }
        if (opened > 0) keep(list())
    }

    private fun list() = last.map { (k, t) -> Triple(k.environmentId, k.threadId, t) }

    /** A thread was opened. */
    fun opened(key: ThreadKey, title: String) {
        if (title.isBlank() || last.firstOrNull() == key to title) return
        last.removeAll { it.first == key }
        last.addFirst(key to title)
        while (last.size > MOST) last.removeLast()
        changed()
    }

    /** A machine was taken off the phone. */
    fun forget(environmentId: String) {
        if (last.removeAll { it.first.environmentId == environmentId }) changed()
    }

    private fun changed() {
        if (isRead) keep(list())
        show()
    }

    /** A new thread first, then the last ones. */
    fun show() {
        val all = last.toList()
        worker.execute {
            val manager = context.getSystemService(ShortcutManager::class.java) ?: return@execute
            val threads = all.mapIndexed { i, (k, t) ->
                ShortcutInfo.Builder(context, "thread-${k.threadId}").setShortLabel(t.take(40)).setLongLabel(t.take(80)).setRank(i + 1)
                    .setIcon(Icon.createWithResource(context, R.drawable.ic_shortcut_thread)).setIntent(open(context, Arrivals.thread(k))).build()
            }
            val new = ShortcutInfo.Builder(context, "new").setShortLabel(context.getString(R.string.shortcut_new)).setRank(0)
                .setIcon(Icon.createWithResource(context, R.drawable.ic_shortcut_new)).setIntent(open(context, Arrivals.NEW)).build()
            runCatching { manager.dynamicShortcuts = listOf(new) + threads }
        }
    }

    companion object {
        private const val MOST = 3

        fun open(context: Context, address: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(address), context, MainActivity::class.java)
    }
}

/** What needs the user, as it was when the app last knew. */
class ThreadsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, views(context, shown))
    }

    internal companion object {
        /** Of this process: until it knows, the widget only offers a new thread. */
        @Volatile
        private var shown: List<InboxRow>? = null
        private val ROWS = intArrayOf(R.id.widget_row1, R.id.widget_row2, R.id.widget_row3, R.id.widget_row4)
        private val TITLES = intArrayOf(R.id.widget_title1, R.id.widget_title2, R.id.widget_title3, R.id.widget_title4)
        private val ABOUTS = intArrayOf(R.id.widget_about1, R.id.widget_about2, R.id.widget_about3, R.id.widget_about4)

        /** The inbox changed. Any thread. */
        fun show(context: Context, sections: List<Pair<Bucket, List<InboxRow>>>) {
            val wanted = sections.filter { it.first == Bucket.NeedsYou || it.first == Bucket.Working }.flatMap { it.second }.take(ROWS.size)
            if (wanted.map { it.key to it.title } == shown?.map { it.key to it.title }) return
            shown = wanted
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, ThreadsWidget::class.java))
            for (id in ids) manager.updateAppWidget(id, views(context, wanted))
        }

        private fun views(context: Context, rows: List<InboxRow>?): RemoteViews = RemoteViews(context.packageName, R.layout.widget_threads).apply {
            setOnClickPendingIntent(R.id.widget_new, pending(context, Arrivals.NEW, 0))
            setOnClickPendingIntent(R.id.widget_head, PendingIntent.getActivity(context, 9, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            setViewVisibility(R.id.widget_none, if (rows.isNullOrEmpty()) View.VISIBLE else View.GONE)
            setTextViewText(R.id.widget_none, context.getString(if (rows == null) R.string.widget_unknown else R.string.widget_none))
            for (i in ROWS.indices) {
                val row = rows?.getOrNull(i)
                setViewVisibility(ROWS[i], if (row == null) View.GONE else View.VISIBLE)
                if (row == null) continue
                setTextViewText(TITLES[i], row.title)
                setTextViewText(ABOUTS[i], row.project.name)
                setOnClickPendingIntent(ROWS[i], pending(context, Arrivals.thread(row.key), i + 1))
            }
        }

        private fun pending(context: Context, address: String, code: Int): PendingIntent =
            PendingIntent.getActivity(context, code, Shortcuts.open(context, address), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
