package dev.terncode.live

/**
 * What the app did, for the evidence of a journey: event names, hashed ids and timings, never a text, an
 * address or a token. Nothing at all unless a sink is set. [at] is milliseconds since the process started.
 */
internal object Evidence {
    @Volatile
    var sink: ((String) -> Unit)? = null
    /** On the clock of [System.nanoTime], which is that of uptime. */
    private val started = System.nanoTime() - (android.os.SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis()) * 1_000_000

    fun now(): Long = (System.nanoTime() - started) / 1_000_000

    inline fun note(event: String, values: () -> Map<String, Any?> = { emptyMap() }) {
        if (sink != null) write(event, values())
    }

    fun write(event: String, values: Map<String, Any?>) {
        val rest = values.entries.joinToString("") { (key, value) -> ",\"$key\":${if (value is Number || value is Boolean) value else "\"$value\""}" }
        sink?.invoke("{\"task\":\"T-0501\",\"event\":\"$event\",\"at\":${now()}$rest}")
    }
}
