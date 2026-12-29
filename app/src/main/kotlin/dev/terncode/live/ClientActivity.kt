// What a client says of itself follows T3 Code apps/mobile/src/connection/background-activity.ts at a721f863 (MIT, see NOTICE):
// a machine looks at its providers and checkouts by itself only while somebody looks at it.
package dev.terncode.live

import dev.terncode.calls.MachineCalls
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Tells the machines that the app is looked at, while it is. */
internal class ClientActivity(private val scope: CoroutineScope, private val id: String, private val machines: () -> List<MachineCalls>) {
    private var running: Job? = null

    /** Main thread. */
    fun front(on: Boolean) {
        running?.cancel()
        running = null
        if (on) running = scope.launch {
            while (true) {
                // A machine that comes up a moment later is told with the next round.
                delay(FIRST)
                machines().filter { it.online.value }.forEach { m -> launch { tell(m, true) } }
                delay(EVERY - FIRST)
            }
        } else scope.launch { machines().filter { it.online.value }.forEach { m -> launch { tell(m, false) } } }
    }

    private suspend fun tell(m: MachineCalls, on: Boolean) {
        m.ask("server.reportClientActivity", buildJsonObject {
            put("environmentId", m.environmentId)
            put("clientId", id)
            put("clientKind", "mobile")
            put("visible", on)
            put("focused", on)
            put("recentlyInteracted", on)
            put("appState", if (on) "active" else "background")
            putJsonArray("scopes") {
                addJsonObject { put("type", "provider-status") }
                for (cwd in Watched.of(m.environmentId)) addJsonObject {
                    put("type", "vcs-status")
                    put("cwd", cwd)
                }
            }
            put("ttlMs", LEASE)
            put("observedAt", Instant.now().toString())
        }, 15_000)
    }

    /** The checkouts whose state is followed. Any thread. */
    object Watched {
        private val all = ConcurrentHashMap<Pair<String, String>, AtomicInteger>()

        fun add(environmentId: String, cwd: String) {
            all.computeIfAbsent(environmentId to cwd) { AtomicInteger() }.incrementAndGet()
        }

        fun remove(environmentId: String, cwd: String) {
            all.computeIfPresent(environmentId to cwd) { _, n -> if (n.decrementAndGet() <= 0) null else n }
        }

        fun of(environmentId: String): List<String> = all.keys.filter { it.first == environmentId }.map { it.second }
    }

    private companion object {
        const val FIRST = 3_000L
        const val EVERY = 25_000L
        const val LEASE = 45_000
    }
}
