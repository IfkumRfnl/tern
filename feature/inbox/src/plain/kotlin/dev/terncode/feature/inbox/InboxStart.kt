package dev.terncode.feature.inbox

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.feature.inbox.model.InboxSource

/**
 * How the inbox starts. This is the release and debug side. The bench build has its own, with measurements, and made-up
 * threads for those who ask.
 */
object InboxStart {
    /** Other data asked for by the intent: bench only. */
    @Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
    fun asked(intent: Intent): InboxSource? = null

    /** Off the main thread, while the activity starts. */
    fun warm(context: Context, source: InboxSource) = warmInbox(context, source.state.value)

    @Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
    fun themeMode(intent: Intent?): ThemeMode = ThemeMode.System

    @Suppress("UNUSED_PARAMETER")
    @Composable
    fun Scaled(intent: Intent?, content: @Composable () -> Unit) = content()

    @Suppress("UNUSED_PARAMETER")
    fun attach(activity: Activity, model: InboxModel, loaded: () -> List<String>) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun told(intent: Intent) = Unit
}
