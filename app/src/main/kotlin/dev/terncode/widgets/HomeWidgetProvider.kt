// What a tap on the home screen does, and the choice of a widget that is pinned, follow T3 Code apps/mobile-nitro
// HomeWidgetEditReceiver.kt and HomeWidgetPinnedReceiver.kt at bd8b92385 (MIT, see NOTICE).
package dev.terncode.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import dev.terncode.R
import java.util.concurrent.Executors

/** An agent's widget on the home screen, drawn from what is kept. It asks no machine and wakes nothing. */
class HomeWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = off { draw(context, ids) }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle?) = off { draw(context, intArrayOf(id)) }

    override fun onDeleted(context: Context, ids: IntArray) = off { HomeWidgetStore.of(context).left(ids) }

    internal companion object {
        private val quiet = Executors.newSingleThreadExecutor { Thread(it, "tern-widgets").apply { isDaemon = true } }

        /** Files are read off the main thread, and the process stays until they are. */
        fun BroadcastReceiver.off(work: () -> Unit) {
            val pending = goAsync()
            later {
                try {
                    work()
                } finally {
                    pending?.finish()
                }
            }
        }

        fun later(work: () -> Unit) = quiet.execute {
            try {
                work()
            } catch (e: RuntimeException) {
                Log.w("tern", "widget: ${e.javaClass.name}")
            }
        }

        private fun name(context: Context) = ComponentName(context, HomeWidgetProvider::class.java)

        fun isPlaced(context: Context, id: Int): Boolean = AppWidgetManager.getInstance(context)?.getAppWidgetIds(name(context))?.contains(id) == true

        /** All that stand on the home screen. Not on the main thread. */
        fun draw(context: Context) = AppWidgetManager.getInstance(context)?.getAppWidgetIds(name(context))?.takeIf { it.isNotEmpty() }?.let { draw(context, it) } ?: Unit

        fun draw(context: Context, ids: IntArray) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val store = HomeWidgetStore.of(context)
            val all = store.all()
            for (id in ids) {
                val views = HomeWidgetViews(context, id)
                val chosen = store.chosen(id)
                val widget = if (chosen == null) all.firstOrNull() else all.firstOrNull { it.key == chosen }
                try {
                    manager.updateAppWidget(
                        id,
                        when {
                            widget != null -> views.views(widget, store.taps(widget.key), manager.getAppWidgetOptions(id))
                            chosen == null -> views.words(R.string.widget_home_none, HomeWidgetViews.app(context))
                            else -> views.words(R.string.widget_home_gone, HomeWidgetChooser.intent(context, id))
                        },
                    )
                } catch (e: RuntimeException) {
                    // An agent wrote it, and a launcher draws it: neither may take the app with it.
                    Log.w("tern", "draw a widget: ${e.javaClass.name}")
                    manager.updateAppWidget(id, views.words(R.string.widget_home_broken, HomeWidgetViews.app(context)))
                }
            }
        }

        /** The phone's list of widgets has this one only once a machine knows of such widgets. Not on the main thread. */
        fun offer(context: Context) {
            val packages = context.packageManager
            if (packages.getComponentEnabledSetting(name(context)) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) packages.setComponentEnabledSetting(name(context), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        }

        /** Asks the launcher to put [widget] on the home screen; the launcher asks the user. False when it cannot. */
        fun pin(context: Context, widget: HomeWidget): Boolean {
            val manager = AppWidgetManager.getInstance(context) ?: return false
            return try {
                offer(context)
                val told = PendingIntent.getBroadcast(context, 0, HomeWidgetReceiver.pinned(context, widget.key), PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(name(context), Bundle().apply { putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, HomeWidgetViews.preview(context, widget)) }, told)
            } catch (_: RuntimeException) {
                false
            }
        }
    }
}

/** Taps on the home screen, and the launcher's word that a widget was added. Only for intents that this app has made. */
class HomeWidgetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(KEY) ?: return
        with(HomeWidgetProvider) {
            off {
                val store = HomeWidgetStore.of(context)
                when (intent.action) {
                    PINNED -> {
                        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                        if (isPlaced(context, id)) {
                            store.choose(id, key)
                            draw(context, intArrayOf(id))
                        }
                    }
                    CHECK -> tapped(context, store, key) { it.toggled(intent.getIntExtra(ELEMENT, -1), intent.getIntExtra(ITEM, -1), intent.getStringExtra(WORDS).orEmpty(), intent.getBooleanExtra(DONE, false)) }
                    COUNT -> tapped(context, store, key) { it.counted(intent.getIntExtra(ELEMENT, -1), intent.getStringExtra(WORDS).orEmpty(), intent.getLongExtra(VALUE, 0), intent.getLongExtra(BY, 0)) }
                }
            }
        }
    }

    private fun tapped(context: Context, store: HomeWidgetStore, key: String, change: (WidgetTaps) -> WidgetTaps) {
        store.tap(key, change)
        HomeWidgetProvider.draw(context)
        HomeWidgets.desk?.tapped()
    }

    internal companion object {
        private const val PINNED = "dev.terncode.widgets.PINNED"
        private const val CHECK = "dev.terncode.widgets.CHECK"
        private const val COUNT = "dev.terncode.widgets.COUNT"
        private const val KEY = "key"
        private const val ELEMENT = "element"
        private const val ITEM = "item"
        private const val WORDS = "words"
        private const val DONE = "done"
        private const val VALUE = "value"
        private const val BY = "by"

        /** The address only tells one pending intent from the other: extras do not. */
        private fun intent(context: Context, action: String, key: String, vararg at: Any) =
            Intent(action, Uri.Builder().scheme("tern-widget").opaquePart((listOf(key) + at).joinToString("/")).build(), context, HomeWidgetReceiver::class.java).putExtra(KEY, key)

        fun pinned(context: Context, key: String) = intent(context, PINNED, key)

        fun check(context: Context, key: String, element: Int, item: WidgetPart.Item, done: Boolean) =
            intent(context, CHECK, key, element, item.at).putExtra(ELEMENT, element).putExtra(ITEM, item.at).putExtra(WORDS, item.name).putExtra(DONE, done)

        fun count(context: Context, key: String, counter: WidgetPart.Counter, value: Long, by: Long) =
            intent(context, COUNT, key, counter.at, if (by < 0) "less" else "more").putExtra(ELEMENT, counter.at).putExtra(WORDS, counter.name).putExtra(VALUE, value).putExtra(BY, by)
    }
}
