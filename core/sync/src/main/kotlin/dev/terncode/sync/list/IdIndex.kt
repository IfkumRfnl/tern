package dev.terncode.sync.list

/**
 * Where an id is in a list. Belongs to the sync thread and to one list; the list itself is immutable and carries no index,
 * so a state held by the UI costs nothing extra.
 *
 * What streams is at the end, so the end is tried first. The map is built when that misses for the first time, not when a
 * thread opens. Inserting or removing in the middle does not rebuild it: positions may then be off by as many places as
 * there were such changes, and the lookup looks that far around.
 */
class IdIndex<T>(private val idOf: (T) -> String) {
    private var places: HashMap<String, Int>? = null
    private var moves = 0

    /** The last element with [id], or -1. */
    fun find(list: Chunked<T>, id: String): Int {
        val size = list.size
        val tail = maxOf(0, size - TAIL)
        for (at in size - 1 downTo tail) if (idOf(list[at]) == id) return at
        if (tail == 0) return -1
        val place = (places ?: build(list))[id] ?: return -1
        for (off in 0..moves) {
            if (place - off in 0 until size && idOf(list[place - off]) == id) return place - off
            if (place + off in 0 until size && idOf(list[place + off]) == id) return place + off
        }
        // Only if the list was changed without telling: look everywhere.
        return build(list)[id] ?: -1
    }

    private fun build(list: Chunked<T>): HashMap<String, Int> {
        val map = HashMap<String, Int>(list.size * 2)
        for (at in 0 until list.size) map[idOf(list[at])] = at
        places = map
        moves = 0
        return map
    }

    fun appended(id: String, at: Int) {
        places?.put(id, at)
    }

    fun inserted(id: String, at: Int) {
        places?.put(id, at)
        moved()
    }

    fun removed(id: String) {
        places?.remove(id)
        moved()
    }

    private fun moved() {
        if (++moves > MAX_MOVES) clear()
    }

    /** The list is another one now. */
    fun clear() {
        places = null
        moves = 0
    }

    private companion object {
        const val TAIL = 8
        const val MAX_MOVES = 64
    }
}
