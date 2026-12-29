package dev.terncode.widgets

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.divider
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.tokens.AccentChoice
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.shell.AppModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which widget a place on the home screen shows. Asked by the launcher, or by a tap on a place whose widget is gone. */
class HomeWidgetChooser : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppModel.wanted()
        val place = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        // Unless one is chosen, nothing is added.
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, place))
        if (place == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        enableEdgeToEdge()
        val store = HomeWidgetStore.of(this)
        setContent {
            val theme = ThemeMode.System.resolve(isSystemInDarkTheme(), AccentChoice.Blue)
            val widgets by store.shown.collectAsState()
            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) { store.all() }
                // The kept ones are there; from here on the machines say what they have now.
                withContext(Dispatchers.IO) { AppModel.of(null, WAIT_MILLIS) }?.phone?.start()
            }
            Page(theme, "Choose a widget", ::finish) {
                if (widgets.isEmpty()) item("none") { PageWords(theme, "No agent has made a widget yet. Ask one for a home screen widget, such as a build status or a checklist.") }
                else item("all") {
                    CardGroup(theme) {
                        Column {
                            widgets.forEachIndexed { i, w ->
                                ListRow(theme, w.title, if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, sub = listOf(w.machine, w.summary).filter { it.isNotEmpty() }.joinToString(" · "), onClick = { chosen(place, w) })
                            }
                        }
                    }
                }
            }
        }
    }

    private fun chosen(place: Int, widget: HomeWidget) {
        val context = applicationContext
        HomeWidgetProvider.later {
            HomeWidgetStore.of(context).choose(place, widget.key)
            HomeWidgetProvider.draw(context, intArrayOf(place))
        }
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, place))
        finish()
    }

    internal companion object {
        private const val WAIT_MILLIS = 10_000L

        fun intent(context: Context, place: Int): Intent =
            Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE, Uri.parse("tern-widget:choose/$place"), context, HomeWidgetChooser::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, place).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
