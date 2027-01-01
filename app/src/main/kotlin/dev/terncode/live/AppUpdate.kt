package dev.terncode.live

import android.app.ActivityManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import dev.terncode.BuildConfig
import dev.terncode.feature.settings.Prefs
import dev.terncode.feature.settings.PrefsSource
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * The app updates itself from its releases on GitHub. It looks a few times a day while it is open, gets the APK where the
 * network costs nothing, and says so. A tap installs it. Once Android lets the app do so without a question (from Android 12
 * on, after the first time), it is also installed while the app has been away for a while. Only in the release build.
 */
internal class AppUpdate(private val app: Context, private val prefs: PrefsSource) {
    enum class Step { None, Looking, Found, Loading, Ready, Installing }

    /** [trouble]: what the last tap came to, if it came to nothing. [byHand]: the user waits for it. */
    data class State(val release: Release? = null, val step: Step = Step.None, val trouble: String = "", val byHand: Boolean = false)

    private val files = files(app)
    private val flow = MutableStateFlow(State())
    val state: StateFlow<State> get() = flow
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val one = Mutex()
    private val jobs get() = app.getSystemService(JobScheduler::class.java)

    /** The app is in front. */
    fun came() {
        shown = this
        scope.launch {
            jobs?.cancel(JOB)
            if (!prefs.prefs.value.updates) return@launch
            val away = System.currentTimeMillis() - files.asked
            look(byHand = false, ask = away !in 0..EVERY)
        }
    }

    /** The app is out of sight: what is ready may go in, if nobody is back soon. Not while it stays connected to notify. */
    fun left(prefs: Prefs) {
        if (!prefs.updates || prefs.notifies || flow.value.step != Step.Ready || !isSilent(app)) return
        jobs?.schedule(JobInfo.Builder(JOB, ComponentName(app, UpdateJob::class.java)).setMinimumLatency(AWAY).build())
    }

    fun look() {
        scope.launch { look(byHand = true, ask = true) }
    }

    private suspend fun look(byHand: Boolean, ask: Boolean) {
        if (!one.tryLock()) return
        try {
            if (flow.value.step == Step.Installing) return
            if (byHand) flow.value = State(files.known(), Step.Looking, byHand = true)
            val isAnswered = !ask || files.ask()
            val release = files.known()
            when {
                release == null -> flow.value = State(trouble = if (byHand && !isAnswered) "GitHub could not be reached" else "")
                files.ready(release) != null -> flow.value = State(release, Step.Ready)
                byHand || isMetered() -> flow.value = State(release, Step.Found)
                else -> load(release, byHand = false)
            }
        } finally {
            one.unlock()
        }
    }

    private fun load(release: Release, byHand: Boolean): File? {
        flow.value = State(release, Step.Loading, byHand = byHand)
        val file = files.load(release)
        flow.value = if (file != null) State(release, Step.Ready) else State(release, Step.Found, if (byHand) "The update did not come through" else "")
        return file
    }

    /** The user's tap: gets it if it is not here, and installs it. */
    fun install() {
        scope.launch {
            if (!one.tryLock()) return@launch
            try {
                val release = files.known() ?: return@launch
                val file = files.ready(release) ?: load(release, byHand = true) ?: return@launch
                flow.value = State(release, Step.Installing, byHand = true)
                if (!commit(app, file, files.profile(file), quiet = false)) failed("Android did not take the update")
            } finally {
                one.unlock()
            }
        }
    }

    /**
     * The window has the user again, after Android asked something. Of a no to "install unknown apps" Android says nothing; of
     * anything else it does, and if it went in, this is over soon.
     */
    fun resumed() {
        if (flow.value.step != Step.Installing) return
        scope.launch {
            delay(if (app.packageManager.canRequestPackageInstalls()) LONG else SHORT)
            if (flow.value.step == Step.Installing) failed("")
        }
    }

    fun failed(why: String) {
        flow.value = State(files.known(), Step.Ready, why)
    }

    private fun isMetered() = app.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered != false

    companion object {
        private const val TAG = "tern"
        private const val JOB = 71
        private val EVERY = TimeUnit.HOURS.toMillis(6)
        private val AWAY = TimeUnit.MINUTES.toMillis(10)
        const val QUIET = "quiet"
        private const val SHORT = 300L
        private const val LONG = 20_000L

        /** The one whose window was open last: whom Android's answer is for. */
        @Volatile
        var shown: AppUpdate? = null
            private set

        fun files(app: Context) = Updates(File(app.noBackupFilesDir, "update"), BuildConfig.VERSION_CODE)

        /** Android asks nothing when an app that installed itself installs itself again. */
        fun isSilent(app: Context): Boolean = Build.VERSION.SDK_INT >= 31 && app.packageManager.canRequestPackageInstalls() &&
            runCatching { app.packageManager.getInstallSourceInfo(app.packageName).installingPackageName }.getOrNull() == app.packageName

        /** Hands [file] to Android, which ends the app when it has put it in. [profile]: what it compiles then. [quiet]: nobody is there to be asked. */
        fun commit(app: Context, file: File, profile: File?, quiet: Boolean): Boolean = try {
            val installer = app.packageManager.packageInstaller
            installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName)
                setSize(file.length())
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                fun put(name: String, from: File) = session.openWrite(name, 0, from.length()).use { to ->
                    from.inputStream().use { it.copyTo(to) }
                    session.fsync(to)
                }
                put("base.apk", file)
                // The form of it is that of Android 12 and later (scripts/release.sh).
                if (profile != null && Build.VERSION.SDK_INT >= 31) put("base.dm", profile)
                // Mutable: Android writes its answer into it. It names the receiver, which nobody else can call.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(app, id, Intent(app, UpdateAnswer::class.java).putExtra(QUIET, quiet), flags).intentSender)
            }
            true
        } catch (e: IOException) {
            false.also { Log.w(TAG, "update: ${e.javaClass.name}") }
        } catch (e: RuntimeException) {
            false.also { Log.w(TAG, "update: ${e.javaClass.name}") }
        }
    }
}

/** What Android says of an update: that the user has to say yes, or that it did not go in. When it went in, the app is over. */
class UpdateAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val update = AppUpdate.shown
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (intent.getBooleanExtra(AppUpdate.QUIET, false)) return
                @Suppress("DEPRECATION") val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                try {
                    context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                    update?.failed("Android did not take the update")
                }
            }
            else -> {
                Log.w("tern", "update: status $status")
                if (status != PackageInstaller.STATUS_FAILURE_ABORTED) AppUpdate.files(context).dropProfiles()
                update?.failed(
                    when (status) {
                        PackageInstaller.STATUS_FAILURE_ABORTED -> ""
                        PackageInstaller.STATUS_FAILURE_STORAGE -> "The phone has no room for the update"
                        PackageInstaller.STATUS_FAILURE_CONFLICT -> "This copy of the app was signed with another key"
                        else -> "Android did not take the update"
                    },
                )
            }
        }
    }
}

/** Installs what is ready while nobody uses the app. [AppUpdate.came] takes it back. */
class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread({
            val files = AppUpdate.files(this)
            val file = files.known()?.let(files::ready)
            // Not while a reply is read aloud or the machines are followed: that would end with the app.
            val me = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
            val isBusy = me.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
            if (file != null && !isBusy && AppUpdate.isSilent(this)) AppUpdate.commit(this, file, files.profile(file), quiet = true)
            jobFinished(params, false)
        }, "tern-update").start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
