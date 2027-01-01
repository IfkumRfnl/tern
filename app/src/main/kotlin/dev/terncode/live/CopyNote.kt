package dev.terncode.live

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** How much of a file is here, and of how much; -1 where that is not known. From any thread. */
internal typealias Seen = (at: Long, total: Long) -> Unit

/**
 * A file of any size may take minutes. One that is not here soon is shown as Android shows a download: how far it is, with
 * Stop, also over other apps. Nothing is shown where the user has not let the app post.
 */
internal object CopyNote {
    private const val TAG = "copy"
    private const val SOON = 2_500L
    private const val EVERY = 1_000L
    private const val STEPS = 1_000
    private val ids = AtomicInteger()
    private val running = ConcurrentHashMap<Int, Job>()

    /** A file is on its way. */
    val isRunning: Boolean get() = running.isNotEmpty()

    /** What [work] gives; [stopped] when the user pressed Stop, which ends it. */
    suspend fun <T> during(context: Context, name: String, stopped: T, work: suspend CoroutineScope.(Seen) -> T): T = coroutineScope {
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)
        val id = ids.incrementAndGet()
        var last = 0L to -1L
        val job = async { work { at, total -> last = at to total } }
        running[id] = job
        val teller = launch {
            delay(SOON)
            if (!AwayWatch.mayPost(app)) return@launch
            AwayWatch.channels(app)
            while (true) {
                try {
                    manager.notify(TAG, id, note(app, id, name, last.first, last.second))
                } catch (e: RuntimeException) {
                    Log.w("tern", "copy note: ${e.javaClass.name}")
                }
                delay(EVERY)
            }
        }
        try {
            job.await()
        } catch (e: CancellationException) {
            // Whoever asked for it has gone, or else it was Stop.
            currentCoroutineContext().ensureActive()
            stopped
        } finally {
            teller.cancel()
            running.remove(id)
            manager.cancel(TAG, id)
        }
    }

    private fun note(context: Context, id: Int, name: String, at: Long, total: Long): Notification {
        val stop = PendingIntent.getBroadcast(context, 0, Intent(context, StopCopy::class.java).setData(Uri.parse("tern-copy:$id")), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(context, AwayWatch.COPY)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(name)
            .setContentText(words(at, total))
            .setProgress(STEPS, if (total > 0) (at * STEPS / total).toInt() else 0, total <= 0)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    /** `12 of 67 MB`. */
    fun words(at: Long, total: Long): String {
        fun mb(bytes: Long) = (bytes + 500_000) / 1_000_000
        return if (total > 0) "${mb(at)} of ${mb(total)} MB" else "${mb(at)} MB"
    }

    internal fun stop(id: Int) {
        running[id]?.cancel()
    }
}

/** "Stop" on a [CopyNote]. */
class StopCopy : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.data?.schemeSpecificPart?.toIntOrNull()?.let(CopyNote::stop)
    }
}
