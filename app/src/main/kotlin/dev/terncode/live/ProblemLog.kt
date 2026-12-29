package dev.terncode.live

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** What went wrong in this process and when, by its kind only: no text of a thread, no path, no address. */
internal object ProblemLog {
    private const val MOST = 200
    private val TIME = DateTimeFormatter.ofPattern("MMM d HH:mm:ss")
    private val all = ArrayDeque<String>()

    fun add(what: String, e: Throwable) = synchronized(all) {
        all.addLast("${TIME.format(LocalDateTime.now())}  $what: ${e.javaClass.simpleName}")
        while (all.size > MOST) all.removeFirst()
    }

    fun lines(): List<String> = synchronized(all) { all.toList() }
}
