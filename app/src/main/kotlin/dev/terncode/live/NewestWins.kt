package dev.terncode.live

import java.util.concurrent.atomic.AtomicInteger

/**
 * [work] reads what there is and shows it, asked for from any thread. One does it at a time, and once more for whoever asked
 * meanwhile: of two at once the slower one would show what it read before the other's change, and that would stay.
 */
internal class NewestWins(private val work: () -> Unit) {
    private val asked = AtomicInteger()

    fun ask() {
        if (asked.getAndIncrement() != 0) return
        var done = 1
        do {
            try {
                work()
            } catch (e: Throwable) {
                asked.set(0)
                throw e
            }
            done = asked.addAndGet(-done)
        } while (done != 0)
    }
}
