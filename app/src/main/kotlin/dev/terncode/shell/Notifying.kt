package dev.terncode.shell

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.settings.NotificationsPage
import dev.terncode.feature.settings.NotifyAccess
import dev.terncode.feature.settings.PrefsSource
import dev.terncode.live.AwayWatch

/** Settings, Notifications: what Android has to say about it, looked at anew whenever the user comes back from there. */
@SuppressLint("BatteryLife")
@Composable
internal fun Notifying(theme: Theme, prefs: PrefsSource, onBack: () -> Unit) {
    val context = LocalContext.current
    var access by remember { mutableStateOf(look(context)) }
    LifecycleResumeEffect(Unit) {
        access = look(context)
        onPauseOrDispose { }
    }
    fun system() = open(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { given ->
        access = look(context)
        // Android asks twice at most; after that only its settings help.
        if (given) prefs.change { it.copy(notifies = true) } else system()
    }
    NotificationsPage(
        theme, prefs, access,
        onAllow = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else system() },
        onSystem = ::system,
        onBattery = { open(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))) },
        onBack = onBack,
    )
}

private fun look(context: Context) = NotifyAccess(
    AwayWatch.mayPost(context),
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == false,
    Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco"),
)

private fun open(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }
}
