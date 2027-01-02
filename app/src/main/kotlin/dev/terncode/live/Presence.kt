package dev.terncode.live

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Whether anybody looks at the app. Main thread. [came] is told after every absence, also one that began before the app was up. */
internal class Presence(private val came: () -> Unit, private val left: () -> Unit) {
    // The first activity can have started before anybody follows.
    private var shown = 0
    private var isAway = false

    fun started() {
        shown++
        if (isAway) came()
        isAway = false
    }

    fun stopped() {
        shown = maxOf(0, shown - 1)
        if (shown > 0) return
        isAway = true
        left()
    }
}

/** The default network. [first] is the one there was when the watching began; Android tells it once more. */
internal class NetworkWatch<N : Any>(first: N?) {
    private var now: N? = first

    /** True when it is another one than before, or the first after there was none. */
    @Synchronized
    fun available(network: N): Boolean = (network != now).also { now = network }

    @Synchronized
    fun lost(network: N): Boolean {
        if (now != network) return false
        now = null
        return true
    }
}

/** What the user is to be told, in order. Each stays until a window that can be seen has shown it. Any thread. */
internal class Notices {
    private val flow = MutableStateFlow<List<String>>(emptyList())
    val all: StateFlow<List<String>> get() = flow

    fun say(words: String) = flow.update { (it + words).takeLast(MOST) }

    fun shown(words: String) = flow.update { it - words }

    private companion object {
        const val MOST = 20
    }
}
