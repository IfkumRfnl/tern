package dev.terncode.widgets

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.terncode.live.Backend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The agents' widgets in this process. */
internal object HomeWidgets {
    private val made = MutableStateFlow<HomeWidgetDesk?>(null)

    /** Null until the app has shown itself: a process that only draws the home screen follows no machine. */
    val running: StateFlow<HomeWidgetDesk?> get() = made
    val desk: HomeWidgetDesk? get() = made.value

    /** Main thread, once, after the first frame. */
    fun start(context: Context, backend: Backend) {
        if (desk != null) return
        val handler = Handler(Looper.getMainLooper())
        val draw = Runnable { HomeWidgetProvider.later { HomeWidgetProvider.draw(context) } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val now = HomeWidgetDesk(HomeWidgetStore.of(context), scope, backend::calls, backend::notice) {
            handler.removeCallbacks(draw)
            handler.postDelayed(draw, DRAW_MILLIS)
        }
        made.value = now
        now.follow(backend)
        scope.launch {
            now.states.first { all -> all.values.any { it == WidgetsState.Here } }
            HomeWidgetProvider.later { HomeWidgetProvider.offer(context) }
        }
    }

    private const val DRAW_MILLIS = 300L
}
