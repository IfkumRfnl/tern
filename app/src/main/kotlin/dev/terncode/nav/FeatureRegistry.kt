package dev.terncode.nav

/** Which lazy features have been touched, in order. The cold-start check wants it empty. */
class LoadLedger {
    private val names = ArrayList<String>()

    val loaded: List<String> get() = synchronized(names) { names.toList() }

    internal fun record(name: String) {
        synchronized(names) { names += name }
    }
}

/**
 * Features by key, each behind a factory that runs at its first use and only then. Reading the registry is the only way
 * to a lazy feature, so the ledger cannot miss one. Main thread.
 */
class FeatureRegistry<K : Enum<K>, F : Any>(private val ledger: LoadLedger, private val factories: Map<K, () -> F>) {
    private val made = HashMap<K, F>()

    operator fun get(key: K): F = made[key] ?: create(key)

    private fun create(key: K): F {
        val factory = factories[key] ?: error("no feature $key")
        ledger.record(key.name)
        return factory().also { made[key] = it }
    }
}
