package dev.terncode.net

import dev.terncode.connect.PairingLink
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl

/**
 * The clock of a machine, as its answers tell it, for what must not be later than it is (docs/decisions/011.1): whether a row
 * was made before a message was sent. The phone's clock may be wrong by any amount and may be set meanwhile, so time goes
 * on by the clock of the process, which can only fall behind (it stands still while the phone sleeps).
 */
internal class MachineTime(private val nanos: () -> Long = System::nanoTime) {
    private class Known(val millis: Long, val nanos: Long)

    @Volatile
    private var known: Known? = null

    /**
     * The `date` of an answer to a request that the machine took. Its whole seconds and its way here make it early, never
     * late. Something between us may have written it instead (a tunnel); then only that the machine took a proof made by
     * it says anything: it is at most five minutes off.
     */
    fun learn(base: HttpUrl, date: String?) {
        val server = try {
            ZonedDateTime.parse(date ?: return, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            return
        }
        known = Known(server - if (PairingLink.kindOf(base) == PairingLink.Kind.LOOPBACK) 0 else PROOF_WINDOW, nanos())
    }

    /** An upgrade's answer may have no `date`. That the machine took a proof made at [epochSeconds] says as much as above. */
    fun tookProof(epochSeconds: Long) {
        val least = epochSeconds * 1_000 - PROOF_WINDOW
        if ((millis() ?: Long.MIN_VALUE) < least) known = Known(least, nanos())
    }

    fun millis(): Long? = known?.let { it.millis + (nanos() - it.nanos) / 1_000_000 }

    private companion object {
        /** T3 takes proofs that are 300 s off; and some for what the phone adds. */
        const val PROOF_WINDOW = 330_000L
    }
}

internal class MachineTimes {
    private val times = ConcurrentHashMap<String, MachineTime>()

    fun of(environmentId: String): MachineTime = times.getOrPut(environmentId) { MachineTime() }
}
