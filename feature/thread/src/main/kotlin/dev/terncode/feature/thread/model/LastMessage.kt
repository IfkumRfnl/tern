package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.Earlier

/**
 * T3's "Open threads at your last message": where the list is put when a thread opens. It lands once, and a machine sends
 * only the end of a long turn, so the message may have to be fetched first: once, and then the thread stays at its end if
 * there is none. Pure, main thread.
 */
internal class LastMessage(waits: Boolean) {
    private var waits = waits
    val isWaiting: Boolean get() = waits

    enum class Step { Stay, Land, Load }

    private var landed: String? = null

    /** The oldest entry when the older history was asked for; [NOT] before. */
    private var asked: String? = NOT
    private var loads = false

    /** A finger took over, or the user wrote. */
    fun touched() {
        waits = false
    }

    /** After each list that is shown. [last]: the user's last message in it; [oldest]: its first entry; [isLive]: the machine has said what there is. */
    fun seen(last: String?, oldest: String?, isLive: Boolean, earlier: Earlier): Step {
        if (!waits) return Step.Stay
        if (last != null) {
            // What was kept on the phone comes first: the machine may know a later one.
            if (isLive) waits = false
            if (last == landed) return Step.Stay
            landed = last
            return Step.Land
        }
        if (!isLive) return Step.Stay
        if (asked == NOT && earlier.more) {
            asked = oldest
            loads = earlier.loading
            return if (loads) Step.Stay else Step.Load
        }
        if (earlier.loading) loads = true
        else if (!earlier.more || loads || oldest != asked) waits = false
        return Step.Stay
    }

    private companion object {
        const val NOT = "\u0000"
    }
}
