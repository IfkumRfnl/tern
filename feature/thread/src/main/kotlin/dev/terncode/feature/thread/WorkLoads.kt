// The busy and failed states of opened work follow T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx (RunFoldRow:
// loadWork, "Couldn't load work. Tap to retry.") at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.thread

import androidx.compose.runtime.mutableStateMapOf
import dev.terncode.feature.thread.text.TextThread
import dev.terncode.feature.thread.view.ThreadAction

enum class WorkLoad { Loading, Failed }

/** The work of opened groups that is still on the machine: loading, or failed until it is tried again. Main thread. */
internal class WorkLoads(private val send: (ThreadAction) -> Unit, private val post: (() -> Unit) -> Unit = { TextThread.main.post(it) }) {
    private val loads = mutableStateMapOf<String, WorkLoad>()
    private var round = 0

    /** A snapshot read: the group of entry [key]. */
    fun of(key: String): WorkLoad? = loads[key]

    /** Asks for the steps [ids] of the group [key]; it is busy until all came, and failed if one did not. */
    fun load(key: String, ids: List<String>) {
        if (ids.isEmpty()) return
        val mine = ++round
        loads[key] = WorkLoad.Loading
        var left = ids.size
        var failed = false
        for (id in ids) send(ThreadAction.LoadWork(id) { ok ->
            post {
                if (!ok) failed = true
                if (--left == 0 && loads[key] == WorkLoad.Loading && round == mine) {
                    if (failed) loads[key] = WorkLoad.Failed else loads.remove(key)
                }
            }
        })
    }

    /** The group closed: whatever came late is not shown as busy. */
    fun forget(key: String) {
        loads.remove(key)
    }
}
