// What stands on the lock screen follows T3 Code apps/mobile/src/features/read-aloud/playback.ts (setActiveForLockScreen) at
// bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock

/**
 * Keeps the app running while a reply is read and the app is not in front, and puts pause and stop on the lock screen and on the
 * buttons of a headset. The only service there is; it lives from the user's tap to the end of the reading, or of [PAUSE_MS] of
 * silence. It says that something is read, never what. Main thread.
 */
class AloudService : Service() {
    private var session: MediaSession? = null
    private var pausedAt = 0L
    private val main = Handler(Looper.getMainLooper())
    private val watch = object : Runnable {
        override fun run() {
            if (SystemClock.elapsedRealtime() - pausedAt >= PAUSE_MS) end(this@AloudService) else main.postDelayed(this, LOOK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val r = reads
        if (r?.now == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = this
        when (intent?.action) {
            PAUSE -> r.pause()
            PLAY -> r.resume()
            STOP -> r.stop()
        }
        if (running === this) show(r)
        return START_NOT_STICKY
    }

    private fun show(r: ReadAloud) {
        val step = r.now?.step ?: return
        val s = session ?: open(r)
        val isPaused = step == AloudStep.Paused
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP)
                .setState(
                    when (step) {
                        AloudStep.Loading -> PlaybackState.STATE_BUFFERING
                        AloudStep.Playing -> PlaybackState.STATE_PLAYING
                        AloudStep.Paused -> PlaybackState.STATE_PAUSED
                    },
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (step == AloudStep.Playing) 1f else 0f,
                )
                .addCustomAction(STOP, "Stop", R.drawable.ic_aloud_stop).build(),
        )
        main.removeCallbacks(watch)
        if (isPaused) {
            if (pausedAt == 0L) pausedAt = SystemClock.elapsedRealtime()
            main.postDelayed(watch, LOOK_MS)
        } else pausedAt = 0
        try {
            startForeground(ID, note(s, isPaused), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (_: RuntimeException) {
            // Android does not let it, for example from the background: the reading goes on for as long as the app may.
            end(this)
        }
    }

    private fun open(r: ReadAloud) = MediaSession(this, "tern-aloud").also { s ->
        session = s
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = r.resume()
            override fun onPause() = r.pause()
            override fun onStop() = r.stop()
            override fun onCustomAction(action: String, extras: Bundle?) {
                if (action == STOP) r.stop()
            }
        }, main)
        s.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, TITLE).build())
        s.isActive = true
    }

    private fun note(s: MediaSession, isPaused: Boolean): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Read aloud", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_aloud).setContentTitle(TITLE).setContentText(if (isPaused) "Paused" else null)
            .setShowWhen(false).setOngoing(!isPaused).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC).setDeleteIntent(asks(STOP))
            .addAction(if (isPaused) action(R.drawable.ic_aloud_play, "Resume", PLAY) else action(R.drawable.ic_aloud_pause, "Pause", PAUSE))
            .addAction(action(R.drawable.ic_aloud_stop, "Stop", STOP))
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(0, 1))
        packageManager.getLaunchIntentForPackage(packageName)?.let { b.setContentIntent(PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)) }
        return b.build()
    }

    private fun action(icon: Int, words: String, what: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), words, asks(what)).build()

    private fun asks(what: String) = PendingIntent.getService(this, 0, Intent(this, AloudService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)

    /** The app was swiped away. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        reads?.stop()
        stopSelf()
    }

    override fun onDestroy() {
        close()
        if (running === this) running = null
    }

    private fun close() {
        main.removeCallbacks(watch)
        session?.release()
        session = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    companion object {
        private const val TITLE = "Reading a reply"
        private const val CHANNEL = "aloud"
        private const val ID = 7
        private const val PAUSE = "pause"
        private const val PLAY = "play"
        private const val STOP = "stop"
        private const val PAUSE_MS = 10 * 60_000L
        private const val LOOK_MS = 60_000L

        private var reads: ReadAloud? = null
        private var running: AloudService? = null

        /** A reply is read, or is paused. */
        val isRunning: Boolean get() = running != null

        /** The user has just asked for it, with the app in front. Without the service it is read all the same. */
        internal fun begin(context: Context, r: ReadAloud) {
            reads = r
            if (running == null) runCatching { context.startService(Intent(context, AloudService::class.java)) }
        }

        internal fun changed(r: ReadAloud) {
            if (reads === r) running?.show(r)
        }

        internal fun end(context: Context) {
            if (reads == null) return
            reads = null
            running?.close()
            running = null
            context.stopService(Intent(context, AloudService::class.java))
        }
    }
}
