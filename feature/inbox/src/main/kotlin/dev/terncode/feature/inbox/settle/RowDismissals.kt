// After T3 apps/mobile/src/features/home/thread-dismissal.ts at 2fe9f9329. MIT, see NOTICE.
package dev.terncode.feature.inbox.settle

/** A row on screen that can leave: it slides off and folds away, then says [done]. */
fun interface Dismissal {
    fun dismiss(done: () -> Unit)
}

/** Where the command waits for its row to leave. */
interface Dismissals {
    /** [run] once every row of [key] on screen has left; at once when none is. */
    fun then(key: String, run: () -> Unit)
}

/**
 * The rows on screen by thread, as T3 keeps them: an action first lets its row slide off and fold, and only then is the
 * command sent, so the list moves once. Of the main thread.
 */
object RowDismissals : Dismissals {
    private val rows = HashMap<String, LinkedHashSet<Dismissal>>()

    fun register(key: String, row: Dismissal): () -> Unit {
        rows.getOrPut(key) { LinkedHashSet() }.add(row)
        return {
            rows[key]?.let {
                it.remove(row)
                if (it.isEmpty()) rows.remove(key)
            }
        }
    }

    override fun then(key: String, run: () -> Unit) {
        val all = rows[key]?.toList().orEmpty()
        if (all.isEmpty()) return run()
        var left = all.size
        for (row in all) row.dismiss { if (--left == 0) run() }
    }
}
