package dev.terncode.live

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import dev.terncode.MainActivity
import dev.terncode.R
import dev.terncode.feature.inbox.model.ThreadKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Notifications while the app is away, if the user wants them (Settings, Notifications; off at first). T3's own come over its
 * Firebase project, which only its app may use: here the phone keeps its connections, held up by [WatchService], and tells of
 * what they say, over the routes it always uses.
 */
internal class AwayWatch(private val app: Context, private val backend: Backend, private val scope: CoroutineScope) {
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val alerts = AwayAlerts()

    /** A window of the app is there to be seen. Not the backend's word: that takes a new process for one with a window. */
    @Volatile
    private var isSeen = false

    /** Once the backend has started, also in a process that Android made anew for the service alone. */
    fun follow() {
        backend.inbox.observe(::look)
        scope.launch { backend.prefs.prefs.map { it.notifies }.distinctUntilChanged().collect(::set) }
    }

    private fun set(on: Boolean) {
        backend.stays = on
        if (on) {
            WatchService.start(app)
        } else {
            app.stopService(Intent(app, WatchService::class.java))
            manager.cancelAll(TAG)
        }
    }

    /** The app came to the front: the service may have been ended meanwhile, and only from here can it always be started. */
    fun came() {
        isSeen = true
        if (backend.prefs.prefs.value.notifies) WatchService.start(app)
    }

    fun left() {
        isSeen = false
    }

    /** On the inbox's lane. */
    private fun look() {
        val state = backend.inbox.state.value
        val looked = alerts.look(state.sections.flatMap { it.rows }, state.environments.filter { it.link.live }.mapTo(HashSet()) { it.id })
        val prefs = backend.prefs.prefs.value
        if (!prefs.notifies) return
        for (key in looked.over) manager.cancel(TAG, key.text.hashCode())
        if (!isSeen) for (a in looked.post) if (a.asks || !prefs.notifiesNeedsOnly) post(a)
        WatchService.say(app, state.environments.count { it.link.online }, state.sections.sumOf { s -> s.rows.count { it.busy } })
    }

    private fun post(a: AwayAlert) {
        if (!mayPost(app)) return
        Evidence.note("alert") { mapOf("thread" to a.key.text.hashCode(), "asks" to a.asks, "before" to a.before) }
        channels(app)
        val plain = Notification.Builder(app, if (a.asks) NEEDS else DONE).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(if (a.asks) "An agent needs you" else "An agent has finished").build()
        val note = Notification.Builder(app, if (a.asks) NEEDS else DONE)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(a.title)
            .setContentText(a.words)
            .setContentIntent(open(app, a.key))
            .setAutoCancel(true)
            .setGroup(TAG)
            .setCategory(if (a.asks) Notification.CATEGORY_REMINDER else Notification.CATEGORY_STATUS)
            // What a thread is called stays off a lock screen that hides contents.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(plain)
            .build()
        try {
            manager.notify(TAG, a.key.text.hashCode(), note)
        } catch (e: RuntimeException) {
            Log.w("tern", "notify: ${e.javaClass.name}")
        }
    }

    private fun NotificationManager.cancelAll(tag: String) = activeNotifications.filter { it.tag == tag }.forEach { cancel(tag, it.id) }

    companion object {
        private const val TAG = "thread"
        private const val NEEDS = "needs"
        private const val DONE = "done"
        const val WATCH = "watch"
        const val COPY = "copy"

        fun mayPost(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        fun channels(context: Context) = context.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(NEEDS, "An agent needs you", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(DONE, "An agent has finished", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(WATCH, "Connected in the background", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
                NotificationChannel(COPY, "Large files on their way", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
            ),
        )

        fun open(context: Context, key: ThreadKey?): PendingIntent {
            val to = Intent(context, MainActivity::class.java)
            // The address makes each thread's own: what is not in it is not told apart.
            if (key == null) to.setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER) else to.setAction(Intent.ACTION_VIEW).setData(Uri.parse(Arrivals.thread(key)))
            return PendingIntent.getActivity(context, 0, to, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}

/** Keeps the process and its network while the user wants to be notified. It does nothing itself. */
class WatchService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AwayWatch.channels(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startForeground(ID, note(this, last), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, note(this, last))
        } catch (e: RuntimeException) {
            Log.w("tern", "watch: ${e.javaClass.name}")
            stopSelf()
            return START_NOT_STICKY
        }
        isUp = true
        return START_STICKY
    }

    override fun onDestroy() {
        isUp = false
        super.onDestroy()
    }

    internal companion object {
        private const val ID = 7

        @Volatile
        var isUp = false
            private set

        @Volatile
        private var last = "Connecting"

        fun start(context: Context) {
            if (isUp) return
            try {
                context.startForegroundService(Intent(context, WatchService::class.java))
            } catch (e: RuntimeException) {
                // Not from the background: it is started when the app is opened the next time.
                Log.w("tern", "start watch: ${e.javaClass.name}")
            }
        }

        fun say(context: Context, machines: Int, working: Int) {
            val now = when {
                machines == 0 -> "No machine is there"
                working == 0 -> "Connected to $machines ${if (machines == 1) "machine" else "machines"}"
                else -> "$working ${if (working == 1) "agent" else "agents"} at work"
            }
            if (now == last) return
            last = now
            if (isUp) context.getSystemService(NotificationManager::class.java).notify(ID, note(context, now))
        }

        private fun note(context: Context, words: String): Notification = Notification.Builder(context, AwayWatch.WATCH)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(words).setContentIntent(AwayWatch.open(context, null))
            .setOngoing(true).setShowWhen(false).setCategory(Notification.CATEGORY_SERVICE).build()
    }
}
