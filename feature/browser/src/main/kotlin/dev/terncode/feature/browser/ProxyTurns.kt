package dev.terncode.feature.browser

/**
 * Which page has the process's one proxy, and whether that is in place: it is set some time after it was asked for, and by
 * then another page may have it, or the same one once more. A page loads nothing before. Main thread.
 */
internal class ProxyTurns<P : Any> {
    var now: P? = null
        private set
    private var turn = 0
    private var isReady = false

    /** The number to be [ready] with; null: it has the proxy already, or waits for it. */
    fun take(page: P): Int? {
        if (now === page) return null
        now = page
        isReady = false
        return ++turn
    }

    /** False: it had none. */
    fun leave(page: P): Boolean {
        if (now !== page) return false
        now = null
        isReady = false
        turn++
        return true
    }

    /** The proxy asked for in that turn is in place. False: that turn is over, and nothing is to be loaded for it. */
    fun ready(of: Int): Boolean {
        if (of != turn || now == null) return false
        isReady = true
        return true
    }

    fun mayLoad(page: P): Boolean = isReady && now === page
}
