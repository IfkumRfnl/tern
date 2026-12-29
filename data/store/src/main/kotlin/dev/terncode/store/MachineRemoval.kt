package dev.terncode.store

/**
 * Takes a machine off the phone: its secrets, its messages, its mark and its cache. Its session must be closed before, or it
 * writes some of it again. Blocking.
 */
class MachineRemoval(private val user: UserStore, private val cache: CacheStore) {
    /** Commands that go with it, sent or not: the user is asked before. */
    fun undelivered(environmentId: String): Int = user.outbox(environmentId).keys().size

    /** [secretKeys]: the names of its secrets. The cache first: if the process dies in between, the machine is there still and can be removed. */
    fun remove(environmentId: String, secretKeys: List<String>) {
        try {
            cache.removeEnvironment(environmentId)
            cache.flush()
        } finally {
            user.removeAll(environmentId, secretKeys)
        }
    }
}
