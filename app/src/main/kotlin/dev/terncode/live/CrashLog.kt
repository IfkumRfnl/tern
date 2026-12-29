package dev.terncode.live

import android.content.Context
import android.os.SystemClock
import dev.terncode.feature.settings.AppCrash
import java.io.File
import java.time.Instant

/**
 * What took the app down, kept on this phone for a week. By its kind and place only: the words of an exception may be of a
 * thread, so they are left out.
 */
internal object CrashLog {
    private const val KEPT_MILLIS = 7 * 86_400_000L
    private const val MOST = 10
    private const val MOST_CHARS = 12_000

    /** Longer than that after the process began, it was not the start that failed. */
    private const val STARTUP_MILLIS = 15_000L

    /** Costs nothing until it happens. What was there before still ends the process and tells Android. */
    fun watch(context: Context) {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        val began = SystemClock.elapsedRealtime()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val isStartup = SystemClock.elapsedRealtime() - began < STARTUP_MILLIS
                File(folder(context).apply { mkdirs() }, "${System.currentTimeMillis()}${if (isStartup) "s" else ""}").writeText(told(e, thread.name))
            } catch (_: Throwable) {
                // It ends now in any case.
            }
            before?.uncaughtException(thread, e)
        }
    }

    /** The last first. Off the main thread. */
    fun recent(context: Context, now: Long = System.currentTimeMillis()): List<AppCrash> {
        val all = folder(context).listFiles().orEmpty().mapNotNull { f -> f.name.removeSuffix("s").toLongOrNull()?.let { it to f } }.sortedByDescending { it.first }
        val (kept, old) = all.withIndex().partition { (i, c) -> i < MOST && now - c.first < KEPT_MILLIS }
        old.forEach { it.value.second.delete() }
        return kept.mapNotNull { (_, c) -> runCatching { AppCrash(Instant.ofEpochMilli(c.first), c.second.name.endsWith("s"), c.second.readText()) }.getOrNull()?.takeIf { it.detail.isNotBlank() } }
    }

    internal fun told(e: Throwable, thread: String): String = buildString {
        var at: Throwable? = e
        val seen = HashSet<Throwable>()
        while (at != null && seen.add(at) && length < MOST_CHARS) {
            append(if (at === e) "" else "Caused by ").append(at.javaClass.name).append('\n')
            if (at === e) append("  thread ").append(thread.filter { it.isLetter() || it == '-' }).append('\n')
            at.stackTrace.take(40).forEach { append("  at ").append(it).append('\n') }
            at = at.cause
        }
    }.take(MOST_CHARS)

    private fun folder(context: Context) = File(context.filesDir, "crashes")
}
