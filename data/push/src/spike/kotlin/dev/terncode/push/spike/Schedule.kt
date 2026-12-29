package dev.terncode.push.spike

import dev.terncode.push.PushAddress
import java.nio.file.Path
import java.util.Random
import kotlin.io.path.exists
import kotlin.io.path.readText

/** The conditions of plan 4.5.2. Times in seconds: before the first push, between pushes, and either way at random. */
enum class Part(val id: String, val count: Int, val lead: Int, val every: Int, val jitter: Int) {
    TEST("test", 10, 0, 0, 0),
    IDLE("idle", 40, 315, 60, 15),
    DOZE("doze", 32, 3780, 780, 180),
    REBOOT_LOCKED("reboot-locked", 3, 5, 20, 0),
    REBOOT_UNLOCKED("reboot-unlocked", 3, 5, 30, 0);

    companion object {
        fun of(id: String): Part? = entries.firstOrNull { it.id == id }
    }
}

data class Planned(val index: Int, val offsetMs: Long, val fillerChars: Int)

object Schedule {
    /** Filler for body sizes 512, 1024, 2048 and 4096; most pushes are small, as real ones are. */
    private val FILLER = intArrayOf(0, 0, 0, 0, 0, 500, 1200, 3000)

    /** The same list for the same run name, so a restart continues the same plan. */
    fun of(part: Part, run: String): List<Planned> {
        val random = Random((run + part.id).hashCode().toLong())
        return List(part.count) { i ->
            val shift = if (part.jitter == 0) 0 else random.nextInt(2 * part.jitter + 1) - part.jitter
            Planned(i, (part.lead + i * part.every + shift) * 1000L, FILLER[i % FILLER.size])
        }
    }
}

/** The user's yes to contacting one host, written by the script after asking. */
object Consent {
    fun given(file: Path, address: PushAddress): Boolean = file.exists() && file.readText().trim() == address.host
}

interface Time {
    fun now(): Long
    fun sleepUntil(at: Long)

    object System : Time {
        override fun now() = java.lang.System.currentTimeMillis()

        /** In short steps, so a PC that slept wakes to the right time. */
        override fun sleepUntil(at: Long) {
            while (true) {
                val left = at - now()
                if (left <= 0) return
                Thread.sleep(minOf(left, 1000))
            }
        }
    }
}
