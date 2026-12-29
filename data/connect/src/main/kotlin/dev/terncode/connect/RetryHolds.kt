package dev.terncode.connect

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import okhttp3.HttpUrl

/**
 * "Come back later" is obeyed: after a 429, or a 503 that names a time, the same service is not contacted before it.
 * [until] may be kept by the caller, so that a restart does not forget it.
 */
class RetryHolds(
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val until: MutableMap<String, Long> = HashMap(),
    private val nameOf: (HttpUrl) -> String = HttpUrl::origin,
    private val onChange: () -> Unit = {},
) {
    /** Seconds left before [url] may be contacted, or null: also for a time that nobody can have named, which a wrong clock left. */
    @Synchronized
    fun left(url: HttpUrl): Int? = until[nameOf(url)]?.let { (it - nowMillis() + 999) / 1000 }?.takeIf { it in 1..ConnectFailure.MAX_WAIT }?.toInt()

    @Synchronized
    fun learn(url: HttpUrl, status: Int, retryAfter: String?) {
        val seconds = seconds(retryAfter, nowMillis()) ?: if (status == 429) UNNAMED_SECONDS else 0
        if (status !in HOLDING || seconds <= 0) return
        until[nameOf(url)] = nowMillis() + seconds * 1000L
        onChange()
    }

    companion object {
        private val HOLDING = setOf(429, 503)
        private const val UNNAMED_SECONDS = 60

        /** The header is a number of seconds or a date. Null when it is neither; at most a day. */
        fun seconds(header: String?, nowMillis: Long): Int? {
            val text = header?.trim() ?: return null
            val value = text.toLongOrNull() ?: runCatching {
                (ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMillis + 999) / 1000
            }.getOrNull()
            return value?.coerceIn(0L, ConnectFailure.MAX_WAIT)?.toInt()
        }
    }
}
